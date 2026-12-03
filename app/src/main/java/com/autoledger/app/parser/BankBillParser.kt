package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.TransactionType

/**
 * 银行解析器：同时处理「银行短信」与「银行 App 推送」两条通道。
 *
 *  - 短信：`CaptureSource.SMS`，发件人 95588 工行 / 95533 建行 / 95555 招行 / 95599 农行 /
 *    95566 中行 / 95559 交行 / 95580 邮储 / 95508 广发 / 95511 平安 / 95568 民生 /
 *    95561 兴业 / 95558 中信 / 95528 浦发。
 *  - App 通知：`com.icbc`、`com.chinamworld.main`、`cmb.pb`、`com.android.bankabc`、
 *    `com.chinamworld.bocmbci`、`com.bankcomm.Bankcomm` 等。
 *
 * 抽取字段：银行名、卡号尾四位、交易方向、金额、可选余额、商户/摘要。
 *
 * 方向判定：`消费/支出/扣款/转出/取现/缴费/还款` -> EXPENSE，
 * `收入/存入/入账/工资/退款/转入/汇入/到账/代发` -> INCOME；同时出现时按先出现的那个算。
 *
 * 无状态、线程安全。
 */
class BankBillParser : BillParser {

    override val name: String = "BankParser"

    override fun canHandle(event: RawPaymentEvent): Boolean {
        val pkg = event.packageName.orEmpty()
        if (pkg.isNotEmpty() && PACKAGE_TO_BANK.keys.any { it.equals(pkg, ignoreCase = true) }) {
            return true
        }

        if (event.source == CaptureSource.SMS) {
            val digits = event.sender.orEmpty().filter { it.isDigit() }
            if (digits.isNotEmpty()) {
                val matched = SMS_SENDER_TO_BANK.keys.any { code ->
                    digits.contains(code) || code.contains(digits)
                }
                if (matched) return true
            }
        }

        // 兜底：文本里明确出现银行名 + 卡/账户特征
        val text = combinedText(event)
        if (text.isBlank()) return false
        val hasBank = BANK_NAME_HINTS.any { text.contains(it) } || text.contains("银行")
        return hasBank && (text.contains("卡") || text.contains("账户") || text.contains("尾号"))
    }

    override fun parse(event: RawPaymentEvent): ParsedBill? {
        val text = combinedText(event)
        if (text.isBlank()) return null

        val bankName = resolveBankName(event, text)
        val cardLast4 = extractCardLast4(text)
        val balanceCents = AmountParser.extractBalanceCents(text)

        // 余额先摘掉，否则「余额 8,123.45元」会被当成交易金额
        val withoutBalance = AmountParser.removeBalanceSegment(text)
        val amountCents = AmountParser.parseCents(withoutBalance) ?: return null
        if (amountCents <= 0L) return null

        val type = detectType(withoutBalance)
        val summary = extractSummary(withoutBalance)
        val merchant = summary ?: defaultMerchant(type)

        return ParsedBill(
            amountCents = amountCents,
            type = type,
            channel = PaymentChannel.BANK_CARD,
            merchant = merchant,
            accountName = if (cardLast4 != null) "$bankName($cardLast4)" else bankName,
            cardLast4 = cardLast4,
            balanceCents = balanceCents,
            rawText = event.content.ifBlank { event.title },
            source = event.source,
            timestamp = event.timestamp,
            confidence = if (cardLast4 != null) CONFIDENCE_WITH_CARD else CONFIDENCE_FALLBACK,
            note = ""
        )
    }

    // ------------------------------------------------------------------ 银行

    private fun resolveBankName(event: RawPaymentEvent, text: String): String {
        val pkg = event.packageName.orEmpty()
        PACKAGE_TO_BANK.entries.firstOrNull { it.key.equals(pkg, ignoreCase = true) }?.let {
            return it.value
        }

        val digits = event.sender.orEmpty().filter { it.isDigit() }
        if (digits.isNotEmpty()) {
            SMS_SENDER_TO_BANK.entries.firstOrNull { digits.contains(it.key) }?.let {
                return it.value
            }
        }

        BANK_NAME_HINTS.firstOrNull { text.contains(it) }?.let { return it }
        return "银行"
    }

    private fun extractCardLast4(text: String): String? {
        for (pattern in CARD_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty()
            if (value.length == 4) return value
        }
        return null
    }

    // ------------------------------------------------------------------ 方向

    private fun detectType(text: String): TransactionType {
        val incomeIndex = firstHitIndex(text, INCOME_KEYWORDS)
        val expenseIndex = firstHitIndex(text, EXPENSE_KEYWORDS)
        return when {
            incomeIndex >= 0 && expenseIndex < 0 -> TransactionType.INCOME
            expenseIndex >= 0 && incomeIndex < 0 -> TransactionType.EXPENSE
            incomeIndex >= 0 && expenseIndex >= 0 ->
                if (incomeIndex < expenseIndex) TransactionType.INCOME else TransactionType.EXPENSE
            else -> TransactionType.EXPENSE
        }
    }

