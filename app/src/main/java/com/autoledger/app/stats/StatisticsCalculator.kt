package com.autoledger.app.stats

import com.autoledger.app.model.CategoryStat
import com.autoledger.app.model.ChannelStat
import com.autoledger.app.model.DaySummary
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.StatsPeriod
import com.autoledger.app.model.StatsSummary
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.model.TrendPoint
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Calendar

/**
 * Aggregation for the statistics screen.
 *
 * Everything is computed from an in-memory `List<Transaction>` so the ViewModel can hand over the same
 * snapshot the list already renders — no second query, no chance of the summary disagreeing with the
 * rows on screen.
 *
 * Conventions (mirroring [com.autoledger.app.model]):
 *  - money in cents, so sums stay exact `Long`s; only the ratios become `Float`
 *  - a period is the half-open range `[start, end)`, and every bucket boundary is a **local** midnight
 *  - `TRANSFER` rows are counted in `transactionCount` but excluded from expense / income totals, so
 *    moving money between your own accounts never inflates either side
 *  - `percentage` fields are fractions in `0f..1f` (the UI normalises, but stays consistent with it)
 */
class StatisticsCalculator {

    /**
     * Half-open `[start, end)` bounds of [period] containing [referenceTimeMillis].
     *
     * Weeks are Monday-based regardless of the device locale, matching the labels used by
     * [calculate]'s trend buckets.
     */
    fun getPeriodRange(
        period: StatsPeriod,
        referenceTimeMillis: Long = System.currentTimeMillis()
    ): Pair<Long, Long> {
        val calendar = newCalendar(referenceTimeMillis)

        return when (period) {
            StatsPeriod.WEEK -> {
                zeroTime(calendar)
                // 1 = Sunday .. 7 = Saturday. Shifting by days instead of pinning WEEK_OF_MONTH /
                // DAY_OF_WEEK keeps the result independent of the locale's week rules and of how
                // Calendar resolves competing pinned fields.
                val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
                val offset = (dayOfWeek - Calendar.MONDAY + DAYS_PER_WEEK) % DAYS_PER_WEEK
                calendar.add(Calendar.DAY_OF_YEAR, -offset)
                val start = calendar.timeInMillis
                calendar.add(Calendar.DAY_OF_YEAR, DAYS_PER_WEEK)
                start to calendar.timeInMillis
            }

            StatsPeriod.MONTH -> {
                zeroTime(calendar)
                calendar.set(Calendar.DAY_OF_MONTH, 1)
                val start = calendar.timeInMillis
                calendar.add(Calendar.MONTH, 1)
                start to calendar.timeInMillis
            }

            StatsPeriod.YEAR -> {
                zeroTime(calendar)
                calendar.set(Calendar.DAY_OF_MONTH, 1)
                calendar.set(Calendar.MONTH, Calendar.JANUARY)
                val start = calendar.timeInMillis
                calendar.add(Calendar.YEAR, 1)
                start to calendar.timeInMillis
            }
        }
    }

    /**
     * Builds the full [StatsSummary] for [period].
     *
     * [referenceTimeMillis] both selects the period and defines "how far into the period we are" for
     * the daily average: asking for this month on the 5th divides by 5, not by 30, so an early-month
     * average is not artificially deflated.
     */
    fun calculate(
        transactions: List<Transaction>,
        period: StatsPeriod,
        referenceTimeMillis: Long = System.currentTimeMillis()
    ): StatsSummary {
        val (start, end) = getPeriodRange(period, referenceTimeMillis)
        val inRange = transactions.filter { it.timestamp in start until end }

        var expenseCents = 0L
        var incomeCents = 0L
        inRange.forEach { transaction ->
            when (transaction.type) {
                TransactionType.EXPENSE -> expenseCents += transaction.amountCents
                TransactionType.INCOME -> incomeCents += transaction.amountCents
                TransactionType.TRANSFER -> Unit
            }
        }

        val elapsed = elapsedDays(start, end, referenceTimeMillis)

        return StatsSummary(
            period = period,
            totalExpenseCents = expenseCents,
            totalIncomeCents = incomeCents,
            netBalanceCents = incomeCents - expenseCents,
            dailyAverageExpenseCents = if (elapsed > 0L) expenseCents / elapsed else 0L,
            transactionCount = inRange.size,
            categoryStats = buildCategoryStats(inRange, expenseCents),
            trendPoints = buildTrendPoints(inRange, period, start),
            channelStats = buildChannelStats(inRange, expenseCents)
        )
    }

