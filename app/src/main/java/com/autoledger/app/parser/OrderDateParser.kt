package com.autoledger.app.parser

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 订单时间抽取器：从任意中文文案里抠出「这笔钱到底是什么时候花的」。
 *
 * 背景：通知监听、银行短信、截图 OCR、一句话速记四条入口拿到的都是**文案**，而记账时间
 * 长期直接用「收到通知的时刻」。真正的下单时间经常就在文案里，例如
 *
 *  - 银行短信：`您尾号8848卡12月04日18:22消费35.80元`
 *  - 微信通知：`微信支付 12月4日 19:08 付款35.80元`
 *  - 账单列表：分组头写 `昨天` / `12月3日`，每一行只写 `18:22`
 *  - 截图详情页：`支付时间 2026-11-20 09:15:30`
 *
 * 本类只做「文本 -> epoch 毫秒」，纯 Kotlin 加 [java.time]，没有 `android.*` 依赖，
 * 因此 `app/src/test` 里的 JUnit 用例直接在 JVM 上跑。
 *
 * 三个公开入口：
 *  - [extractTimestamp]：在一段自由文本里找第一个可信的日期（可带时间），返回毫秒。
 *  - [extractDateHeader]：识别长截图里的「日期分组头」，只返回 [LocalDate]。
 *  - [combineDateAndTime]：把继承来的 [LocalDate] 与行内 `18:22` 拼成毫秒。
 *
 * 年份推断规则（账单列表里的月日往往没有年份）：
 *  - 先按基准时间的年份组装；
 *  - 若组装出的日期比「基准日 + 1 天」还晚，说明跨年了（例如 1 月看 12 月的账单），减 1 年；
 *  - 2 月 29 日这类非法日期自动退回上一年，仍非法则判定为没有日期。
 *
 * 无状态、线程安全。
 */
object OrderDateParser {

    /** 本地时区：账单上的 `18:22` 是用户所在时区的墙上时间。 */
    private val ZONE: ZoneId = ZoneId.systemDefault()

    /** 只给到「日」的日期，时间部分取基准时间的时:分（秒归零），保证同一基准下可复现。 */
    private const val DEFAULT_HOUR = 12
    private const val DEFAULT_MINUTE = 0

    /** 分组头最长长度：超过这个长度说明是正文行而不是 `12月5日 周六` 这类标题。 */
    private const val MAX_HEADER_LENGTH = 24

    // ------------------------------------------------------------------ 日期模式

    /** 完整日期加可选时间：`2026-12-05 14:23:10`、`2026/12/05 14:23`、`2026年12月5日14时23分`。 */
    private val FULL_DATE_TIME = Regex(
        "([0-9]{4})\\s*[-/.年]\\s*([0-9]{1,2})\\s*[-/.月]\\s*([0-9]{1,2})\\s*日?" +
            "(?:\\s*T?\\s*([0-9]{1,2})\\s*[:：时]\\s*([0-9]{1,2})" +
            "(?:\\s*[:：分]\\s*([0-9]{1,2}))?\\s*[分秒]?)?"
    )

    /**
     * 月日加可选时间：`12月04日 18:22`、`12月4日18:22`。
     *
     * 前置不能是数字或「年」，否则会切到 `2026年12月5日` 的中间去。
     */
    private val MONTH_DAY_TIME = Regex(
        "(?<![0-9年])([0-9]{1,2})\\s*月\\s*([0-9]{1,2})\\s*日?" +
            "(?:\\s*([0-9]{1,2})\\s*[:：时]\\s*([0-9]{1,2})" +
            "(?:\\s*[:：分]\\s*([0-9]{1,2}))?\\s*[分秒]?)?"
    )

    /**
     * 短横线或斜杠月日加可选时间：`12-04 18:22`、`12/04 08:30`。
     *
     * 边界约束是刻意的，否则 `2026-12-05`、`7-11便利店` 都会被误判成月日：
     *  - 前置不能是数字、横线、斜杠、点或「年」；
     *  - 日期后面必须是行尾、空白、标点或时间分隔符。
     */
    private val DASH_MONTH_DAY = Regex(
        "(?<![0-9\\-/.年])([0-9]{1,2})\\s*[-/]\\s*([0-9]{1,2})" +
            "(?=$|[\\s,，。；;:：时点分)】]|[¥￥+\\-])" +
            "(?:\\s*,?\\s*([0-9]{1,2})\\s*[:：时]\\s*([0-9]{1,2})" +
            "(?:\\s*[:：分]\\s*([0-9]{1,2}))?\\s*[分秒]?)?"
    )

    /** 相对日期加可选时间：`今天 14:20`、`昨天 19:35`、`前天 08:12`、`昨日 10:00`。 */
    private val RELATIVE_DATE = Regex(
        "(大前天|前天|今天|今日|昨天|昨日)\\s*" +
            "(?:([0-9]{1,2})\\s*[:：时]\\s*([0-9]{1,2})" +
            "(?:\\s*[:：分]\\s*([0-9]{1,2}))?\\s*[分秒]?)?"
    )

