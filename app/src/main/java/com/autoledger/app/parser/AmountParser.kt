package com.autoledger.app.parser

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 中文账单金额解析器：把「¥38.50」「￥1,280.00」「人民币56.8元」「38.5元」「USD/CNY」这类
 * 文本转成 `Long` 分。
 *
 * 设计要点：
 *  - 全程用 [BigDecimal]，绝不经过 `Double`，避免 `35.5 * 100 = 3549.9999` 这类经典误差。
 *  - 金额必须带「货币标记」（¥ ￥ 元 块 圆 人民币 RMB CNY USD $ …）才会被 [parseCents] 命中，
 *    否则「尾号 8848」「卡号 6222…」这类数字会被当成金额。
 *  - 银行短信常把「余额」和「交易金额」写在同一句里，先 [removeBalanceSegment] 摘掉余额再抽金额。
 *
 * 无状态、线程安全。
 */
object AmountParser {

    /** 允许的最大金额：999,999,999,999 分（约 100 亿元），超出视为识别错误。 */
    private val MAX_CENTS: BigDecimal = BigDecimal.valueOf(999_999_999_999L)

    /** 数字主体：允许千分位逗号，最多两位小数。 */
    private const val NUM = "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,2})?"

    /** 前置货币标记。`\u0024` 即 `$`，写成转义以免和 Kotlin 字符串模板冲突。 */
    private const val CUR_PREFIX = "(?:人民币|RMB|CNY|USD|US\\u0024|HK\\u0024|[\\u0024¥￥€£])"

    /** 后置货币标记。 */
    private const val CUR_SUFFIX = "(?:元|圆|块|人民币)"

    /**
     * 「标记 + 数字」或「数字 + 标记」。
     * 第 1 组 = 前置标记命中的数字，第 2 组 = 后置标记命中的数字。
     */
    private val MARKED_AMOUNT = Regex("$CUR_PREFIX\\s*($NUM)|($NUM)\\s*$CUR_SUFFIX")

    /** 兜底：紧跟「金额/付款/支付/支出…」等关键词的数字（这类文本偶尔省略「元」）。 */
    private val KEYWORD_AMOUNT = Regex(
        "(?:金额|付款|支付|消费|收款|转账|支出|收入|扣款|退款|到账|存入|入账)" +
            "[^0-9¥￥]{0,6}($NUM)"
    )

    /** 余额片段：「余额12,345.67元」「可用余额为人民币 8,000.00」。 */
    private val BALANCE_SEGMENT = Regex(
        "(?:可用余额|账户余额|当前余额|活期余额|可用额度|信用额度|余额|额度)" +
            "[^0-9]{0,8}($NUM)"
    )

    /** 连续 10 位以上纯数字（卡号、流水号、订单号）先屏蔽，避免误命中。 */
    private val LONG_DIGIT_RUN = Regex("[0-9]{10,}")

    // ------------------------------------------------------------------ 公共 API

    /**
     * 从任意文本里抽取第一个「像金额」的数字。
     *
     * @return 金额（分）；找不到返回 `null`
     */
    fun parseCents(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val cleaned = maskLongDigits(text)

        MARKED_AMOUNT.find(cleaned)?.let { match ->
            val raw = match.groupValues[1].ifBlank { match.groupValues[2] }
            return toCents(raw)
        }
        KEYWORD_AMOUNT.find(cleaned)?.let { match ->
            return toCents(match.groupValues[1])
        }
        return null
    }

    /**
     * 抽取文本中出现的全部金额（分），按出现顺序去重。
     * 主要用于诊断与调试页面。
     */
    fun findAllCents(text: String?): List<Long> {
        if (text.isNullOrBlank()) return emptyList()
        return MARKED_AMOUNT.findAll(maskLongDigits(text))
            .mapNotNull { match ->
                toCents(match.groupValues[1].ifBlank { match.groupValues[2] })
            }
            .distinct()
            .toList()
    }

    /**
     * 抽取「余额」金额（分）。银行短信 `…，余额8,123.45元` 会返回 812345。
     */
    fun extractBalanceCents(text: String?): Long? {
        if (text.isNullOrBlank()) return null
        val match = BALANCE_SEGMENT.find(maskLongDigits(text)) ?: return null
        return toCents(match.groupValues[1])
    }

    /**
     * 把余额片段从文本里摘掉，避免 [parseCents] 先把余额当成交易金额。
     *
     * `…消费支出35.00元，余额8,123.45元` -> `…消费支出35.00元，余额 `
     */
    fun removeBalanceSegment(text: String): String =
        BALANCE_SEGMENT.replace(maskLongDigits(text), "余额 ")

    /**
     * 数字文本 -> 分。`"1,280.00"` -> `128000`，`"56.8"` -> `5680`。
     *
     * @return 解析失败或超出上限时返回 `null`
     */
    fun toCents(numberText: String?): Long? {
        val cleaned = numberText?.replace(",", "")?.replace("，", "")?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val value = try {
            BigDecimal(cleaned)
        } catch (e: NumberFormatException) {
            return null
        }
        return try {
            val cents = value.movePointRight(2).setScale(0, RoundingMode.HALF_UP)
            if (cents.abs() > MAX_CENTS) null else cents.toLong()
        } catch (e: ArithmeticException) {
            null
        }
    }

    /**
     * 分 -> 「35.80」这样的两位小数字符串（不带货币符号）。
     */
    fun formatCents(cents: Long): String = BigDecimal.valueOf(cents, 2).toPlainString()

    // ------------------------------------------------------------------ 内部

    private fun maskLongDigits(text: String): String = LONG_DIGIT_RUN.replace(text, " ")
}
