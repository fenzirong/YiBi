package com.autoledger.app.stats

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.StatsPeriod
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 统计聚合与 CSV 导出的单元测试。
 *
 * 所有时间都通过本地时区的 [Calendar] 构造，因此断言与运行机器的时区无关（2024-05-15 当天在任何
 * 时区都是周三）。
 */
class StatisticsCalculatorTest {

    private lateinit var calculator: StatisticsCalculator
    private lateinit var csvExporter: CsvExporter

    /** 2024-05-15（周三）12:30 —— 周区间为 05-13 ~ 05-20，月区间为 05-01 ~ 06-01。 */
    private val reference: Long = millis(2024, Calendar.MAY, 15, hour = 12, minute = 30)

    @Before
    fun setUp() {
        calculator = StatisticsCalculator()
        csvExporter = CsvExporter()
    }

    // ------------------------------------------------------------------ 周期边界

    @Test
    fun `week range starts on monday midnight`() {
        val (start, end) = calculator.getPeriodRange(StatsPeriod.WEEK, reference)

        val startCalendar = calendarOf(start)
        assertEquals(2024, startCalendar.get(Calendar.YEAR))
        assertEquals(Calendar.MAY, startCalendar.get(Calendar.MONTH))
        assertEquals(13, startCalendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.MONDAY, startCalendar.get(Calendar.DAY_OF_WEEK))
        assertEquals(0, startCalendar.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, startCalendar.get(Calendar.MINUTE))
        assertEquals(0, startCalendar.get(Calendar.SECOND))
        assertEquals(0, startCalendar.get(Calendar.MILLISECOND))

        val endCalendar = calendarOf(end)
        assertEquals(20, endCalendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.MONDAY, endCalendar.get(Calendar.DAY_OF_WEEK))
    }

