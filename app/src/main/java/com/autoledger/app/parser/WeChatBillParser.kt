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
 *  - 零钱通：`零钱通收益到账0.52元`、`零钱通转出100.00元`
 *  - 微信转账：`微信转账：向张三转账100.00元`、`收到张三的转账100.00元`
 *  - 二维码收款：`二维码收款到账5.00元`
 *  - 微信红包：`微信红包已存入零钱5.00元`
 *  - 退款到账：`微信支付退款到账35.80元`
 *  - 聚合通知前缀：`[2条]微信支付: 向瑞幸咖啡付款¥28.00`
 *
 * 类型判定约定（与 [BankBillParser] 保持一致的可解释性）：
 *  - 退款 / 到账 / 收款 / 红包入账 -> [TransactionType.INCOME]
 *  - 人与人之间的转账（向某人转账）-> [TransactionType.TRANSFER]
 *  - 零钱通 / 提现等自有账户搬运 -> [TransactionType.TRANSFER]
 *  - 其余付款 -> [TransactionType.EXPENSE]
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
        val amountCents = AmountParser.parseCents(text) ?: return null
        if (amountCents <= 0L) return null

        val type = detectType(text)
        val extractedMerchant = extractMerchant(text)
        val merchant = extractedMerchant ?: defaultMerchant(text, type)
        val cardLast4 = CARD_LAST4.find(text)?.groupValues?.getOrNull(1)?.takeIf { it.length == 4 }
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

        // 自有账户之间的搬运
        text.contains("零钱通") || text.contains("零钱提现") || text.contains("提现") ->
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

    // ------------------------------------------------------------------ 商户

    private fun extractMerchant(text: String): String? {
        for (pattern in MERCHANT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty().trimMerchantPadding()
            if (value.isNotEmpty()) return value
        }
        return null
    }

    private fun defaultMerchant(text: String, type: TransactionType): String = when {
        text.contains("微信转账") -> "微信转账"
        text.contains("红包") -> "微信红包"
        text.contains("零钱通") -> "零钱通"
        type == TransactionType.INCOME -> "微信收款"
        else -> "微信支付"
    }

    // ------------------------------------------------------------------ 账户

    private fun resolveAccountName(text: String): String {
        PAY_METHOD.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        return when {
            text.contains("零钱通") -> "零钱通"
            text.contains("零钱") -> "微信零钱"
            text.contains("银行卡") || text.contains("储蓄卡") || text.contains("信用卡") -> "微信绑定银行卡"
            else -> "微信零钱"
        }
    }

    // ------------------------------------------------------------------ 工具

    private fun String.trimMerchantPadding(): String =
        trim().trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】', '“', '”', '"')

    companion object {

        const val PACKAGE_WECHAT: String = "com.tencent.mm"

        private const val CONFIDENCE_WITH_MERCHANT = 0.96f
        private const val CONFIDENCE_FALLBACK = 0.82f

        private val HANDLE_KEYWORDS = listOf(
            "微信支付", "微信转账", "微信红包", "零钱通", "微信零钱",
            "收款方", "二维码收款", "微信收款"
        )

        /**
         * `[2条]` / `【3条】` 这类聚合通知前缀。
         *
         * 不做 `^` 锚定：通知标题会拼在正文之前，前缀可能出现在句中。
         */
        private val AGGREGATED_PREFIX = Regex("[\\[【]\\s*[0-9]+\\s*条\\s*[\\]】]\\s*")

        /** 卡号后四位：`招商银行储蓄卡(8848)`、`尾号8848`。 */
        private val CARD_LAST4 = Regex("(?:尾号|\\(（?)([0-9]{4})(?:）|\\))?")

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
    }
}
