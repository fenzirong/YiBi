package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.TransactionType

/**
 * 微信（`com.tencent.mm`）通知 / 无障碍文本解析器。
 *
 * 覆盖的报文形态：
 *  - 微信支付凭证：`微信支付收款12.00元`、`已支付¥35.80`、`向[商户]付款¥28.00`、
 *    `微信支付：付款金额35.50元，收款方：瑞幸咖啡`
 *  - 零钱通：`零钱通收益到账0.52元`、`零钱转入零钱通¥1000.00`、`零钱通转出到零钱500.00元`
 *  - 零钱提现到银行卡：`零钱提现500.00元已到账，招商银行(8848)，服务费0.50元`
 *  - 微信转账：`微信转账：向张三转账100.00元`、`收到张三的转账100.00元`
 *  - 二维码收款：`二维码收款到账5.00元`
 *  - 微信红包：`微信红包已存入零钱5.00元`
 *  - 退款到账：`微信支付退款到账35.80元`
 *  - 聚合通知前缀：`[2条]微信支付: 向瑞幸咖啡付款¥28.00`
 *
 * 类型判定约定（与 [BankBillParser] 保持一致的可解释性）：
 *  - 退款 / 到账 / 收款 / 红包入账 -> [TransactionType.INCOME]
 *  - 人与人之间的转账（向某人转账）-> [TransactionType.TRANSFER]
 *  - 零钱提现 / 零钱通 / 零钱充值等自有账户搬运 -> [TransactionType.TRANSFER]
 *    （`零钱通收益到账` 是例外，收益是真收入 -> [TransactionType.INCOME]）
 *  - 其余付款 -> [TransactionType.EXPENSE]
 *
 * 金额抽取前会先摘掉「服务费 / 手续费 / 抵扣 / 立减 / 优惠 / 可减」这些**配角金额**，
 * 否则 `零钱提现500.00元，服务费0.50元` 有概率把手续费当成交易金额。
 *
 * 无状态、线程安全。
 */
class WeChatBillParser : BillParser {

    override val name: String = "WeChatParser"

    override fun canHandle(event: RawPaymentEvent): Boolean {
        val pkg = event.packageName.orEmpty()
        if (pkg.equals(PACKAGE_WECHAT, ignoreCase = true)) return true
        val text = combinedText(event)
        if (text.isBlank()) return false
        return HANDLE_KEYWORDS.any { text.contains(it) }
    }

    override fun parse(event: RawPaymentEvent): ParsedBill? {
        val combined = combinedText(event)
        if (combined.isBlank()) return null

        val text = stripAggregatedPrefix(combined)

        // 手续费 / 抵扣等配角金额必须先摘掉，再抽交易金额
        val amountText = stripFeeSegments(text)
        val amountCents = AmountParser.parseCents(amountText) ?: return null
        if (amountCents <= 0L) return null

        val type = detectType(text)
        val extractedMerchant = extractMerchant(text)
        val merchant = extractedMerchant ?: defaultMerchant(text, type)
        val cardLast4 = extractCardLast4(text)
        val accountName = resolveAccountName(text)

        return ParsedBill(
            amountCents = amountCents,
            type = type,
            channel = PaymentChannel.WECHAT,
            merchant = merchant,
            accountName = accountName,
            cardLast4 = cardLast4,
            balanceCents = null,
            rawText = event.content.ifBlank { event.title },
            source = event.source,
            timestamp = event.timestamp,
            confidence = if (extractedMerchant != null) CONFIDENCE_WITH_MERCHANT else CONFIDENCE_FALLBACK,
            note = ""
        )
    }

    // ------------------------------------------------------------------ 类型

    private fun detectType(text: String): TransactionType = when {
        // 退款永远是最优先的语义，`微信支付退款到账` 不能被当成支出
        text.contains("退款") || text.contains("退回") || text.contains("退货") ->
            TransactionType.INCOME

        // 自有账户之间的搬运：零钱提现、零钱通、零钱充值
        // 例外：零钱通收益是真收入，不是搬运
        isWalletMove(text) ->
            if (text.contains("收益")) TransactionType.INCOME else TransactionType.TRANSFER

        // 红包入账
        text.contains("红包") &&
            (text.contains("收到") || text.contains("已领取") || text.contains("存入") ||
                text.contains("入账")) -> TransactionType.INCOME

        // 转账：收进来算收入，付出去算转账
        text.contains("转账") ->
            if (text.contains("收到") || text.contains("收款") || text.contains("入账")) {
                TransactionType.INCOME
            } else {
                TransactionType.TRANSFER
            }

        // 收款（`收款方：` 是商户字段，不是收款行为）
        text.contains("收款") && !text.contains("收款方") -> TransactionType.INCOME

        text.contains("收益") || text.contains("到账") -> TransactionType.INCOME

        else -> TransactionType.EXPENSE
    }

