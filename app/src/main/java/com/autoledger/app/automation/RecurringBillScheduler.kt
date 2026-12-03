package com.autoledger.app.automation

import com.autoledger.app.model.Account
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.LedgerRepositoryContract
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.Transaction
import java.time.LocalDate
import java.time.ZoneId

/**
 * 周期记账调度器：把「房租每月 1 号」「会员每周扣费」这类模板变成真实账单。
 *
 * 设计要点：
 *
 *  1. **以「天」为单位推进** —— [RecurringTemplate.nextRunEpochDay] 是 epoch day（`LocalDate`），
 *     不用毫秒，天然避开时区、夏令时和「23:00:00 到 01:00:00 只差 1 小时」这类坑。
 *  2. **补记断档** —— 用户可能两周没打开 App。这里不是「只补一条」，而是把 `nextRunEpochDay`
 *     起所有过期周期都补上，账单落在各自的到期日，统计曲线才不会失真。
 *  3. **必须有上限** —— 一条 2020 年的日租模板若无限补记，会瞬间插入上千行。
 *     因此单次每模板最多补 [MAX_CATCH_UP_PER_TEMPLATE] 条，剩下的靠「快进」到下一个未到期日，
 *     既不丢账也不炸库。
 *  4. **幂等** —— 生成的账单带确定性指纹 `RECURRING|模板id|到期日`。生成了但还没来得及
 *     写回 `nextRunEpochDay` 就崩溃，下次运行也不会重复插入。
 *
 * 无状态、可重复调用；时间来源只有一个（[todayEpochDay] 参数），方便测试。
 */
class RecurringBillScheduler(private val repository: LedgerRepositoryContract) {

    /**
     * 处理所有到期的启用模板。
     *
     * @param todayEpochDay 视为「今天」的 epoch day，默认取系统日期
     * @return 本次真正写入的账单条数（已存在同指纹的跳过，不计入）
     */
    suspend fun processDueTemplates(todayEpochDay: Long = LocalDate.now().toEpochDay()): Int {
        val templates = repository.getAllRecurringTemplates()
        if (templates.isEmpty()) return 0

        val dueTemplates = templates.filter { it.enabled && it.nextRunEpochDay <= todayEpochDay }
        if (dueTemplates.isEmpty()) return 0

        val categories = repository.getAllCategories().associateBy { it.id }
        val accounts = repository.getAllAccounts().associateBy { it.id }
        val generatedFingerprints = repository.getAllTransactions()
            .filter { it.source == CaptureSource.RECURRING && it.fingerprint.isNotBlank() }
            .mapTo(mutableSetOf()) { it.fingerprint }

        var generated = 0

        for (template in dueTemplates) {
            var dueDay = template.nextRunEpochDay
            var catchUp = 0

            while (dueDay <= todayEpochDay && catchUp < MAX_CATCH_UP_PER_TEMPLATE) {
                val transaction = buildTransaction(
                    template = template,
                    epochDay = dueDay,
                    category = categories[template.categoryId],
                    account = template.accountId?.let { accounts[it] }
                )
                if (generatedFingerprints.add(transaction.fingerprint)) {
                    repository.insertTransaction(transaction)
                    generated++
                }
                dueDay = advance(dueDay, template.frequency)
                catchUp++
            }

            // 补记额度用尽但还没追上今天：直接快进，避免下次再撞同一段历史
            val nextRun = if (dueDay <= todayEpochDay) {
                fastForward(dueDay, template.frequency, todayEpochDay)
            } else {
                dueDay
            }

            if (nextRun != template.nextRunEpochDay) {
                repository.updateRecurringTemplate(template.copy(nextRunEpochDay = nextRun))
            }
        }

        return generated
    }

