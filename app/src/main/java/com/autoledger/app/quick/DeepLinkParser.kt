package com.autoledger.app.quick

import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.TransactionType
import com.autoledger.app.parser.AmountParser
import com.autoledger.app.parser.NaturalLanguageBillParser
import java.net.URI
import java.net.URLDecoder

/**
 * `yibi://` 深链解析器：给 iOS 快捷指令 / 安卓自动化 / 浏览器书签用的零权限记账入口。
 *
 * 刻意只用 `java.net.URI` + `java.net.URLDecoder`，**不碰 `android.net.Uri`**：
 *  - 这样整类逻辑可以放在 `app/src/test` 里用普通 JUnit 跑，不需要 Robolectric；
 *  - 参数解码统一按 `application/x-www-form-urlencoded` 处理（`+` 视为空格），
 *    与快捷指令、curl、浏览器地址栏的发码方式一致。
 *
 * 两种用法：
 * ```
 * yibi://record?amount=19.9&merchant=瑞幸咖啡&channel=wechat&tags=工作餐&reimburse=pending&auto=true
 * yibi://add?text=打车32.5支付宝
 * ```
 * 带 `text` 时整句交给 [NaturalLanguageBillParser]；不带时按结构化字段拼草稿。
 *
 * 无状态（[nlParser] 本身无状态）、线程安全。
 */