    /** 是否属于「自己名下账户之间搬钱」：提现、零钱通、零钱充值。 */
    private fun isWalletMove(text: String): Boolean =
        text.contains("提现") ||
            text.contains("零钱通") ||
            text.contains("零钱充值")

    // ------------------------------------------------------------------ 商户

    private fun extractMerchant(text: String): String? {
        // 提现与零钱通搬运有固定话术，先于通用商户正则处理
        if (text.contains("提现")) return withdrawalMerchant(text)

        if (text.contains("零钱通") && (text.contains("转入") || text.contains("转出"))) {
            return walletTransferMerchant(text)
        }

        if (text.contains("零钱充值")) return MERCHANT_WALLET_RECHARGE

        for (pattern in MERCHANT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty().trimMerchantPadding()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    /**
     * 提现商户：`零钱提现到招商银行(8848)` / `零钱提现到银行卡`。
     *
     * 银行名与卡尾号都缺省时退化成 `零钱提现到银行卡`，不留下空商户。
     */
    private fun withdrawalMerchant(text: String): String {
        val bank = BANK_HINTS.firstOrNull { text.contains(it) }
        val last4 = extractCardLast4(text)
        return when {
            bank != null && last4 != null -> "零钱提现到$bank($last4)"
            bank != null -> "零钱提现到$bank"
            last4 != null -> "零钱提现到银行卡($last4)"
            else -> MERCHANT_WITHDRAWAL
        }
    }

    /** 零钱通搬运商户：`零钱转入零钱通` / `零钱通转出到零钱` / `零钱通转出到银行卡`。 */
    private fun walletTransferMerchant(text: String): String = when {
        text.contains("转出") && (text.contains("银行卡") || text.contains("储蓄卡")) ->
            MERCHANT_WALLET_OUT_CARD

        text.contains("转出") -> {
            val bank = BANK_HINTS.firstOrNull { text.contains(it) }
            val last4 = extractCardLast4(text)
            when {
                bank != null && last4 != null -> "零钱通转出到$bank($last4)"
                bank != null -> "零钱通转出到$bank"
                else -> MERCHANT_WALLET_OUT_CASH
            }
        }

        // 转入方向（含「已转入零钱通」）
        else -> MERCHANT_WALLET_IN
    }

    private fun defaultMerchant(text: String, type: TransactionType): String = when {
        text.contains("提现") -> withdrawalMerchant(text)
        text.contains("零钱充值") -> MERCHANT_WALLET_RECHARGE
        text.contains("零钱通") -> "零钱通"
        text.contains("微信转账") -> "微信转账"
        text.contains("红包") -> "微信红包"
        type == TransactionType.INCOME -> "微信收款"
        else -> "微信支付"
    }

    // ------------------------------------------------------------------ 账户

    private fun resolveAccountName(text: String): String {
        PAY_METHOD.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        val bank = BANK_HINTS.firstOrNull { text.contains(it) }
        val last4 = extractCardLast4(text)
        return when {
            // 提现 / 零钱通转出到卡：账户是那张卡
            (text.contains("提现") || text.contains("转出")) && bank != null && last4 != null ->
                "$bank($last4)"
            (text.contains("提现") || text.contains("转出")) && bank != null -> bank
            text.contains("零钱通") -> "零钱通"
            text.contains("零钱") -> "微信零钱"
            text.contains("银行卡") || text.contains("储蓄卡") || text.contains("信用卡") ->
                "微信绑定银行卡"
            else -> "微信零钱"
        }
    }

    // ------------------------------------------------------------------ 工具

    private fun extractCardLast4(text: String): String? {
        for (pattern in CARD_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.drop(1).firstOrNull { it.length == 4 } ?: continue
            return value
        }
        return null
    }

    private fun String.trimMerchantPadding(): String =
        trim().trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】', '“', '”', '"')

    companion object {

        const val PACKAGE_WECHAT: String = "com.tencent.mm"

        private const val CONFIDENCE_WITH_MERCHANT = 0.96f
        private const val CONFIDENCE_FALLBACK = 0.82f

        private const val MERCHANT_WITHDRAWAL = "零钱提现到银行卡"
        private const val MERCHANT_WALLET_IN = "零钱转入零钱通"
        private const val MERCHANT_WALLET_OUT_CASH = "零钱通转出到零钱"
        private const val MERCHANT_WALLET_OUT_CARD = "零钱通转出到银行卡"
        private const val MERCHANT_WALLET_RECHARGE = "零钱充值"

        private val HANDLE_KEYWORDS = listOf(
            "微信支付", "微信转账", "微信红包", "零钱通", "微信零钱",
            "收款方", "二维码收款", "微信收款",
            // 提现与自有账户搬运。刻意只收微信专有话术（`零钱提现` / `提现到账`），
            // 不收裸「提现」——否则会把支付宝的「余额提现」抢进来。
            "零钱提现", "提现到账", "转入零钱通", "零钱通转出", "零钱充值"
        )

        /**
         * `[2条]` / `【3条】` 这类聚合通知前缀。
         *
         * 不做 `^` 锚定：通知标题会拼在正文之前，前缀可能出现在句中。
         */
        private val AGGREGATED_PREFIX = Regex("[\\[【]\\s*[0-9]+\\s*条\\s*[\\]】]\\s*")

        /**
         * 卡号后四位：`尾号8848`、`招商银行储蓄卡(8848)`、`（8848）`。
         *
         * 两个分支分别捕获「尾号 1234」与括号内四位数字两种写法。
         */
        private val CARD_PATTERNS = listOf(
            Regex("(?:尾号|末四位|后四位)[:：]?\\s*([0-9]{4})(?![0-9])"),
            Regex("[\\\\(（]([0-9]{4})[）\\\\)]")
        )

        /** 银行名提示，按「长名优先」排列，用于把提现落点写成可读商户。 */
        private val BANK_HINTS = listOf(
            "工商银行", "建设银行", "招商银行", "农业银行", "中国银行", "交通银行",
            "邮储银行", "邮政储蓄", "广发银行", "平安银行", "民生银行", "兴业银行",
            "中信银行", "浦发银行", "光大银行", "华夏银行", "北京银行", "上海银行"
        )

        /**
         * 配角金额片段：`服务费0.50元`、`手续费1.00元`、`抵扣金额0.36元`、`立减2元`、
         * `优惠3.00元`、`可减0.36元`。
         *
         * 关键词与数字之间只允许「金额」二字与冒号，**必须紧邻**，
         * 这样 `优惠后实付35.00元` 里的真实金额不会被误摘。整段替换成无数字的占位符。
         */
        private val FEE_SEGMENT = Regex(
            "(?:服务费|手续费|抵扣金额|优惠金额|减免金额|红包抵扣|抵扣|立减|优惠|可减)" +
                "[:：]?\\s*(?:金额)?[:：]?\\s*[¥￥]?\\s*[0-9]+(?:\\.[0-9]{1,2})?\\s*(?:元|圆|块)?"
        )

        /** 付款方式：`付款方式：招商银行储蓄卡`。 */
        private val PAY_METHOD = Regex("(?:付款方式|支付方式|扣款方式)[:：]\\s*([^，,。；;\\s]{1,20})")

        private val MERCHANT_PATTERNS = listOf(
            Regex("向(.{1,24}?)(?:付款|支付|转账)"),
            Regex("付款给(.{1,24}?)(?:[，,。；;]|$)"),
            Regex("收款方[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("来自(.{1,24}?)(?:的)?(?:付款|转账|红包|收款)"),
            Regex("(.{1,24}?)(?:向你|向您)转账"),
            Regex("商户[:：]\\s*([^，,。；;\\n]{1,24})")
        )

        /** 标题 + 正文合并。 */
        private fun combinedText(event: RawPaymentEvent): String =
            buildString {
                append(event.title)
                append(' ')
                append(event.content)
            }.replace(Regex("\\s+"), " ").trim()

        private fun stripAggregatedPrefix(text: String): String = AGGREGATED_PREFIX.replace(text, "")

        /** 摘掉手续费 / 抵扣 / 立减等配角金额，避免它们抢走交易金额。 */
        private fun stripFeeSegments(text: String): String =
            FEE_SEGMENT.replace(text, " 费用 ")
    }
}