    /**
     * Per-day totals for one calendar month, keyed by day-of-month.
     *
     * Backs the month-grid / heat-map view, which needs one cell per real day rather than the
     * zero-filled 7-or-12-bucket trend used by the bar chart.
     *
     * Contract:
     *  - keys are day-of-month values `1..daysInMonth` (28, 29, 30 or 31 depending on [year] /
     *    [month]); every real day is present, zero-filled, so a caller can index without `null`
     *    checks. Days past the end of the month are simply absent — February never grows a 31st.
     *  - a row is bucketed by its **local** date (`ZoneId.systemDefault()`), so a 23:30 purchase
     *    stays on the day the user experienced, and a DST shift does not move it.
     *  - rows outside [year] / [month] are ignored, so the caller may hand over an unfiltered list.
     *  - `TRANSFER` rows still count towards [DaySummary.count] but contribute nothing to
     *    expense / income, exactly as in [calculate].
     *  - an impossible month (`month` outside `1..12`) returns an empty map instead of throwing.
     */
    fun calculateCalendarMonth(
        transactions: List<Transaction>,
        year: Int,
        month: Int
    ): Map<Int, DaySummary> {
        val daysInMonth = monthLength(year, month)
        if (daysInMonth == 0) return emptyMap()

        val zone = ZoneId.systemDefault()
        val expenseCents = LongArray(daysInMonth + 1)
        val incomeCents = LongArray(daysInMonth + 1)
        val counts = IntArray(daysInMonth + 1)

        transactions.forEach { transaction ->
            val date = Instant.ofEpochMilli(transaction.timestamp).atZone(zone).toLocalDate()
            if (date.year != year || date.monthValue != month) return@forEach
            val day = date.dayOfMonth
            if (day !in 1..daysInMonth) return@forEach
            counts[day] += 1
            when (transaction.type) {
                TransactionType.EXPENSE -> expenseCents[day] += transaction.amountCents
                TransactionType.INCOME -> incomeCents[day] += transaction.amountCents
                TransactionType.TRANSFER -> Unit
            }
        }

        return (1..daysInMonth).associateWith { day ->
            DaySummary(
                year = year,
                month = month,
                day = day,
                expenseCents = expenseCents[day],
                incomeCents = incomeCents[day],
                count = counts[day]
            )
        }
    }

    /** Days in [month] of [year]; `0` when the pair is not a real month (callers treat it as empty). */
    private fun monthLength(year: Int, month: Int): Int =
        if (month !in 1..MONTHS_PER_YEAR) 0 else YearMonth.of(year, month).lengthOfMonth()

    // ---------------------------------------------------------------------------------------
    // Category breakdown
    // ---------------------------------------------------------------------------------------

    /** Expense-only split, largest first; percentages are shares of [totalExpenseCents]. */
    private fun buildCategoryStats(
        inRange: List<Transaction>,
        totalExpenseCents: Long
    ): List<CategoryStat> {
        if (inRange.isEmpty()) return emptyList()

        return inRange.asSequence()
            .filter { it.type == TransactionType.EXPENSE }
            .groupBy { it.categoryId }
            .map { (categoryId, rows) ->
                val amountCents = rows.sumOf { it.amountCents }
                val sample = rows.first()
                CategoryStat(
                    categoryId = categoryId,
                    categoryName = sample.categoryName.ifBlank { UNCATEGORIZED_NAME },
                    colorHex = sample.categoryColorHex,
                    iconName = sample.categoryIcon.ifBlank { DEFAULT_ICON },
                    amountCents = amountCents,
                    percentage = shareOf(amountCents, totalExpenseCents),
                    count = rows.size
                )
            }
            .sortedWith(compareByDescending<CategoryStat> { it.amountCents }.thenBy { it.categoryId })
            .toList()
    }

    // ---------------------------------------------------------------------------------------
    // Channel breakdown
    // ---------------------------------------------------------------------------------------

    /** Expense-only split per [PaymentChannel], largest first. */
    private fun buildChannelStats(
        inRange: List<Transaction>,
        totalExpenseCents: Long
    ): List<ChannelStat> {
        if (inRange.isEmpty()) return emptyList()

        return inRange.asSequence()
            .filter { it.type == TransactionType.EXPENSE }
            .groupBy { it.channel }
            .map { (channel, rows) ->
                val amountCents = rows.sumOf { it.amountCents }
                ChannelStat(
                    channel = channel,
                    amountCents = amountCents,
                    percentage = shareOf(amountCents, totalExpenseCents),
                    count = rows.size
                )
            }
            .sortedWith(compareByDescending<ChannelStat> { it.amountCents }.thenBy { it.channel.name })
            .toList()
    }

    // ---------------------------------------------------------------------------------------
    // Trend buckets
    // ---------------------------------------------------------------------------------------