    /**
     * 立刻为模板记一笔（「现在就来一次」按钮），并把计划推进到下一个周期。
     *
     * @return 新账单的 id
     */
    suspend fun runTemplateNow(template: RecurringTemplate): Long {
        val today = LocalDate.now().toEpochDay()
        val categories = repository.getAllCategories().associateBy { it.id }
        val accounts = repository.getAllAccounts().associateBy { it.id }

        val transaction = buildTransaction(
            template = template,
            epochDay = today,
            category = categories[template.categoryId],
            account = template.accountId?.let { accounts[it] }
        )
        val transactionId = repository.insertTransaction(transaction)

        // 从「计划日」和「今天」中较晚的那个继续推进，避免把已经错过的周期重复算一遍
        val base = maxOf(template.nextRunEpochDay, today)
        repository.updateRecurringTemplate(template.copy(nextRunEpochDay = advance(base, template.frequency)))

        return transactionId
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 一条模板 + 一个到期日 -> 一笔待落库账单。
     *
     * 商户名用模板名（「房租」「网易云音乐会员」），这样分类器的内置词典还能再兜一层；
     * 备注缺省写「周期自动记账」，让用户在账单列表里一眼看出它不是通知抓来的。
     */
    private fun buildTransaction(
        template: RecurringTemplate,
        epochDay: Long,
        category: Category?,
        account: Account?
    ): Transaction {
        val timestamp = LocalDate.ofEpochDay(epochDay)
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        return Transaction(
            amountCents = template.amountCents,
            type = template.type,
            categoryId = category?.id ?: template.categoryId,
            categoryName = category?.name ?: "",
            categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
            categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
            merchant = template.name,
            channel = template.channel,
            source = CaptureSource.RECURRING,
            accountName = account?.name ?: "",
            cardLast4 = account?.cardLast4,
            rawText = "周期记账：${template.name}（$epochDay）",
            note = template.note.ifBlank { DEFAULT_NOTE },
            timestamp = timestamp,
            isConfirmed = true,
            fingerprint = fingerprintOf(template, epochDay),
            ledgerId = template.ledgerId,
            accountId = template.accountId
        )
    }

    /** 确定性指纹：同模板同到期日永远同值，天然幂等。 */
    private fun fingerprintOf(template: RecurringTemplate, epochDay: Long): String =
        "RECURRING|${template.id}|$epochDay"

    /**
     * 下一个周期。
     *
     * [LocalDate.plusMonths] / [LocalDate.plusYears] 自带「月末收敛」：
     * 1 月 31 日 + 1 个月 = 2 月 28/29 日，2 月 29 日 + 1 年 = 2 月 28 日，正是财务口径想要的行为。
     */
    private fun advance(epochDay: Long, frequency: RecurrenceFrequency): Long {
        val date = LocalDate.ofEpochDay(epochDay)
        val next = when (frequency) {
            RecurrenceFrequency.DAILY -> date.plusDays(1)
            RecurrenceFrequency.WEEKLY -> date.plusWeeks(1)
            RecurrenceFrequency.MONTHLY -> date.plusMonths(1)
            RecurrenceFrequency.YEARLY -> date.plusYears(1)
        }
        return next.toEpochDay()
    }

    /**
     * 把「还停留在过去」的计划日推到今天之后。
     *
     * 正常情况下补记循环已经把 `nextRunEpochDay` 推到未来；只有撞上补记上限时才需要这里。
     * 兜底 `todayEpochDay + 1` 保证至少前进一天，绝不会无限循环。
     */
    private fun fastForward(epochDay: Long, frequency: RecurrenceFrequency, todayEpochDay: Long): Long {
        var cursor = epochDay
        var guard = 0
        while (cursor <= todayEpochDay && guard < MAX_FAST_FORWARD_STEPS) {
            cursor = advance(cursor, frequency)
            guard++
        }
        return maxOf(cursor, todayEpochDay + 1L)
    }

    companion object {

        /** 单次每个模板最多补记的条数。 */
        const val MAX_CATCH_UP_PER_TEMPLATE: Int = 12

        /** 快进循环的硬上限（日频约 27 年），纯粹防死循环。 */
        private const val MAX_FAST_FORWARD_STEPS = 10_000

        const val DEFAULT_NOTE: String = "周期自动记账"

        private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B

        private const val DEFAULT_CATEGORY_ICON = "repeat"
    }
}
