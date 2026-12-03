package com.autoledger.app.automation

import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.transfer.FakeLedgerRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * [RecurringBillScheduler] 的行为测试。
 *
 * 时间一律通过 `todayEpochDay` 参数注入，测试不依赖「今天是几号」：
 *  - MONTHLY 正常到期：记 1 笔，计划日 +1 个月
 *  - MONTHLY 断档补记：1 月 31 日起补到 3 月，月末收敛成 2 月 29 日（闰年）
 *  - WEEKLY 断档补记：每个错过的周都补一笔
 *  - 未到期 / 已停用：一笔都不记
 *  - 日租债主：补记条数被 [RecurringBillScheduler.MAX_CATCH_UP_PER_TEMPLATE] 卡住，但计划日必须快进到今天之后
 *  - 已生成过同指纹的账单：不重复插入（模拟「写了账单但没写回计划日就崩了」）
 */
class RecurringBillSchedulerTest {

    @Test
    fun `monthly template due yesterday creates one bill and advances one month`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            accounts = accounts(),
            templates = listOf(template(nextRun = date(2024, 3, 10)))
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        assertEquals(1, generated)
        assertEquals(1, repository.insertedTransactions.size)

        val bill = repository.insertedTransactions.single()
        assertEquals("房租", bill.merchant)
        assertEquals(180000L, bill.amountCents)
        assertEquals(TransactionType.EXPENSE, bill.type)
        assertEquals(CaptureSource.RECURRING, bill.source)
        assertEquals("周期自动记账", bill.note)
        assertEquals(1L, bill.ledgerId)
        assertEquals(1L, bill.accountId ?: -1L)
        assertEquals("储蓄卡", bill.accountName)
        assertEquals("6699", bill.cardLast4.orEmpty())
        assertEquals(startOfDay(date(2024, 3, 10)), bill.timestamp)
        assertEquals("RECURRING|1|${date(2024, 3, 10).toEpochDay()}", bill.fingerprint)