class DeepLinkParser(
    private val nlParser: NaturalLanguageBillParser = NaturalLanguageBillParser()
) {

    /**
     * 深链解析结果。
     *
     * @param draft 可直接落库 / 预填编辑器的草稿
     * @param categoryNameHint `category` 参数，交给分类器按名字匹配，解析器本身不认识分类 ID
     * @param autoSave 是否免确认直接保存（快捷指令静默记账）
     */
    data class DeepLinkPayload(
        val draft: NaturalLanguageBillParser.QuickDraft,
        val categoryNameHint: String? = null,
        val autoSave: Boolean = false
    )

    /**
     * 解析一条深链。
     *
     * @param uriString 完整 URI 字符串，允许未编码的中文与已编码的百分号序列
     * @param nowMillis 基准时间戳，`text` 里的 `昨天/前天` 相对它回退
     * @return 解析结果；scheme 不是 `yibi`、host 不认识、或缺金额时返回 `null`
     */
    fun parseUriString(
        uriString: String,
        nowMillis: Long = System.currentTimeMillis()
    ): DeepLinkPayload? {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty()) return null

        val uri = buildUri(trimmed) ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null

        val target: String
        val rawQuery: String?
        if (uri.isOpaque) {
            // `yibi:record?amount=1.0` 这种省略 `//` 的写法，ssp = `record?amount=1.0`
            val ssp = uri.schemeSpecificPart.orEmpty()
            target = ssp.substringBefore('?').trim().trim('/')
            rawQuery = if (ssp.contains('?')) ssp.substringAfter('?') else null
        } else {
            target = (uri.host ?: uri.authority ?: "").lowercase()
            rawQuery = uri.rawQuery
        }
        if (target !in ACCEPTED_TARGETS) return null

        val params = parseQuery(rawQuery)
        val autoSave = isTruthy(params["auto"])
        val categoryHint = params["category"]?.takeIf { it.isNotBlank() }

        val draft = buildDraftFromText(params, nowMillis)
            ?: buildDraftFromFields(params, nowMillis)
            ?: return null

        return DeepLinkPayload(
            draft = draft,
            categoryNameHint = categoryHint,
            autoSave = autoSave
        )
    }

    // ------------------------------------------------------------------ URI

    /**
     * 宽容构造 URI。
     *
     * `URI(String)` 对空格、`{`、`}` 这类字符会抛 `URISyntaxException`，而用户从快捷指令里
     * 粘过来的中文往往是未编码的。第一次按原样解析，失败后把非法字符按 UTF-8 百分号编码再试。
     */
    private fun buildUri(raw: String): URI? = try {
        URI(raw)
    } catch (e: Exception) {
        try {
            URI(encodeIllegalChars(raw))
        } catch (e2: Exception) {
            null
        }
    }

    private fun encodeIllegalChars(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            if (isAsciiSafe(ch)) {
                sb.append(ch)
            } else {
                for (byte in ch.toString().toByteArray(Charsets.UTF_8)) {
                    val value = byte.toInt() and 0xFF
                    sb.append('%').append(HEX[value shr 4]).append(HEX[value and 0x0F])
                }
            }
        }
        return sb.toString()
    }

    /** URI 里无需转义的 ASCII 可见字符。中文一律走百分号编码。 */
    private fun isAsciiSafe(ch: Char): Boolean {
        val code = ch.code
        if (code <= 0x20 || code >= 0x7F) return false
        return ch != '<' && ch != '>' && ch != '"' && ch != '{' && ch != '}' &&
            ch != '|' && ch != '\\' && ch != '^' && ch != '`'
    }

    // ------------------------------------------------------------------ 查询串

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (rawQuery.isNullOrEmpty()) return result
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            val rawKey = if (separator >= 0) pair.substring(0, separator) else pair
            val rawValue = if (separator >= 0) pair.substring(separator + 1) else ""
            val key = decode(rawKey).trim().lowercase()
            if (key.isEmpty() || result.containsKey(key)) continue
            result[key] = decode(rawValue).trim()
        }
        return result
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    } catch (e: Exception) {
        value
    }

    // ------------------------------------------------------------------ 草稿

    /** `text` 模式：整句交给自然语言解析器。 */
    private fun buildDraftFromText(
        params: Map<String, String>,
        nowMillis: Long
    ): NaturalLanguageBillParser.QuickDraft? {
        val text = params["text"]?.takeIf { it.isNotBlank() } ?: return null
        return nlParser.parse(text, nowMillis)
    }

    /** 字段模式：逐项拼装，`amount` 必填。 */
    private fun buildDraftFromFields(
        params: Map<String, String>,
        nowMillis: Long
    ): NaturalLanguageBillParser.QuickDraft? {
        val amountCents = parseAmountCents(params["amount"]) ?: return null
        if (amountCents <= 0L) return null

        val channel = parseChannel(params["channel"], params["account"])
        val merchant = params["merchant"]?.takeIf { it.isNotBlank() }
            ?: params["title"]?.takeIf { it.isNotBlank() }
            ?: DEFAULT_MERCHANT

        return NaturalLanguageBillParser.QuickDraft(
            amountCents = amountCents,
            type = parseType(params["type"]),
            merchant = merchant,
            channel = channel,
            accountHint = params["account"]?.takeIf { it.isNotBlank() },
            tags = parseTags(params["tags"]),
            reimbursementStatus = parseReimbursement(params["reimburse"]),
            timestamp = nowMillis,
            note = params["note"]?.takeIf { it.isNotBlank() }.orEmpty(),
            rawText = params.entries.joinToString("&") { "${it.key}=${it.value}" }
        )
    }

    /**
     * `amount` 走 [AmountParser]；`19.9` 这种最常见的形式没有货币符号，
     * [AmountParser.parseCents] 会拒绝识别（它要求 ¥/元 之类标记），所以补一次 [AmountParser.toCents]。
     */
    private fun parseAmountCents(rawAmount: String?): Long? {
        val raw = rawAmount?.trim()
        if (raw.isNullOrEmpty()) return null
        AmountParser.parseCents(raw)?.let { return it }
        val stripped = raw
            .replace("¥", "")
            .replace("￥", "")
            .replace("元", "")
            .replace("RMB", "", ignoreCase = true)
            .replace("CNY", "", ignoreCase = true)
            .trim()
        return AmountParser.toCents(stripped)
    }

    private fun parseType(rawType: String?): TransactionType =
        when (rawType?.trim()?.lowercase()) {
            null, "" -> TransactionType.EXPENSE
            "expense", "支出", "pay", "付款", "消费" -> TransactionType.EXPENSE
            "income", "收入", "收款", "到账" -> TransactionType.INCOME
            "transfer", "转账", "转出", "转入" -> TransactionType.TRANSFER
            else -> TransactionType.EXPENSE
        }

    private fun parseChannel(rawChannel: String?, rawAccount: String?): PaymentChannel {
        val channel = rawChannel?.trim()?.lowercase().orEmpty()
        val account = rawAccount.orEmpty()
        return when {
            channel in WECHAT_ALIASES || account.contains("零钱") -> PaymentChannel.WECHAT
            channel in ALIPAY_ALIASES || account.contains("花呗") || account.contains("余额宝") ->
                PaymentChannel.ALIPAY

            channel in UNIONPAY_ALIASES -> PaymentChannel.UNIONPAY
            channel in BANK_ALIASES || account.contains("卡") -> PaymentChannel.BANK_CARD
            channel in MANUAL_ALIASES -> PaymentChannel.MANUAL
            channel in OTHER_ALIASES -> PaymentChannel.OTHER_APP
            else -> PaymentChannel.MANUAL
        }
    }

    private fun parseTags(rawTags: String?): List<String> {
        if (rawTags.isNullOrBlank()) return emptyList()
        return rawTags
            .split(',', '，', ';', '；')
            .map { it.trim().removePrefix("#") }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun parseReimbursement(rawReimburse: String?): ReimbursementStatus =
        when (rawReimburse?.trim()?.lowercase()) {
            null, "" -> ReimbursementStatus.NONE
            "reimbursed", "done", "已报销" -> ReimbursementStatus.REIMBURSED
            "pending", "true", "1", "yes", "待报销" -> ReimbursementStatus.PENDING
            "none", "false", "0", "no", "无需报销" -> ReimbursementStatus.NONE
            else -> ReimbursementStatus.NONE
        }

    private fun isTruthy(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
        "true", "1", "yes", "on", "y" -> true
        else -> false
    }

    companion object {

        private const val SCHEME = "yibi"
        private const val DEFAULT_MERCHANT = "速记账单"

        private val ACCEPTED_TARGETS = setOf("record", "add")

        private const val HEX = "0123456789ABCDEF"

        private val WECHAT_ALIASES = setOf("wechat", "weixin", "wx", "微信", "微信支付")
        private val ALIPAY_ALIASES = setOf("alipay", "ali", "支付宝", "花呗", "余额宝")
        private val UNIONPAY_ALIASES = setOf("unionpay", "union", "云闪付", "银联")
        private val BANK_ALIASES = setOf(
            "bank", "bank_card", "bankcard", "card", "银行卡", "储蓄卡", "信用卡", "借记卡"
        )
        private val MANUAL_ALIASES = setOf("manual", "cash", "手动", "手动记账", "现金")
        private val OTHER_ALIASES = setOf("other", "other_app", "第三方", "其他")
    }
}
