package com.autoledger.app.parser

import com.autoledger.app.model.BillParser
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.TransactionType

/**
 * 通用第三方支付解析器：云闪付、美团、京东、抖音。
 *
 * 这几个 App 的推送文案结构高度相似（`支付成功 + 金额 + 商户`），差别只在包名与商户兜底名，
 * 因此共用一套规则、按包名决定 [PaymentChannel]：
 *  - `com.unionpay*` -> [PaymentChannel.UNIONPAY]
 *  - 其余 -> [PaymentChannel.OTHER_APP]
 *
 * 无状态、线程安全。
 */
class GenericPaymentParser : BillParser {

    override val name: String = "GenericPaymentParser"

    override fun canHandle(event: RawPaymentEvent): Boolean {
        val pkg = event.packageName.orEmpty()
        if (pkg.isNotEmpty()) {
            val known = PACKAGE_TO_APP.keys.any { key ->
                pkg.equals(key, ignoreCase = true) || pkg.startsWith(key, ignoreCase = true)
            }
            if (known) return true
        }
        val text = combinedText(event)
        if (text.isBlank()) return false
        return HANDLE_KEYWORDS.any { text.contains(it) }
    }

    override fun parse(event: RawPaymentEvent): ParsedBill? {
        val text = combinedText(event)
        if (text.isBlank()) return null

        val amountCents = AmountParser.parseCents(text) ?: return null
        if (amountCents <= 0L) return null

        val appName = resolveAppName(event, text)
        val channel = if (appName == APP_UNIONPAY) PaymentChannel.UNIONPAY else PaymentChannel.OTHER_APP
        val type = detectType(text)
        val extractedMerchant = extractMerchant(text)
        val merchant = extractedMerchant ?: defaultMerchant(text, appName, type)

        return ParsedBill(
            amountCents = amountCents,
            type = type,
            channel = channel,
            merchant = merchant,
            accountName = appName,
            cardLast4 = null,
            balanceCents = null,
            rawText = event.content.ifBlank { event.title },
            source = event.source,
            timestamp = event.timestamp,
            confidence = if (extractedMerchant != null) CONFIDENCE_WITH_MERCHANT else CONFIDENCE_FALLBACK,
            note = ""
        )
    }

    // ------------------------------------------------------------------ App

    private fun resolveAppName(event: RawPaymentEvent, text: String): String {
        val pkg = event.packageName.orEmpty()
        PACKAGE_TO_APP.entries.firstOrNull { pkg.equals(it.key, ignoreCase = true) }?.let {
            return it.value
        }
        PACKAGE_TO_APP.entries.firstOrNull { pkg.startsWith(it.key, ignoreCase = true) }?.let {
            return it.value
        }
        return when {
            text.contains("云闪付") || text.contains("银联") -> APP_UNIONPAY
            text.contains("美团") -> "美团"
            text.contains("京东") || text.contains("白条") -> "京东"
            text.contains("抖音") -> "抖音"
            else -> "第三方支付"
        }
    }

    // ------------------------------------------------------------------ 类型

    private fun detectType(text: String): TransactionType = when {
        text.contains("退款") || text.contains("退回") || text.contains("退货") ->
            TransactionType.INCOME
        text.contains("到账") || text.contains("收款成功") || text.contains("收入") ->
            TransactionType.INCOME
        text.contains("转账") && !text.contains("转账支出") -> TransactionType.TRANSFER
        else -> TransactionType.EXPENSE
    }

    // ------------------------------------------------------------------ 商户

    private fun extractMerchant(text: String): String? {
        for (pattern in MERCHANT_PATTERNS) {
            val match = pattern.find(text) ?: continue
            val value = match.groupValues.getOrNull(1).orEmpty()
                .trim()
                .trim('，', ',', '。', '.', '；', ';', '：', ':', ' ', '）', ')', '【', '】')
            if (value.isNotEmpty()) return value
        }
        return null
    }

    private fun defaultMerchant(text: String, appName: String, type: TransactionType): String =
        when {
            type == TransactionType.INCOME -> "${appName}收款"
            text.contains("美团外卖") -> "美团外卖"
            text.contains("美团优选") -> "美团优选"
            text.contains("京东") -> "京东购物"
            text.contains("抖音") -> "抖音支付"
            else -> appName
        }

    companion object {

        private const val APP_UNIONPAY = "云闪付"

        private const val CONFIDENCE_WITH_MERCHANT = 0.94f
        private const val CONFIDENCE_FALLBACK = 0.8f

        /** 包名前缀 -> App 展示名。 */
        val PACKAGE_TO_APP: Map<String, String> = linkedMapOf(
            "com.unionpay" to APP_UNIONPAY,
            "com.sankuai.meituan" to "美团",
            "com.jingdong.app.mall" to "京东",
            "com.ss.android.ugc.aweme" to "抖音"
        )

        private val HANDLE_KEYWORDS = listOf(
            "云闪付", "银联", "美团支付", "美团外卖", "京东支付", "白条",
            "抖音支付", "抖音月付"
        )

        private val MERCHANT_PATTERNS = listOf(
            Regex("(?:商户名称|商户|收款方|收款人|付款给)[:：]\\s*([^，,。；;\\n]{1,24})"),
            Regex("向(.{1,24}?)(?:付款|支付)"),
            Regex("[（(]([^（）()]{2,12})[）)]")
        )

        private fun combinedText(event: RawPaymentEvent): String =
            buildString {
                append(event.title)
                append(' ')
                append(event.content)
            }.replace(Regex("\\s+"), " ").trim()
    }
}
