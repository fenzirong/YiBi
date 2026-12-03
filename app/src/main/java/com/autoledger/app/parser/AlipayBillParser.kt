package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.TransactionType

/**
 * 支付宝（`com.eg.android.AlipayGphone`）通知 / 无障碍文本解析器。
 *
 * 覆盖的报文形态：
 *  - 付款成功：`你通过花呗/余额宝/招行信用卡(8848)向美团外卖付款32.50元`
 *  - 交易提醒：`支付宝交易提醒：支出45.00元`
 *  - 收钱码到账：`支付宝收钱码到账5.00元`
 *  - 转账收款：`张三向你转账100.00元`
 *  - 自动扣款 / 免密支付：`自动扣款成功，扣款金额15.00元，商户：爱奇艺`
 *  - 退款通知：`退款成功，退款金额25.00元`
 *
 * 无状态、线程安全。
 */
class AlipayBillParser : BillParser {

    override val name: String = "AlipayParser"

    override fun canHandle(event: RawPaymentEvent): Boolean {
        val pkg = event.packageName.orEmpty()
        if (pkg.equals(PACKAGE_ALIPAY, ignoreCase = true)) return true
        val text = combinedText(event)
        if (text.isBlank()) return false
        return HANDLE_KEYWORDS.any { text.contains(it) }
    }

    override fun parse(event: RawPaymentEvent): ParsedBill? {
        val text = combinedText(event)
        if (text.isBlank()) return null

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
            channel = PaymentChannel.ALIPAY,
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
        text.contains("退款") || text.contains("退回") || text.contains("退货") ->
            TransactionType.INCOME

        text.contains("转账") ->
            if (text.contains("向你") || text.contains("向您") || text.contains("收到") ||
                text.contains("已收款") || text.contains("到账")
            ) {
                TransactionType.INCOME
            } else {
                TransactionType.TRANSFER
            }

        text.contains("到账") ||
            (text.contains("收款") && !text.contains("收款方")) ||
            text.contains("收入") || text.contains("收益") -> TransactionType.INCOME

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
        text.contains("收钱码") -> "支付宝收钱码"
        text.contains("退款") -> "支付宝退款"
        text.contains("自动扣款") || text.contains("免密支付") -> "自动扣款"
        type == TransactionType.INCOME -> "支付宝收款"
        else -> "支付宝"
    }

    // ------------------------------------------------------------------ 账户

    private fun resolveAccountName(text: String): String {
        PAY_ACCOUNT.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return it
        }
        return when {
            text.contains("花呗") -> "花呗"
            text.contains("余额宝") -> "余额宝"
            text.contains("信用卡") -> "支付宝绑定信用卡"
            text.contains("余额") -> "支付宝余额"
            else -> "支付宝"
        }
    }

    private fun String.trimMerchantPadding(): String =
        trim().trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】', '“', '”', '"')

    companion object {

        const val PACKAGE_ALIPAY: String = "com.eg.android.AlipayGphone"

        private const val CONFIDENCE_WITH_MERCHANT = 0.96f
        private const val CONFIDENCE_FALLBACK = 0.82f

        private val HANDLE_KEYWORDS = listOf(
            "支付宝", "花呗", "余额宝", "收钱码", "蚂蚁", "支付宝交易提醒"
        )

        /** `招商银行信用卡(8848)`、`尾号8848`。 */
        private val CARD_LAST4 = Regex("(?:尾号|\\(（?)([0-9]{4})(?:）|\\))?")

        /**
         * 付款账户：`通过花呗向…`、`通过招行信用卡(8848)向…`、`付款方式：余额宝`。
         *
         * 用惰性量词 + 右界前瞻，避免把「向美团外卖付款32.50元」整段吞进账户名。
         */
        private val PAY_ACCOUNT = Regex(
            """(?:通过|付款方式[:：]|支付方式[:：])\s*([^，,。；;\s]{1,16}?)(?:向|付款|支付|转账|[，,。；;]|$)"""
        )

        private val MERCHANT_PATTERNS = listOf(
            Regex("向(.{1,24}?)(?:付款|支付|转账)"),
            Regex("(?:商户|收款方|收款人)[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("付款给(.{1,24}?)(?:[，,。；;]|$)"),
            Regex("(.{1,24}?)(?:向你|向您)转账"),
            Regex("来自(.{1,24}?)(?:的)?(?:付款|转账|收款)")
        )

        private fun combinedText(event: RawPaymentEvent): String =
            buildString {
                append(event.title)
                append(' ')
                append(event.content)
            }.replace(Regex("\\s+"), " ").trim()
    }
}