    /**
     * One [TrendPoint] per bucket, zero-filled so the bar chart keeps a stable shape:
     * 7 days for a week, one per calendar day for a month, 12 months for a year.
     */
    private fun buildTrendPoints(
        inRange: List<Transaction>,
        period: StatsPeriod,
        periodStart: Long
    ): List<TrendPoint> {
        val buckets = bucketCount(period, periodStart)
        val labels = labelsFor(period, buckets)
        val expenseBuckets = LongArray(buckets)
        val incomeBuckets = LongArray(buckets)

        inRange.forEach { transaction ->
            val index = bucketIndexOf(period, transaction.timestamp)
            if (index !in 0 until buckets) return@forEach
            when (transaction.type) {
                TransactionType.EXPENSE -> expenseBuckets[index] += transaction.amountCents
                TransactionType.INCOME -> incomeBuckets[index] += transaction.amountCents
                TransactionType.TRANSFER -> Unit
            }
        }

        return List(buckets) { index ->
            TrendPoint(
                label = labels[index],
                expenseCents = expenseBuckets[index],
                incomeCents = incomeBuckets[index]
            )
        }
    }

    /** Buckets per [period]: the week's days, the month's actual day count, or twelve months. */
    private fun bucketCount(period: StatsPeriod, periodStart: Long): Int = when (period) {
        StatsPeriod.WEEK -> DAYS_PER_WEEK
        StatsPeriod.MONTH -> newCalendar(periodStart).getActualMaximum(Calendar.DAY_OF_MONTH)
        StatsPeriod.YEAR -> MONTHS_PER_YEAR
    }

    /** Chart axis labels, aligned with [bucketIndexOf]. */
    private fun labelsFor(period: StatsPeriod, bucketCount: Int): List<String> = when (period) {
        // Bucket 0 is Monday: `bucketIndexOf` shifts Sunday (1) to the end of the list.
        StatsPeriod.WEEK -> WEEK_LABELS
        StatsPeriod.MONTH -> List(bucketCount) { index -> (index + 1).toString() }
        StatsPeriod.YEAR -> List(bucketCount) { index -> "${index + 1}月" }
    }

    /**
     * Bucket index of [timestamp] inside its period.
     *
     * Bucketing walks calendar fields rather than dividing by 86_400_000, so a DST day is still one
     * bucket.
     */
    private fun bucketIndexOf(period: StatsPeriod, timestamp: Long): Int {
        val calendar = Calendar.getInstance().apply { timeInMillis = timestamp }
        return when (period) {
            StatsPeriod.WEEK -> {
                val dayOfWeek = calendar.get(Calendar.DAY_OF_WEEK)
                (dayOfWeek - Calendar.MONDAY + DAYS_PER_WEEK) % DAYS_PER_WEEK
            }

            StatsPeriod.MONTH -> calendar.get(Calendar.DAY_OF_MONTH) - 1
            StatsPeriod.YEAR -> calendar.get(Calendar.MONTH)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------------------

    /**
     * Days of [period] that have already happened, at least 1.
     *
     * Stepping a calendar instead of subtracting millis keeps the count correct across DST changes; the
     * loop is bounded because a year is 366 days at most.
     */
    private fun elapsedDays(start: Long, end: Long, referenceTimeMillis: Long): Long {
        if (end <= start) return 1L
        val limit = referenceTimeMillis.coerceIn(start, end - 1L)
        val calendar = Calendar.getInstance().apply { timeInMillis = start }

        var days = 0L
        while (calendar.timeInMillis <= limit && days < MAX_TRACKED_DAYS) {
            days += 1L
            calendar.add(Calendar.DAY_OF_YEAR, 1)
        }
        return days.coerceAtLeast(1L)
    }

    /** Fraction of [totalCents] represented by [amountCents], clamped to `0f..1f`. */
    private fun shareOf(amountCents: Long, totalCents: Long): Float =
        if (totalCents <= 0L) 0f else (amountCents.toFloat() / totalCents.toFloat()).coerceIn(0f, 1f)

    private fun newCalendar(referenceTimeMillis: Long): Calendar =
        Calendar.getInstance().apply {
            timeInMillis = referenceTimeMillis
            // Pinned so week bucketing and week ranges never depend on the device locale.
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }

    private fun zeroTime(calendar: Calendar) {
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
    }

    private companion object {
        const val DAYS_PER_WEEK = 7
        const val MONTHS_PER_YEAR = 12

        /** Upper bound for the day-walking loop: a leap year plus slack. */
        const val MAX_TRACKED_DAYS = 400L

        const val UNCATEGORIZED_NAME = "未分类"
        const val DEFAULT_ICON = "category"

        val WEEK_LABELS: List<String> =
            listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    }
}
