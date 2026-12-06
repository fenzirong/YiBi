package com.autoledger.app.parser

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 订单时间抽取的回归用例。
 *
 * 断言全部用「本地时区 + [LocalDateTime]」算期望值，而不是写死 epoch 数字，
 * 这样在 UTC / Asia/Shanghai 等任何时区跑 CI 都不会误报。
 */
class OrderDateParserTest {

    private val zone: ZoneId = ZoneId.systemDefault()

    /** 基准时间：2026-12-06 15:50:51，方便断言「12月5日 = 周六」这类分组头。 */
    private val now: Long = millisOf(2026, 12, 6, 15, 50, 51)

    private fun millisOf(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0
    ): Long = LocalDateTime.of(year, month, day, hour, minute, second)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    // ------------------------------------------------------------------ 完整日期 + 时间

    @Test
    fun `iso datetime with seconds is parsed`() {
        val text = "订单时间 2026-12-05 14:23:10"
        assertEquals(millisOf(2026, 12, 5, 14, 23, 10), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `slash datetime without seconds is parsed`() {
        val text = "2026/12/05 14:23"
        assertEquals(millisOf(2026, 12, 5, 14, 23), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `chinese datetime with day marker is parsed`() {
        val text = "支付时间 2026年12月05日 14:23"
        assertEquals(millisOf(2026, 12, 5, 14, 23), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `chinese datetime with shi and fen is parsed`() {
        val text = "2026年12月5日14时23分"
        assertEquals(millisOf(2026, 12, 5, 14, 23), OrderDateParser.extractTimestamp(text, now))
    }

    // ------------------------------------------------------------------ 只有日期

    @Test
    fun `date only keeps the clock from fallback and zeroes seconds`() {
        val text = "交易日期 2026-12-05"
        // 基准是 15:50:51，只到「日」的日期取时:分、秒归零。
        assertEquals(millisOf(2026, 12, 5, 15, 50), OrderDateParser.extractTimestamp(text, now))
    }

    // ------------------------------------------------------------------ 月日 + 时间

    @Test
    fun `chinese month day with time is parsed`() {
        val text = "12月04日 18:22"
        assertEquals(millisOf(2026, 12, 4, 18, 22), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `chinese month day without space is parsed`() {
        val text = "12月4日18:22"
        assertEquals(millisOf(2026, 12, 4, 18, 22), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `dash month day with time is parsed`() {
        val text = "12-04 18:22"
        assertEquals(millisOf(2026, 12, 4, 18, 22), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `slash month day with time is parsed`() {
        val text = "12/04 08:30"
        assertEquals(millisOf(2026, 12, 4, 8, 30), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `month day only inherits the fallback clock`() {
        val text = "12月4日"
        assertEquals(millisOf(2026, 12, 4, 15, 50), OrderDateParser.extractTimestamp(text, now))
    }

    @Test
    fun `bank sms carries the real order time`() {
        val text = "您尾号8848卡12月04日18:22消费35.80元"
        assertEquals(millisOf(2026, 12, 4, 18, 22), OrderDateParser.extractTimestamp(text, now))
    }

    // ------------------------------------------------------------------ 跨年推断

    @Test
    fun `december date seen in january rolls back one year`() {
        val january = millisOf(2026, 1, 5, 9, 10, 30)
        val text = "12月04日 18:22"
        assertEquals(
            millisOf(2025, 12, 4, 18, 22),
            OrderDateParser.extractTimestamp(text, january)
        )
    }

    @Test
    fun `month day one day ahead stays in the current year`() {
        // 基准 2026-12-06，读到 12月7日：只晚一天（today + 1），不算跨年，仍是 2026。
        val text = "12月7日 10:00"
        assertEquals(millisOf(2026, 12, 7, 10, 0), OrderDateParser.extractTimestamp(text, now))
    }

    // ------------------------------------------------------------------ 相对日期

    @Test
    fun `today with time is parsed`() {
        assertEquals(
            millisOf(2026, 12, 6, 14, 20),
            OrderDateParser.extractTimestamp("今天 14:20", now)
        )
    }

    @Test
    fun `yesterday with time is parsed`() {
        assertEquals(
            millisOf(2026, 12, 5, 19, 35),
            OrderDateParser.extractTimestamp("昨天 19:35", now)
        )
    }

    @Test
    fun `day before yesterday with time is parsed`() {
        assertEquals(
            millisOf(2026, 12, 4, 8, 12),
            OrderDateParser.extractTimestamp("前天 08:12", now)
        )
    }

    @Test
    fun `zuori with time is parsed`() {
        assertEquals(
            millisOf(2026, 12, 5, 10, 0),
            OrderDateParser.extractTimestamp("昨日 10:00", now)
        )
    }

    // ------------------------------------------------------------------ 反例

    @Test
    fun `text without any date returns null`() {
        assertNull(OrderDateParser.extractTimestamp("瑞幸咖啡 19.9 微信 支付成功", now))
    }

    @Test
    fun `blank text returns null`() {
        assertNull(OrderDateParser.extractTimestamp("   \n ", now))
    }

    @Test
    fun `bare product code is not mistaken for a date`() {
        // `7-11便利店` 不是日期：短横线月日后面必须跟着空白或行尾。
        assertNull(OrderDateParser.extractTimestamp("7-11便利店", now))
    }

    // ------------------------------------------------------------------ 分组头

    @Test
    fun `relative group headers resolve against now`() {
        assertEquals(LocalDate.of(2026, 12, 6), OrderDateParser.extractDateHeader("今天", now))
        assertEquals(LocalDate.of(2026, 12, 5), OrderDateParser.extractDateHeader("昨天", now))
        assertEquals(LocalDate.of(2026, 12, 4), OrderDateParser.extractDateHeader("前天", now))
    }

    @Test
    fun `month day group headers resolve against now`() {
        assertEquals(LocalDate.of(2026, 12, 5), OrderDateParser.extractDateHeader("12月5日", now))
    }

    @Test
    fun `month day group header may carry a weekday`() {
        assertEquals(LocalDate.of(2026, 12, 5), OrderDateParser.extractDateHeader("12月5日 周六", now))
    }

    @Test
    fun `full date group headers are parsed`() {
        assertEquals(
            LocalDate.of(2026, 12, 5),
            OrderDateParser.extractDateHeader("2026年12月5日", now)
        )
        assertEquals(
            LocalDate.of(2026, 12, 5),
            OrderDateParser.extractDateHeader("2026-12-05", now)
        )
        assertEquals(
            LocalDate.of(2026, 12, 5),
            OrderDateParser.extractDateHeader("2026年12月5日 周六", now)
        )
    }

    @Test
    fun `year month header resolves to the first day of that month`() {
        assertEquals(
            LocalDate.of(2026, 11, 1),
            OrderDateParser.extractDateHeader("2026年11月", now)
        )
    }

    @Test
    fun `row line with time is not a group header`() {
        assertNull(OrderDateParser.extractDateHeader("12月5日 18:22", now))
        assertNull(OrderDateParser.extractDateHeader("12月5日 18:22 瑞幸咖啡", now))
    }

    @Test
    fun `merchant line is not a group header`() {
        assertNull(OrderDateParser.extractDateHeader("瑞幸咖啡(国贸店)", now))
        assertNull(OrderDateParser.extractDateHeader("", now))
    }

    // ------------------------------------------------------------------ 组合日期与时间

    @Test
    fun `combine date and time builds the expected instant`() {
        val date = LocalDate.of(2026, 12, 1)
        assertEquals(
            millisOf(2026, 12, 1, 14, 23),
            OrderDateParser.combineDateAndTime(date, "14:23", now)
        )
        assertEquals(
            millisOf(2026, 12, 1, 14, 23, 5),
            OrderDateParser.combineDateAndTime(date, "14:23:05", now)
        )
    }

    @Test
    fun `combine date without time falls back to the reference clock`() {
        val date = LocalDate.of(2026, 12, 1)
        val combined = OrderDateParser.combineDateAndTime(date, "", now)
        assertNotNull(combined)
        assertEquals(millisOf(2026, 12, 1, 15, 50), combined)
    }
}