    private fun firstHitIndex(text: String, keywords: List<String>): Int {
        var best = -1
        for (keyword in keywords) {
            val index = text.indexOf(keyword)
            if (index >= 0 && (best < 0 || index < best)) best = index
        }
        return best
    }

    // ------------------------------------------------------------------ 摘要

    private fun extractSummary(text: String): String? {
        for (pattern in SUMMARY_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty()
                .trim()
                .trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】')
            if (value.length >= 2 && value !in GENERIC_LABELS) return value
        }
        return null
    }

    private fun defaultMerchant(type: TransactionType): String = when (type) {
        TransactionType.EXPENSE -> "银行卡消费"
        TransactionType.INCOME -> "银行卡收入"
        TransactionType.TRANSFER -> "银行卡转账"
    }

    companion object {

        private const val CONFIDENCE_WITH_CARD = 0.95f
        private const val CONFIDENCE_FALLBACK = 0.86f

        /** 银行客服号码 -> 银行名。 */
        val SMS_SENDER_TO_BANK: Map<String, String> = linkedMapOf(
            "95588" to "工商银行",
            "95533" to "建设银行",
            "95555" to "招商银行",
            "95599" to "农业银行",
            "95566" to "中国银行",
            "95559" to "交通银行",
            "95580" to "邮储银行",
            "95508" to "广发银行",
            "95511" to "平安银行",
            "95568" to "民生银行",
            "95561" to "兴业银行",
            "95558" to "中信银行",
            "95528" to "浦发银行"
        )

        /** 银行 App 包名 -> 银行名（键统一小写比较）。 */
        val PACKAGE_TO_BANK: Map<String, String> = linkedMapOf(
            "com.icbc" to "工商银行",
            "com.icbc.im" to "工商银行",
            "com.chinamworld.main" to "建设银行",
            "com.ccb.longji" to "建设银行",
            "cmb.pb" to "招商银行",
            "com.cmbchina.ccd.cmb" to "招商银行",
            "com.android.bankabc" to "农业银行",
            "com.chinamworld.bocmbci" to "中国银行",
            "com.bankcomm.bankcomm" to "交通银行",
            "com.yitong.mbank.psbc" to "邮储银行",
            "com.cgbchina.xpt" to "广发银行",
            "com.pingan.paces.ccms" to "平安银行",
            "com.cmbc.cc.mbank" to "民生银行",
            "com.cib.xyk" to "兴业银行",
            "com.cib.bank" to "兴业银行",
            "com.ecitic.bank.mobile" to "中信银行",
            "com.spdb.mobilebank" to "浦发银行"
        )

        /** 文本里的银行名提示，按「长名优先」排列。 */
        private val BANK_NAME_HINTS = listOf(
            "工商银行", "建设银行", "招商银行", "农业银行", "中国银行", "交通银行",
            "邮储银行", "邮政储蓄", "广发银行", "平安银行", "民生银行", "兴业银行",
            "中信银行", "浦发银行", "光大银行", "华夏银行", "北京银行", "上海银行"
        )

        private val INCOME_KEYWORDS = listOf(
            "收入", "存入", "存入金额", "入账", "工资", "代发", "退款", "转入",
            "汇入", "到账", "利息", "分红", "奖金", "报销"
        )

        private val EXPENSE_KEYWORDS = listOf(
            "消费", "支出", "扣款", "转出", "取现", "缴费", "还款", "支付", "付款",
            "透支", "代扣", "手续费"
        )

        /** 卡号后四位。 */
        private val CARD_PATTERNS = listOf(
            Regex("(?:尾号|末四位|后四位)[:：]?\\s*([0-9]{4})(?![0-9])"),
            Regex("[\\(（]([0-9]{4})[）\\)]"),
            Regex("\\*{2,}([0-9]{4})(?![0-9])")
        )

        /** 商户 / 对方户名 / 摘要 / 用途。 */
        private val SUMMARY_PATTERNS = listOf(
            Regex("(?:商户名称|商户|对方户名|对方账户名|对方账户|收款方|收款人)[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("(?:摘要|用途|交易类型|附言)[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("[（(]([^（）()]{2,12})[）)]")
        )

        /** 无信息量的括注，不作商户名。 */
        private val GENERIC_LABELS = setOf(
            "消费", "支出", "收入", "转账", "扣款", "转出", "转入", "取现", "缴费",
            "还款", "存入", "工资", "退款", "人民币", "元", "短信", "通知"
        )

        private fun combinedText(event: RawPaymentEvent): String =
            buildString {
                append(event.title)
                append(' ')
                append(event.content)
            }.replace(Regex("\\s+"), " ").trim()
    }
}