    /** 纯时间：`14:23`、`14:23:05`、`14时23分`。 */
    private val TIME_ONLY = Regex(
        "([0-9]{1,2})\\s*[:：时]\\s*([0-9]{1,2})(?:\\s*[:：分]\\s*([0-9]{1,2}))?"
    )

    // ------------------------------------------------------------------ 分组头模式

    private val HEADER_RELATIVE = Regex(
        "^(大前天|前天|今天|今日|昨天|昨日)(?:\\s*[（(]?\\s*周[一二三四五六日天]\\s*[)）]?)?$"
    )

    private val HEADER_FULL_DATE = Regex(
        "^(\\d{4})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*日?" +
            "(?:\\s*[（(]?\\s*周[一二三四五六日天]\\s*[)）]?)?$"
    )

    private val HEADER_YEAR_MONTH = Regex("^(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月(?:\\s*份)?$")

    private val HEADER_MONTH_DAY = Regex(
        "^(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日?(?:\\s*[（(]?\\s*周[一二三四五六日天]\\s*[)）]?)?$"
    )

    /** 分组头两侧常见的装饰字符（列表分隔线、项目符号）。 */
    private val HEADER_TRIM_CHARS = charArrayOf(
        ' ', '\t', '·', '•', '●', '-', '\u2014', '|', '｜', '「', '」', '【', '】',
        ':', '：', ',', '，'
    )

    // ------------------------------------------------------------------ 公共 API

    /**
     * 从自由文本里抽出第一个可信的日期时间。
     *
     * 优先级：完整日期 > 相对日期 > `M月D日` > `M-D` 或 `M/D`。后者能被前者覆盖时不会被误用
     * （`2026-12-05` 不会被当成 `12-05`）。
     *
     * @param text 任意文案，可以是整条短信、通知正文、OCR 全文或一句话速记
     * @param fallbackMillis 基准时间，用于补年份、补时:分
     * @return epoch 毫秒；文本里没有任何日期时返回 `null`
     */
    fun extractTimestamp(text: String, fallbackMillis: Long = System.currentTimeMillis()): Long? {
        if (text.isBlank()) return null
        val normalized = normalize(text)
        val today = dateOf(fallbackMillis)
        val fallbackTime = clockOf(fallbackMillis)

        val full = FULL_DATE_TIME.find(normalized)
        if (full != null) {
            val date = safeDate(
                full.groupValues[1].toIntOrNull(),
                full.groupValues[2].toIntOrNull(),
                full.groupValues[3].toIntOrNull()
            )
            if (date != null) {
                val time = parseTime(
                    full.groupValues[4], full.groupValues[5], full.groupValues[6]
                ) ?: fallbackTime
                return toMillis(date, time)
            }
        }

        val relative = RELATIVE_DATE.find(normalized)
        if (relative != null) {
            val base = relativeDate(relative.groupValues[1], today)
            if (base != null) {
                val time = parseTime(
                    relative.groupValues[2], relative.groupValues[3], relative.groupValues[4]
                ) ?: fallbackTime
                return toMillis(base, time)
            }
        }

        val monthDay = MONTH_DAY_TIME.find(normalized)
        if (monthDay != null) {
            val date = inferYear(
                monthDay.groupValues[1].toIntOrNull(),
                monthDay.groupValues[2].toIntOrNull(),
                today
            )
            if (date != null) {
                val time = parseTime(
                    monthDay.groupValues[3], monthDay.groupValues[4], monthDay.groupValues[5]
                ) ?: fallbackTime
                return toMillis(date, time)
            }
        }

        val dashed = DASH_MONTH_DAY.find(normalized)
        if (dashed != null) {
            val date = inferYear(
                dashed.groupValues[1].toIntOrNull(),
                dashed.groupValues[2].toIntOrNull(),
                today
            )
            if (date != null) {
                val time = parseTime(
                    dashed.groupValues[3], dashed.groupValues[4], dashed.groupValues[5]
                ) ?: fallbackTime
                return toMillis(date, time)
            }
        }

        return null
    }

    /**
     * 识别长截图里的「日期分组头」。
     *
     * 只接受整行就是日期的行。`12月5日 18:22` 这种行内日期不算分组头，它属于某一条账单。
     *
     * @param line 单行文本
     * @param nowMillis 基准时间，用于补年份与解析「今天/昨天/前天」
     * @return 分组头对应的日期；不是分组头返回 `null`
     */
    fun extractDateHeader(line: String, nowMillis: Long = System.currentTimeMillis()): LocalDate? {
        if (line.isBlank()) return null
        val trimmed = normalize(line).trim().trim(*HEADER_TRIM_CHARS).trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_HEADER_LENGTH) return null
        val today = dateOf(nowMillis)

        val relative = HEADER_RELATIVE.find(trimmed)
        if (relative != null && relative.value.length == trimmed.length) {
            return relativeDate(relative.groupValues[1], today)
        }