    @Test
    fun `month range covers the whole calendar month`() {
        val (start, end) = calculator.getPeriodRange(StatsPeriod.MONTH, reference)

        val startCalendar = calendarOf(start)
        assertEquals(Calendar.MAY, startCalendar.get(Calendar.MONTH))
        assertEquals(1, startCalendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, startCalendar.get(Calendar.HOUR_OF_DAY))

        val endCalendar = calendarOf(end)
        assertEquals(Calendar.JUNE, endCalendar.get(Calendar.MONTH))
        assertEquals(1, endCalendar.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `year range covers the whole calendar year`() {
        val (start, end) = calculator.getPeriodRange(StatsPeriod.YEAR, reference)

        val startCalendar = calendarOf(start)
        assertEquals(Calendar.JANUARY, startCalendar.get(Calendar.MONTH))
        assertEquals(1, startCalendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(2024, startCalendar.get(Calendar.YEAR))

        val endCalendar = calendarOf(end)
        assertEquals(Calendar.JANUARY, endCalendar.get(Calendar.MONTH))
        assertEquals(1, endCalendar.get(Calendar.DAY_OF_MONTH))
        assertEquals(2025, endCalendar.get(Calendar.YEAR))
    }

    // ------------------------------------------------------------------ 汇总

    @Test
    fun `weekly totals exclude transfers and out of range rows`() {
        val transactions = listOf(
            expense(10_000L, millis(2024, Calendar.MAY, 15, hour = 12)),
            expense(2_000L, millis(2024, Calendar.MAY, 13, hour = 9)),
            income(5_000L, millis(2024, Calendar.MAY, 15, hour = 18)),
            transfer(9_999L, millis(2024, Calendar.MAY, 16, hour = 8)),
            // 上周日，必须被排除
            expense(7_777L, millis(2024, Calendar.MAY, 12, hour = 12))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.WEEK, reference)

        assertEquals(StatsPeriod.WEEK, summary.period)
        assertEquals(12_000L, summary.totalExpenseCents)
        assertEquals(5_000L, summary.totalIncomeCents)
        assertEquals(-7_000L, summary.netBalanceCents)
        // 转账也算一笔记录，但不进收支
        assertEquals(4, summary.transactionCount)
    }

    @Test
    fun `monthly summary aggregates income and expense`() {
        val transactions = listOf(
            expense(31_000L, millis(2024, Calendar.MAY, 5, hour = 10)),
            income(100_000L, millis(2024, Calendar.MAY, 10, hour = 10)),
            // 下月 1 日 00:00 已越界
            expense(50_000L, millis(2024, Calendar.JUNE, 1))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(31_000L, summary.totalExpenseCents)
        assertEquals(100_000L, summary.totalIncomeCents)
        assertEquals(69_000L, summary.netBalanceCents)
        assertEquals(2, summary.transactionCount)
    }

    @Test
    fun `daily average divides by elapsed days`() {
        // 5/1 到 5/15 已经过 15 天，31000 / 15 = 2066（整数除法）
        val transactions = listOf(expense(31_000L, millis(2024, Calendar.MAY, 1, hour = 1)))

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(31_000L / 15L, summary.dailyAverageExpenseCents)
    }

    @Test
    fun `empty ledger yields a zeroed but well formed summary`() {
        val summary = calculator.calculate(emptyList(), StatsPeriod.MONTH, reference)

        assertEquals(0L, summary.totalExpenseCents)
        assertEquals(0L, summary.totalIncomeCents)
        assertEquals(0L, summary.netBalanceCents)
        assertEquals(0L, summary.dailyAverageExpenseCents)
        assertEquals(0, summary.transactionCount)
        assertTrue(summary.categoryStats.isEmpty())
        assertTrue(summary.channelStats.isEmpty())
        // 趋势图仍保留整月空桶，画布形状才稳定
        assertEquals(31, summary.trendPoints.size)
        assertTrue(summary.trendPoints.all { it.expenseCents == 0L && it.incomeCents == 0L })
    }

    // ------------------------------------------------------------------ 分类占比

    @Test
    fun `category percentages are shares of total expense`() {
        val transactions = listOf(
            expense(6_000L, millis(2024, Calendar.MAY, 3), categoryId = CAT_FOOD),
            expense(
                4_000L,
                millis(2024, Calendar.MAY, 4),
                categoryId = CAT_TRANSPORT,
                categoryName = "交通出行"
            ),
            income(50_000L, millis(2024, Calendar.MAY, 4))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(2, summary.categoryStats.size)
        // 收入分类不参与支出构成
        assertFalse(summary.categoryStats.any { it.categoryId == CAT_SALARY })

        val first = summary.categoryStats[0]
        assertEquals(CAT_FOOD, first.categoryId)
        assertEquals(6_000L, first.amountCents)
        assertEquals(0.6f, first.percentage, 0.001f)
        assertEquals(1, first.count)

        val second = summary.categoryStats[1]
        assertEquals(CAT_TRANSPORT, second.categoryId)
        assertEquals("交通出行", second.categoryName)
        assertEquals(0.4f, second.percentage, 0.001f)

        assertEquals(
            1.0f,
            summary.categoryStats.sumOf { it.percentage.toDouble() }.toFloat(),
            0.001f
        )
    }

    @Test
    fun `category stats group repeated rows and sort by amount`() {
        val transactions = listOf(
            expense(1_000L, millis(2024, Calendar.MAY, 3), categoryId = CAT_FOOD),
            expense(2_000L, millis(2024, Calendar.MAY, 4), categoryId = CAT_FOOD),
            expense(
                5_000L,
                millis(2024, Calendar.MAY, 5),
                categoryId = CAT_SHOPPING,
                categoryName = "购物消费"
            )
        )

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(2, summary.categoryStats.size)
        assertEquals(CAT_SHOPPING, summary.categoryStats[0].categoryId)
        assertEquals(5_000L, summary.categoryStats[0].amountCents)
        assertEquals(CAT_FOOD, summary.categoryStats[1].categoryId)
        assertEquals(3_000L, summary.categoryStats[1].amountCents)
        assertEquals(2, summary.categoryStats[1].count)
        assertEquals(0.375f, summary.categoryStats[1].percentage, 0.001f)
    }

    // ------------------------------------------------------------------ 趋势

    @Test
    fun `weekly trend has seven monday first buckets`() {
        val transactions = listOf(
            expense(2_000L, millis(2024, Calendar.MAY, 13, hour = 9)),
            expense(10_000L, millis(2024, Calendar.MAY, 15, hour = 12)),
            income(5_000L, millis(2024, Calendar.MAY, 19, hour = 20))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.WEEK, reference)

        assertEquals(7, summary.trendPoints.size)
        assertEquals(
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日"),
            summary.trendPoints.map { it.label }
        )
        assertEquals(2_000L, summary.trendPoints[0].expenseCents)
        assertEquals(10_000L, summary.trendPoints[2].expenseCents)
        assertEquals(5_000L, summary.trendPoints[6].incomeCents)
        assertEquals(0L, summary.trendPoints[3].expenseCents)
    }

    @Test
    fun `monthly trend has one bucket per calendar day`() {
        val transactions = listOf(
            expense(1_234L, millis(2024, Calendar.MAY, 5, hour = 10)),
            income(5_678L, millis(2024, Calendar.MAY, 31, hour = 10))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(31, summary.trendPoints.size)
        assertEquals("1", summary.trendPoints.first().label)
        assertEquals("31", summary.trendPoints.last().label)
        assertEquals(1_234L, summary.trendPoints[4].expenseCents)
        assertEquals(5_678L, summary.trendPoints[30].incomeCents)
    }

    @Test
    fun `yearly trend has twelve month buckets`() {
        val transactions = listOf(
            expense(3_000L, millis(2024, Calendar.MARCH, 3)),
            income(8_000L, millis(2024, Calendar.DECEMBER, 25))
        )

        val summary = calculator.calculate(transactions, StatsPeriod.YEAR, reference)

        assertEquals(12, summary.trendPoints.size)
        assertEquals("1月", summary.trendPoints.first().label)
        assertEquals("12月", summary.trendPoints.last().label)
        assertEquals(3_000L, summary.trendPoints[2].expenseCents)
        assertEquals(8_000L, summary.trendPoints[11].incomeCents)
        assertEquals(0L, summary.trendPoints[0].expenseCents)
    }

    // ------------------------------------------------------------------ 渠道

    @Test
    fun `channel stats aggregate by channel with counts`() {
        val transactions = listOf(
            expense(3_000L, millis(2024, Calendar.MAY, 3), channel = PaymentChannel.WECHAT),
            expense(3_000L, millis(2024, Calendar.MAY, 4), channel = PaymentChannel.WECHAT),
            expense(4_000L, millis(2024, Calendar.MAY, 5), channel = PaymentChannel.ALIPAY)
        )

        val summary = calculator.calculate(transactions, StatsPeriod.MONTH, reference)

        assertEquals(2, summary.channelStats.size)
        assertEquals(PaymentChannel.WECHAT, summary.channelStats[0].channel)
        assertEquals(6_000L, summary.channelStats[0].amountCents)
        assertEquals(0.6f, summary.channelStats[0].percentage, 0.001f)
        assertEquals(2, summary.channelStats[0].count)

        assertEquals(PaymentChannel.ALIPAY, summary.channelStats[1].channel)
        assertEquals(0.4f, summary.channelStats[1].percentage, 0.001f)
        assertEquals(1, summary.channelStats[1].count)
    }

    // ------------------------------------------------------------------ CSV

    @Test
    fun `csv export starts with a utf8 bom and a header row`() {
        val csv = csvExporter.exportToCsv(emptyList())

        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.trimEnd().lines()
        assertEquals(1, lines.size)
        assertEquals(
            "日期,时间,类型,金额(元),分类,商户/对方,支付渠道,捕获来源,账户,卡号后四位,备注,是否已确认",
            lines.first().removePrefix("\uFEFF")
        )
        assertTrue(csv.endsWith("\r\n"))
    }

    @Test
    fun `csv export formats money and enums`() {
        val csv = csvExporter.exportToCsv(
            listOf(
                expense(1_234L, millis(2024, Calendar.MAY, 5, hour = 9)),
                income(100_000L, millis(2024, Calendar.MAY, 6, hour = 9))
            )
        )

        val lines = csv.removePrefix("\uFEFF").trimEnd().lines()
        assertEquals(3, lines.size)
        assertTrue(lines[1].contains("2024-05-05"))
        assertTrue(lines[1].contains("09:00:00"))
        assertTrue(lines[1].contains("支出"))
        assertTrue(lines[1].contains("12.34"))
        assertTrue(lines[1].contains("微信"))
        assertTrue(lines[1].contains("通知监听"))
        assertTrue(lines[2].contains("收入"))
        assertTrue(lines[2].contains("1000.00"))
    }

    @Test
    fun `csv export escapes separators and quotes`() {
        val csv = csvExporter.exportToCsv(
            listOf(
                expense(
                    500L,
                    millis(2024, Calendar.MAY, 5, hour = 9),
                    merchant = "瑞幸,咖啡\"店"
                )
            )
        )

        val lines = csv.removePrefix("\uFEFF").trimEnd().lines()
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("\"瑞幸,咖啡\"\"店\""))
    }

    @Test
    fun `csv export writes cents with two decimals`() {
        val csv = csvExporter.exportToCsv(
            listOf(
                expense(5L, millis(2024, Calendar.MAY, 5, hour = 9)),
                expense(0L, millis(2024, Calendar.MAY, 5, hour = 10))
            )
        )

        val lines = csv.removePrefix("\uFEFF").trimEnd().lines()
        assertTrue(lines[1].contains("0.05"))
        assertTrue(lines[2].contains("0.00"))
    }

    // ------------------------------------------------------------------ 构造辅助

    private fun expense(
        amountCents: Long,
        timestamp: Long,
        categoryId: Long = CAT_FOOD,
        categoryName: String = "餐饮美食",
        channel: PaymentChannel = PaymentChannel.WECHAT,
        merchant: String = "测试商户"
    ): Transaction = transaction(
        amountCents = amountCents,
        timestamp = timestamp,
        type = TransactionType.EXPENSE,
        categoryId = categoryId,
        categoryName = categoryName,
        channel = channel,
        merchant = merchant
    )

    private fun income(
        amountCents: Long,
        timestamp: Long,
        categoryId: Long = CAT_SALARY,
        channel: PaymentChannel = PaymentChannel.BANK_CARD
    ): Transaction = transaction(
        amountCents = amountCents,
        timestamp = timestamp,
        type = TransactionType.INCOME,
        categoryId = categoryId,
        categoryName = "工资薪酬",
        channel = channel,
        merchant = "工资"
    )

    private fun transfer(amountCents: Long, timestamp: Long): Transaction = transaction(
        amountCents = amountCents,
        timestamp = timestamp,
        type = TransactionType.TRANSFER,
        categoryId = CAT_TRANSFER,
        categoryName = "内部转账",
        channel = PaymentChannel.BANK_CARD,
        merchant = "内部转账"
    )

    private fun transaction(
        amountCents: Long,
        timestamp: Long,
        type: TransactionType,
        categoryId: Long,
        categoryName: String,
        channel: PaymentChannel,
        merchant: String
    ): Transaction = Transaction(
        amountCents = amountCents,
        type = type,
        categoryId = categoryId,
        categoryName = categoryName,
        categoryColorHex = 0xFFFF7043,
        categoryIcon = "restaurant",
        merchant = merchant,
        channel = channel,
        source = CaptureSource.NOTIFICATION,
        accountName = "零钱",
        cardLast4 = null,
        rawText = "",
        note = "",
        timestamp = timestamp,
        isConfirmed = true,
        fingerprint = ""
    )

    private fun millis(
        year: Int,
        month: Int,
        dayOfMonth: Int,
        hour: Int = 0,
        minute: Int = 0
    ): Long = Calendar.getInstance().apply {
        clear()
        set(year, month, dayOfMonth, hour, minute, 0)
    }.timeInMillis

    private fun calendarOf(timeMillis: Long): Calendar =
        Calendar.getInstance().apply { timeInMillis = timeMillis }

    private companion object {
        const val CAT_FOOD: Long = 1L
        const val CAT_TRANSPORT: Long = 2L
        const val CAT_SHOPPING: Long = 3L
        const val CAT_SALARY: Long = 13L
        const val CAT_TRANSFER: Long = 17L
    }
}