        // 计划日推进到 4 月 10 日，且已经写回仓库
        assertEquals(date(2024, 4, 10).toEpochDay(), repository.updatedTemplates.single().nextRunEpochDay)
    }

    @Test
    fun `monthly catch up clamps to the shorter month`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(template(nextRun = date(2024, 1, 31)))
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        // 1 月 31 日 + 2 月 29 日（2024 是闰年）两笔都补上，3 月 29 日还没到
        assertEquals(2, generated)
        val billDates = repository.insertedTransactions.map { epochDayOf(it.timestamp) }
        assertEquals(listOf(date(2024, 1, 31), date(2024, 2, 29)), billDates)
        assertEquals(date(2024, 3, 29).toEpochDay(), repository.updatedTemplates.single().nextRunEpochDay)
    }

    @Test
    fun `weekly template catches up every missed week`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(
                template(
                    name = "健身房会员",
                    amountCents = 5900L,
                    frequency = RecurrenceFrequency.WEEKLY,
                    nextRun = date(2024, 3, 5)
                )
            )
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        assertEquals(2, generated)
        assertEquals(
            listOf(date(2024, 3, 5), date(2024, 3, 12)),
            repository.insertedTransactions.map { epochDayOf(it.timestamp) }
        )
        assertEquals(date(2024, 3, 19).toEpochDay(), repository.updatedTemplates.single().nextRunEpochDay)
    }

    @Test
    fun `template that is not due yet is untouched`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(template(nextRun = date(2024, 3, 20)))
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        assertEquals(0, generated)
        assertTrue(repository.insertedTransactions.isEmpty())
        assertTrue(repository.updatedTemplates.isEmpty())
    }

    @Test
    fun `disabled template is skipped`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(template(nextRun = date(2024, 3, 1), enabled = false))
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        assertEquals(0, generated)
        assertTrue(repository.insertedTransactions.isEmpty())
        assertTrue(repository.updatedTemplates.isEmpty())
    }

    @Test
    fun `daily template cannot insert unbounded catch up bills`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(
                template(
                    name = "早餐订阅",
                    amountCents = 1500L,
                    frequency = RecurrenceFrequency.DAILY,
                    nextRun = today.minusDays(100)
                )
            )
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        assertEquals(RecurringBillScheduler.MAX_CATCH_UP_PER_TEMPLATE, generated)
        assertEquals(
            RecurringBillScheduler.MAX_CATCH_UP_PER_TEMPLATE,
            repository.insertedTransactions.size
        )

        // 补记额度用尽后不能再停在过去，否则下次继续补同一段历史
        val nextRun = repository.updatedTemplates.single().nextRunEpochDay
        assertTrue(nextRun > today.toEpochDay())
        assertEquals(today.toEpochDay() + 1L, nextRun)
    }

    @Test
    fun `already generated occurrence is not inserted twice`() = runBlocking {
        val today = date(2024, 3, 15)
        val dueDay = date(2024, 3, 10)
        val alreadyWritten = Transaction(
            amountCents = 180000L,
            type = TransactionType.EXPENSE,
            categoryId = 1L,
            merchant = "房租",
            channel = PaymentChannel.MANUAL,
            source = CaptureSource.RECURRING,
            accountName = "储蓄卡",
            timestamp = startOfDay(dueDay),
            fingerprint = "RECURRING|7|${dueDay.toEpochDay()}",
            ledgerId = 1L
        )
        val repository = FakeLedgerRepository(
            categories = categories(),
            transactions = listOf(alreadyWritten),
            templates = listOf(template(id = 7L, nextRun = dueDay))
        )
        val scheduler = RecurringBillScheduler(repository)

        val generated = scheduler.processDueTemplates(today.toEpochDay())

        // 账单已经有了，但计划日仍然必须推进，否则明天还会撞同一条
        assertEquals(0, generated)
        assertTrue(repository.insertedTransactions.isEmpty())
        assertEquals(date(2024, 4, 10).toEpochDay(), repository.updatedTemplates.single().nextRunEpochDay)
    }

    @Test
    fun `runTemplateNow writes immediately and advances the schedule`() = runBlocking {
        val today = LocalDate.now()
        val repository = FakeLedgerRepository(
            categories = categories(),
            accounts = accounts(),
            templates = listOf(template(nextRun = today))
        )
        val scheduler = RecurringBillScheduler(repository)
        val stored = repository.getAllRecurringTemplates().first()

        val transactionId = scheduler.runTemplateNow(stored)

        assertTrue(transactionId > 0L)
        assertEquals(1, repository.insertedTransactions.size)
        assertEquals(CaptureSource.RECURRING, repository.insertedTransactions.single().source)
        assertEquals(today.toEpochDay(), epochDayOf(repository.insertedTransactions.single().timestamp))

        assertEquals(
            today.plusMonths(1).toEpochDay(),
            repository.updatedTemplates.single().nextRunEpochDay
        )
    }

    @Test
    fun `missing account falls back to an empty account name`() = runBlocking {
        val today = date(2024, 3, 15)
        val repository = FakeLedgerRepository(
            categories = categories(),
            templates = listOf(template(nextRun = date(2024, 3, 10), accountId = null))
        )
        val scheduler = RecurringBillScheduler(repository)

        scheduler.processDueTemplates(today.toEpochDay())

        val bill = repository.insertedTransactions.single()
        assertEquals("", bill.accountName)
        assertNotNull(bill.categoryName)
        assertEquals("餐饮美食", bill.categoryName)
    }

    // ------------------------------------------------------------------ 夹具

    private fun template(
        id: Long = 1L,
        name: String = "房租",
        amountCents: Long = 180000L,
        frequency: RecurrenceFrequency = RecurrenceFrequency.MONTHLY,
        nextRun: LocalDate,
        enabled: Boolean = true,
        accountId: Long? = 1L,
        ledgerId: Long = 1L
    ): RecurringTemplate = RecurringTemplate(
        id = id,
        name = name,
        amountCents = amountCents,
        type = TransactionType.EXPENSE,
        categoryId = 1L,
        accountId = accountId,
        ledgerId = ledgerId,
        channel = PaymentChannel.MANUAL,
        frequency = frequency,
        dayOfPeriod = nextRun.dayOfMonth,
        nextRunEpochDay = nextRun.toEpochDay(),
        note = "",
        enabled = enabled
    )

    private fun categories(): List<Category> = listOf(
        Category(
            id = 1L,
            name = "餐饮美食",
            iconName = "restaurant",
            colorHex = 0xFFEF6C00,
            type = TransactionType.EXPENSE
        )
    )

    private fun accounts(): List<Account> = listOf(
        Account(
            id = 1L,
            name = "储蓄卡",
            type = AccountType.DEBIT_CARD,
            cardLast4 = "6699"
        )
    )

    private fun date(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

    private fun startOfDay(day: LocalDate): Long = day
        .atStartOfDay(ZoneId.systemDefault())
        .toInstant()
        .toEpochMilli()

    private fun epochDayOf(timestamp: Long): LocalDate = Instant
        .ofEpochMilli(timestamp)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
}