        val full = HEADER_FULL_DATE.find(trimmed)
        if (full != null && full.value.length == trimmed.length) {
            return safeDate(
                full.groupValues[1].toIntOrNull(),
                full.groupValues[2].toIntOrNull(),
                full.groupValues[3].toIntOrNull()
            )
        }

        val yearMonth = HEADER_YEAR_MONTH.find(trimmed)
        if (yearMonth != null && yearMonth.value.length == trimmed.length) {
            return safeDate(
                yearMonth.groupValues[1].toIntOrNull(),
                yearMonth.groupValues[2].toIntOrNull(),
                1
            )
        }

        val monthDay = HEADER_MONTH_DAY.find(trimmed)
        if (monthDay != null && monthDay.value.length == trimmed.length) {
            return inferYear(
                monthDay.groupValues[1].toIntOrNull(),
                monthDay.groupValues[2].toIntOrNull(),
                today
            )
        }

        return null
    }

    /**
     * 把继承来的日期与行内时间拼成 epoch 毫秒。
     *
     * @param date 分组头给出的日期
     * @param timeText 行内时间文本，允许 `14:23`、`14:23:05`、`14时23分`；为空时取基准时间的时:分
     * @param fallbackMillis 基准时间
     */
    fun combineDateAndTime(date: LocalDate, timeText: String, fallbackMillis: Long): Long {
        val match = TIME_ONLY.find(timeText)
        val time = if (match == null) {
            clockOf(fallbackMillis)
        } else {
            parseTime(
                match.groupValues[1], match.groupValues[2], match.groupValues[3]
            ) ?: clockOf(fallbackMillis)
        }
        return toMillis(date, time)
    }

    // ------------------------------------------------------------------ 内部实现

    /** 全角数字、全角冒号、不换行空格归一化，让后面的正则只处理一种写法。 */
    private fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            val mapped = when (ch) {
                in '０'..'９' -> ('0'.code + (ch - '０')).toChar()
                '：' -> ':'
                '\u00A0', '\u3000' -> ' '
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    /** 基准时间 -> 日期；非法或缺失时退回今天，保证调用方永远拿到一个可用日期。 */
    private fun dateOf(millis: Long): LocalDate =
        if (millis <= 0L) {
            LocalDate.now(ZONE)
        } else {
            Instant.ofEpochMilli(millis).atZone(ZONE).toLocalDate()
        }

    /** 基准时间的时:分，秒归零：只给到「日」的日期不会带上随机的秒。 */
    private fun clockOf(millis: Long): LocalTime {
        if (millis <= 0L) return LocalTime.of(DEFAULT_HOUR, DEFAULT_MINUTE)
        val time = Instant.ofEpochMilli(millis).atZone(ZONE).toLocalTime()
        return LocalTime.of(time.hour, time.minute)
    }

    /** 相对日期词 -> 具体日期。 */
    private fun relativeDate(token: String, today: LocalDate): LocalDate? = when (token) {
        "今天", "今日" -> today
        "昨天", "昨日" -> today.minusDays(1)
        "前天" -> today.minusDays(2)
        "大前天" -> today.minusDays(3)
        else -> null
    }

    /**
     * 补年份加跨年判断。
     *
     * 例：基准 2026-01-05 读到 `12月04日`，先组装成 2026-12-04，比基准晚太多，
     * 说明是去年的账单，减 1 年得到 2025-12-04。
     */
    private fun inferYear(month: Int?, day: Int?, today: LocalDate): LocalDate? {
        if (month == null || day == null) return null
        val current = safeDate(today.year, month, day) ?: safeDate(today.year - 1, month, day)
        if (current == null) return null
        if (current.isAfter(today.plusDays(1))) {
            return safeDate(today.year - 1, month, day) ?: current
        }
        return current
    }

    /** 构造合法日期；月日越界或 2 月 30 日这类不存在的日期返回 `null`（不抛异常）。 */
    private fun safeDate(year: Int?, month: Int?, day: Int?): LocalDate? {
        if (year == null || month == null || day == null) return null
        if (year < 1970 || year > 2200) return null
        if (month !in 1..12) return null
        if (day !in 1..31) return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    /** 时:分(:秒) 转 [LocalTime]；任一字段为空或越界返回 `null`，交给调用方用基准时间补。 */
    private fun parseTime(hourText: String, minuteText: String, secondText: String): LocalTime? {
        val hour = hourText.toIntOrNull() ?: return null
        val minute = minuteText.toIntOrNull() ?: return null
        val second = if (secondText.isBlank()) 0 else (secondText.toIntOrNull() ?: return null)
        if (hour !in 0..23) return null
        if (minute !in 0..59) return null
        if (second !in 0..59) return null
        return LocalTime.of(hour, minute, second)
    }

    /** 日期加时间转 epoch 毫秒（本地时区，自动处理夏令时空档）。 */
    private fun toMillis(date: LocalDate, time: LocalTime): Long =
        LocalDateTime.of(date, time).atZone(ZONE).toInstant().toEpochMilli()
}
