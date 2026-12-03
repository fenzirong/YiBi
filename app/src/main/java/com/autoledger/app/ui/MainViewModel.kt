package com.autoledger.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.autoledger.app.di.AppContainer
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.DaySummary
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.ParseSimulationResult
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.StatsPeriod
import com.autoledger.app.model.StatsSummary
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionFilter
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.util.Calendar

/**
 * Single immutable snapshot the whole UI renders from.
 *
 * All money figures are `Long` cents; the UI formats them with
 * [com.autoledger.app.ui.components.formatCents].
 *
 * Money semantics (see [com.autoledger.app.data.LedgerRepository]):
 *  - asset accounts store the money you **hold** (`balanceCents` positive = yours);
 *  - liability accounts store the money you **owe** (`balanceCents` positive = debt);
 *  - therefore `净资产 = 总资产 - 总负债`.
 */
data class MainUiState(
    val isLoading: Boolean = true,
    /** Ledger rows after the active book, search text and filter chips were applied (newest first). */
    val transactions: List<Transaction> = emptyList(),
    /** Unfiltered ledger rows — used by the editor, statistics and the export button. */
    val allTransactions: List<Transaction> = emptyList(),
    val categories: List<Category> = emptyList(),
    val rules: List<ClassificationRule> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val channelFilter: PaymentChannel? = null,
    val statsPeriod: StatsPeriod = StatsPeriod.MONTH,
    val statsType: TransactionType = TransactionType.EXPENSE,
    val stats: StatsSummary? = null,
    val simulation: ParseSimulationResult? = null,
    val isSimulating: Boolean = false,
    val snackbarMessage: String? = null,
    val monthExpenseCents: Long = 0L,
    val monthIncomeCents: Long = 0L,
    val monthTransactionCount: Int = 0,
    // ---- assets / multi-ledger / budgeting --------------------------------
    val accounts: List<Account> = emptyList(),
    val ledgers: List<LedgerBook> = emptyList(),
    val activeLedgerId: Long = 1L,
    val recurringTemplates: List<RecurringTemplate> = emptyList(),
    val categoryBudgets: List<CategoryBudget> = emptyList(),
    val filter: TransactionFilter = TransactionFilter(),
    // ---- calendar heatmap --------------------------------------------------
    val calendarYear: Int = LocalDate.now().year,
    val calendarMonth: Int = LocalDate.now().monthValue,
    /** Day-of-month -> totals for the visible calendar month. */
    val calendarDaySummaries: Map<Int, DaySummary> = emptyMap(),
    val selectedCalendarDay: Int? = null
) {
    val monthBalanceCents: Long get() = monthIncomeCents - monthExpenseCents

    val expenseCategories: List<Category>
        get() = categories.filter { it.type == TransactionType.EXPENSE }

    val incomeCategories: List<Category>
        get() = categories.filter { it.type == TransactionType.INCOME }

    /** Accounts that count towards net worth and represent money held. */
    val assetAccounts: List<Account>
        get() = accounts
            .filter { it.includeInNetWorth && !it.type.isLiability }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))

    /** Accounts that count towards net worth and represent money owed. */
    val liabilityAccounts: List<Account>
        get() = accounts
            .filter { it.includeInNetWorth && it.type.isLiability }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))

    /** Sum of every asset account's balance. */
    val totalAssetsCents: Long
        get() = accounts
            .filter { it.includeInNetWorth && !it.type.isLiability }
            .sumOf { it.balanceCents }

    /** Sum of every liability account's outstanding balance. */
    val totalLiabilitiesCents: Long
        get() = accounts
            .filter { it.includeInNetWorth && it.type.isLiability }
            .sumOf { it.balanceCents }

    val netWorthCents: Long get() = totalAssetsCents - totalLiabilitiesCents

    /** Rows waiting for the finance department to pay the user back. */
    val pendingReimbursementTransactions: List<Transaction>
        get() = allTransactions.filter { it.reimbursementStatus == ReimbursementStatus.PENDING }

    val pendingReimbursementCents: Long
        get() = pendingReimbursementTransactions.sumOf { it.amountCents }

    val activeLedgerName: String
        get() = ledgers.firstOrNull { it.id == activeLedgerId }?.name ?: "日常账本"

    /** Budget progress in `0f..1f` (1f == budget fully spent). */
    val budgetProgress: Float
        get() {
            val budget = settings.monthlyBudgetCents
            if (budget <= 0L) return 0f
            return (monthExpenseCents.toFloat() / budget.toFloat()).coerceIn(0f, 1f)
        }

    /** Budget usage in percent; may exceed 100 when the budget is blown. */
    val budgetPercent: Int
        get() {
            val budget = settings.monthlyBudgetCents
            if (budget <= 0L) return 0
            return ((monthExpenseCents.toDouble() / budget.toDouble()) * 100.0).toInt()
        }

    fun categoriesFor(type: TransactionType): List<Category> =
        categories.filter { it.type == type }

    fun categoryById(id: Long): Category? = categories.firstOrNull { it.id == id }

    fun categoryName(id: Long): String = categoryById(id)?.name ?: "未分类"

    fun ruleCategoryName(rule: ClassificationRule): String = categoryName(rule.categoryId)

    fun transactionById(id: Long): Transaction? = allTransactions.firstOrNull { it.id == id }

    fun accountById(id: Long?): Account? =
        if (id == null) null else accounts.firstOrNull { it.id == id }

    /** Month limit for a category in the active book, or `null` when none was set. */
    fun budgetFor(categoryId: Long): CategoryBudget? =
        categoryBudgets.firstOrNull { it.categoryId == categoryId && it.ledgerId == activeLedgerId }
}

/**
 * UI state owner for YiBi (一笔).
 *
 * Every repository / engine stream is collapsed into a single [uiState] flow so screens never
 * observe a partially-updated combination. The user's own UI selection (search text, chips,
 * calendar month, day) lives in small `MutableStateFlow`s and is merged in the same `combine`,
 * which is what makes the calendar grid and the list always agree with each other.
 */
class MainViewModel(private val container: AppContainer) : ViewModel() {

    private val repository = container.repository
    private val autoRecordHandler = container.autoRecordHandler
    private val statisticsCalculator = container.statisticsCalculator
    private val csvExporter = container.csvExporter
    private val csvImporter = container.csvImporter
    private val backupManager = container.jsonBackupManager
    private val recurringScheduler = container.recurringScheduler
    private val floatingOverlay = container.floatingConfirmOverlay

    /** Search text / book / channel / type / account / reimbursement / tag, in one object. */
    private val transactionFilter = MutableStateFlow(TransactionFilter())
    private val statsPeriod = MutableStateFlow(StatsPeriod.MONTH)
    private val statsType = MutableStateFlow(TransactionType.EXPENSE)
    private val simulation = MutableStateFlow<ParseSimulationResult?>(null)
    private val simulating = MutableStateFlow(false)
    private val snackbar = MutableStateFlow<String?>(null)
    private val calendarYear = MutableStateFlow(LocalDate.now().year)
    private val calendarMonth = MutableStateFlow(LocalDate.now().monthValue)
    private val selectedCalendarDay = MutableStateFlow<Int?>(null)

    // ---- raw repository snapshots ------------------------------------------

    private data class LedgerSnapshot(
        val transactions: List<Transaction>,
        val categories: List<Category>,
        val rules: List<ClassificationRule>,
        val settings: AppSettings
    )

    private data class AssetSnapshot(
        val accounts: List<Account>,
        val ledgers: List<LedgerBook>,
        val templates: List<RecurringTemplate>,
        val budgets: List<CategoryBudget>
    )

    private data class CoreSnapshot(val ledger: LedgerSnapshot, val assets: AssetSnapshot)

    private data class FilterSnapshot(
        val statsPeriod: StatsPeriod,
        val statsType: TransactionType,
        val filter: TransactionFilter
    )

    private data class CalendarUi(val year: Int, val month: Int, val selectedDay: Int?)

    private data class TransientUi(
        val simulation: ParseSimulationResult?,
        val simulating: Boolean,
        val snackbar: String?
    )

    private val ledgerFlow = combine(
        repository.observeTransactions(),
        repository.observeCategories(),
        repository.observeRules(),
        repository.observeSettings()
    ) { transactions, categories, rules, settings ->
        LedgerSnapshot(transactions, categories, rules, settings)
    }

    private val assetFlow = combine(
        repository.observeAccounts(),
        repository.observeLedgers(),
        repository.observeRecurringTemplates(),
        repository.observeCategoryBudgets()
    ) { accounts, ledgers, templates, budgets ->
        AssetSnapshot(accounts, ledgers, templates, budgets)
    }

    private val coreFlow = combine(ledgerFlow, assetFlow) { ledger, assets ->
        CoreSnapshot(ledger, assets)
    }

    private val filterFlow = combine(statsPeriod, statsType, transactionFilter) { period, type, filter ->
        FilterSnapshot(period, type, filter)
    }

    private val calendarFlow = combine(calendarYear, calendarMonth, selectedCalendarDay) { year, month, day ->
        CalendarUi(year, month, day)
    }

    private val transientFlow = combine(simulation, simulating, snackbar) { sim, busy, message ->
        TransientUi(sim, busy, message)
    }

    val uiState: StateFlow<MainUiState> = combine(
        coreFlow,
        filterFlow,
        calendarFlow,
        transientFlow
    ) { core, filters, calendar, transient ->
        val settings = core.ledger.settings
        val configuredLedgerId = filters.filter.ledgerId ?: settings.activeLedgerId
        val resolvedLedgerId = if (configuredLedgerId > 0L) configuredLedgerId else DEFAULT_LEDGER_ID

        // Everything the numbers are computed from: one book, no text search.
        val bookTransactions = core.ledger.transactions.filter { it.ledgerId == resolvedLedgerId }
        // Everything the list shows: one book + the user's chips / search text.
        val scoped = bookTransactions.filter { matchesFilter(it, filters.filter) }
        val visible = if (calendar.selectedDay == null) {
            scoped
        } else {
            scoped.filter { transaction ->
                val stamp = calendarOf(transaction.timestamp)
                stamp.get(Calendar.YEAR) == calendar.year &&
                    stamp.get(Calendar.MONTH) + 1 == calendar.month &&
                    stamp.get(Calendar.DAY_OF_MONTH) == calendar.selectedDay
            }
        }

        val totals = monthTotals(bookTransactions, calendar.year, calendar.month)
        val daySummaries = daySummaries(scoped, calendar.year, calendar.month)

        MainUiState(
            isLoading = false,
            transactions = visible,
            allTransactions = core.ledger.transactions,
            categories = core.ledger.categories,
            rules = core.ledger.rules,
            settings = settings,
            channelFilter = filters.filter.channel,
            statsPeriod = filters.statsPeriod,
            statsType = filters.statsType,
            stats = statisticsCalculator.calculate(bookTransactions, filters.statsPeriod),
            simulation = transient.simulation,
            isSimulating = transient.simulating,
            snackbarMessage = transient.snackbar,
            monthExpenseCents = totals.expenseCents,
            monthIncomeCents = totals.incomeCents,
            monthTransactionCount = totals.count,
            accounts = core.assets.accounts,
            ledgers = core.assets.ledgers,
            activeLedgerId = resolvedLedgerId,
            recurringTemplates = core.assets.templates,
            categoryBudgets = core.assets.budgets,
            filter = filters.filter,
            calendarYear = calendar.year,
            calendarMonth = calendar.month,
            calendarDaySummaries = daySummaries,
            selectedCalendarDay = calendar.selectedDay
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = MainUiState()
    )

    // ---- selectors ---------------------------------------------------------

    /** Legacy channel chip entry point; writes through to [TransactionFilter.channel]. */
    fun setChannelFilter(channel: PaymentChannel?) {
        transactionFilter.value = transactionFilter.value.copy(channel = channel)
    }

    fun setStatsPeriod(period: StatsPeriod) {
        statsPeriod.value = period
    }

    fun setStatsType(type: TransactionType) {
        statsType.value = type
    }

    /** Applies a caller-supplied transformation to the whole filter object. */
    fun updateFilter(transform: (TransactionFilter) -> TransactionFilter) {
        transactionFilter.value = transform(transactionFilter.value)
    }

    // ---- ledger books ------------------------------------------------------

    fun setActiveLedger(ledgerId: Long) {
        if (ledgerId <= 0L) return
        val name = uiState.value.ledgers.firstOrNull { it.id == ledgerId }?.name
        viewModelScope.launch {
            repository.updateSettings { it.copy(activeLedgerId = ledgerId) }
            // The book pill is now the selector; a stale explicit filter would hide its rows.
            transactionFilter.value = transactionFilter.value.copy(ledgerId = null)
            selectedCalendarDay.value = null
            snackbar.value = if (name != null) "已切换到「$name」" else "已切换账本"
        }
    }

    fun addLedger(name: String, description: String = "") {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入账本名称"
            return
        }
        viewModelScope.launch {
            val ledgers = uiState.value.ledgers
            val color = LEDGER_COLORS[ledgers.size % LEDGER_COLORS.size]
            val newId = repository.insertLedger(
                LedgerBook(
                    name = cleanName,
                    description = description.trim(),
                    iconName = "menu_book",
                    colorHex = color,
                    isDefault = ledgers.isEmpty()
                )
            )
            if (newId > 0L) {
                repository.updateSettings { it.copy(activeLedgerId = newId) }
                transactionFilter.value = transactionFilter.value.copy(ledgerId = null)
                snackbar.value = "已创建账本「$cleanName」"
            } else {
                snackbar.value = "创建账本失败"
            }
        }
    }

    // ---- calendar ----------------------------------------------------------

    fun setCalendarMonth(year: Int, month: Int) {
        val safeYear = year.coerceIn(MIN_CALENDAR_YEAR, MAX_CALENDAR_YEAR)
        val safeMonth = month.coerceIn(1, 12)
        if (calendarYear.value == safeYear && calendarMonth.value == safeMonth) return
        calendarYear.value = safeYear
        calendarMonth.value = safeMonth
        selectedCalendarDay.value = null
    }

    fun selectCalendarDay(day: Int?) {
        val yearMonth = YearMonth.of(calendarYear.value, calendarMonth.value.coerceIn(1, 12))
        selectedCalendarDay.value = day?.takeIf { it in 1..yearMonth.lengthOfMonth() }
    }

    // ---- transactions ------------------------------------------------------

    /**
     * Insert or update a manually recorded transaction. [existingId] is `null` when adding.
     *
     * Denormalised category fields are filled here so list rendering never needs a join, and the
     * account linkage is resolved to a human name for the same reason. Balance movement is the
     * repository's job (see `LedgerRepository.applyBalanceEffects`).
     */
    fun saveManualTransaction(
        existingId: Long?,
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        merchant: String,
        channel: PaymentChannel,
        note: String,
        ledgerId: Long = uiState.value.activeLedgerId,
        accountId: Long? = null,
        toAccountId: Long? = null,
        tags: List<String> = emptyList(),
        reimbursementStatus: ReimbursementStatus = ReimbursementStatus.NONE
    ) {
        viewModelScope.launch {
            val snapshot = uiState.value
            val category = snapshot.categoryById(categoryId)
            val existing = existingId?.let { id -> snapshot.allTransactions.firstOrNull { it.id == id } }
            val cleanMerchant = merchant.trim().ifBlank {
                when (type) {
                    TransactionType.INCOME -> "收入"
                    TransactionType.TRANSFER -> "账户转账"
                    TransactionType.EXPENSE -> "支出"
                }
            }
            val cleanTags = tags
                .map { it.trim().removePrefix("#") }
                .filter { it.isNotEmpty() }
                .distinct()
            val fromAccount = snapshot.accountById(accountId)
            val transaction = Transaction(
                id = existing?.id ?: 0L,
                amountCents = amountCents.coerceAtLeast(0L),
                type = type,
                categoryId = categoryId,
                categoryName = category?.name ?: "未分类",
                categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
                categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
                merchant = cleanMerchant,
                channel = channel,
                source = existing?.source ?: CaptureSource.MANUAL,
                accountName = fromAccount?.name?.takeIf { it.isNotBlank() }
                    ?: existing?.accountName?.takeIf { it.isNotBlank() }
                    ?: channel.displayName,
                cardLast4 = fromAccount?.cardLast4 ?: existing?.cardLast4,
                rawText = existing?.rawText ?: "",
                note = note.trim(),
                timestamp = existing?.timestamp ?: System.currentTimeMillis(),
                isConfirmed = true,
                fingerprint = existing?.fingerprint ?: "",
                ledgerId = if (ledgerId > 0L) ledgerId else snapshot.activeLedgerId,
                accountId = accountId,
                toAccountId = if (type == TransactionType.TRANSFER) toAccountId else null,
                tags = cleanTags,
                reimbursementStatus = reimbursementStatus
            )
            if (existing != null) {
                repository.updateTransaction(transaction)
                snackbar.value = "已更新账单"
            } else {
                repository.insertTransaction(transaction)
                snackbar.value = "已记一笔：$cleanMerchant ¥${formatCents(transaction.amountCents)}"
            }
        }
    }

    fun deleteTransaction(id: Long) {
        viewModelScope.launch {
            repository.deleteTransaction(id)
            snackbar.value = "已删除账单"
        }
    }

    /** Marks one row as reimbursed; the list badge and the pending total update in one pass. */
    fun markReimbursed(txId: Long) {
        viewModelScope.launch {
            repository.markReimbursed(txId)
            snackbar.value = "已标记为已报销"
        }
    }

    // ---- accounts / net worth ----------------------------------------------

    fun addAccount(
        name: String,
        type: AccountType,
        balanceCents: Long,
        creditLimitCents: Long = 0L,
        cardLast4: String? = null
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入账户名称"
            return
        }
        viewModelScope.launch {
            val accounts = uiState.value.accounts
            val cleanLast4 = cardLast4?.trim()?.takeIf { it.isNotEmpty() }
            repository.insertAccount(
                Account(
                    name = cleanName,
                    type = type,
                    balanceCents = balanceCents,
                    creditLimitCents = if (type.isLiability) creditLimitCents.coerceAtLeast(0L) else 0L,
                    cardLast4 = cleanLast4,
                    colorHex = accountColorHex(type),
                    includeInNetWorth = true,
                    sortOrder = accounts.size
                )
            )
            snackbar.value = "已新增账户「$cleanName」"
        }
    }

    fun updateAccountBalance(account: Account, newBalanceCents: Long) {
        viewModelScope.launch {
            repository.updateAccount(account.copy(balanceCents = newBalanceCents))
            snackbar.value = "已更新「${account.name}」余额"
        }
    }

    fun deleteAccount(id: Long) {
        viewModelScope.launch {
            val name = uiState.value.accounts.firstOrNull { it.id == id }?.name
            repository.deleteAccount(id)
            snackbar.value = if (name != null) "已删除账户「$name」" else "已删除账户"
        }
    }

    /**
     * Moves money between two of the user's own accounts.
     *
     * A transfer is one ledger row with both legs, so the repository moves `-amount` out of
     * [fromAccountId] and `+amount` into [toAccountId] in the same write.
     */
    fun recordTransfer(
        fromAccountId: Long,
        toAccountId: Long,
        amountCents: Long,
        note: String = ""
    ) {
        if (fromAccountId == toAccountId) {
            snackbar.value = "转出与转入不能是同一个账户"
            return
        }
        if (amountCents <= 0L) {
            snackbar.value = "转账金额需大于 0"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val from = snapshot.accountById(fromAccountId)
            val to = snapshot.accountById(toAccountId)
            if (from == null || to == null) {
                snackbar.value = "账户不存在，无法转账"
                return@launch
            }
            val category = snapshot.categories.firstOrNull { it.type == TransactionType.TRANSFER }
            repository.insertTransaction(
                Transaction(
                    amountCents = amountCents,
                    type = TransactionType.TRANSFER,
                    categoryId = category?.id ?: 0L,
                    categoryName = category?.name ?: "账户转账",
                    categoryColorHex = category?.colorHex ?: DEFAULT_TRANSFER_COLOR,
                    categoryIcon = category?.iconName ?: "swap_horiz",
                    merchant = "${from.name} → ${to.name}",
                    channel = PaymentChannel.MANUAL,
                    source = CaptureSource.MANUAL,
                    accountName = from.name,
                    cardLast4 = from.cardLast4,
                    rawText = "",
                    note = note.trim(),
                    timestamp = System.currentTimeMillis(),
                    isConfirmed = true,
                    fingerprint = "",
                    ledgerId = snapshot.activeLedgerId,
                    accountId = from.id,
                    toAccountId = to.id
                )
            )
            snackbar.value = "已转账 ¥${formatCents(amountCents)}：${from.name} → ${to.name}"
        }
    }

    // ---- recurring templates -----------------------------------------------

    fun addRecurringTemplate(
        name: String,
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        accountId: Long?,
        frequency: RecurrenceFrequency,
        dayOfPeriod: Int,
        note: String = ""
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入模板名称"
            return
        }
        if (amountCents <= 0L) {
            snackbar.value = "模板金额需大于 0"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val day = dayOfPeriod.coerceIn(1, 31)
            repository.insertRecurringTemplate(
                RecurringTemplate(
                    name = cleanName,
                    amountCents = amountCents,
                    type = type,
                    categoryId = categoryId,
                    accountId = accountId,
                    ledgerId = snapshot.activeLedgerId,
                    channel = PaymentChannel.MANUAL,
                    frequency = frequency,
                    dayOfPeriod = day,
                    nextRunEpochDay = firstRunEpochDay(frequency, day),
                    note = note.trim(),
                    enabled = true
                )
            )
            snackbar.value = "已新增周期模板「$cleanName」"
        }
    }

    fun toggleRecurringTemplate(template: RecurringTemplate) {
        viewModelScope.launch {
            repository.updateRecurringTemplate(template.copy(enabled = !template.enabled))
            snackbar.value = if (template.enabled) {
                "已停用「${template.name}」"
            } else {
                "已启用「${template.name}」"
            }
        }
    }

    fun runRecurringTemplateNow(template: RecurringTemplate) {
        viewModelScope.launch {
            val newId = runCatching { recurringScheduler.runTemplateNow(template) }.getOrNull()
            snackbar.value = if (newId != null) {
                "已按「${template.name}」记一笔 ¥${formatCentsGrouped(template.amountCents)}"
            } else {
                "周期记账失败，请稍后重试"
            }
        }
    }

    fun deleteRecurringTemplate(id: Long) {
        viewModelScope.launch {
            repository.deleteRecurringTemplate(id)
            snackbar.value = "已删除周期模板"
        }
    }

    // ---- category budgets --------------------------------------------------

    fun setCategoryBudget(categoryId: Long, monthlyLimitCents: Long) {
        if (monthlyLimitCents <= 0L) {
            snackbar.value = "预算金额需大于 0"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val ledgerId = snapshot.activeLedgerId
            val existing = snapshot.categoryBudgets.firstOrNull {
                it.categoryId == categoryId && it.ledgerId == ledgerId
            }
            repository.upsertCategoryBudget(
                CategoryBudget(
                    id = existing?.id ?: 0L,
                    categoryId = categoryId,
                    ledgerId = ledgerId,
                    monthlyLimitCents = monthlyLimitCents
                )
            )
            snackbar.value = "已设置「${snapshot.categoryName(categoryId)}」月度预算"
        }
    }

    fun deleteCategoryBudget(id: Long) {
        viewModelScope.launch {
            repository.deleteCategoryBudget(id)
            snackbar.value = "已删除分类预算"
        }
    }

    // ---- classification rules ---------------------------------------------

    fun addRule(
        keyword: String,
        matchType: RuleMatchType,
        categoryId: Long,
        channelFilter: PaymentChannel?
    ) {
        val cleanKeyword = keyword.trim()
        if (cleanKeyword.isEmpty()) {
            snackbar.value = "请输入关键字"
            return
        }
        viewModelScope.launch {
            repository.insertRule(
                ClassificationRule(
                    keyword = cleanKeyword,
                    matchType = matchType,
                    categoryId = categoryId,
                    channelFilter = channelFilter,
                    priority = 100,
                    enabled = true
                )
            )
            snackbar.value = "已新增规则：$cleanKeyword"
        }
    }

    fun toggleRule(rule: ClassificationRule) {
        viewModelScope.launch {
            repository.updateRule(rule.copy(enabled = !rule.enabled))
            val state = if (rule.enabled) "已停用规则" else "已启用规则"
            snackbar.value = "$state「${rule.keyword}」"
        }
    }

    fun deleteRule(id: Long) {
        viewModelScope.launch {
            repository.deleteRule(id)
            snackbar.value = "已删除规则"
        }
    }

    // ---- categories --------------------------------------------------------

    fun addCustomCategory(name: String, type: TransactionType, colorHex: Long) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入分类名称"
            return
        }
        viewModelScope.launch {
            repository.insertCategory(
                Category(
                    name = cleanName,
                    iconName = "category",
                    colorHex = colorHex,
                    type = type,
                    sortOrder = 500,
                    isBuiltIn = false
                )
            )
            snackbar.value = "已新增分类：$cleanName"
        }
    }

    // ---- settings ----------------------------------------------------------

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            repository.updateSettings(transform)
        }
    }

    // ---- simulator ---------------------------------------------------------

    /** Dry run: shows how the pipeline would treat [event], persisting nothing. */
    fun simulateParse(event: RawPaymentEvent) {
        viewModelScope.launch {
            simulating.value = true
            simulation.value = runCatching { autoRecordHandler.simulateEvent(event) }
                .getOrElse {
                    ParseSimulationResult(
                        matched = false,
                        filteredReason = "解析失败：${it.message ?: "未知错误"}"
                    )
                }
            simulating.value = false
        }
    }

    /** Full pipeline for real: filter -> parse -> classify -> dedup -> persist, in one tap. */
    fun commitSimulatedEvent(event: RawPaymentEvent) {
        viewModelScope.launch {
            simulating.value = true
            val stored = runCatching { autoRecordHandler.handleRawEvent(event) }.getOrNull()
            simulating.value = false
            snackbar.value = if (stored != null) {
                "已自动入账：${stored.merchant} ¥${formatCents(stored.amountCents)}"
            } else {
                "未入账：事件被过滤、无法解析或判定为重复"
            }
        }
    }

    fun clearSimulation() {
        simulation.value = null
    }

    /** Shows the floating confirm banner once, so the user can see what auto-recording looks like. */
    fun previewFloatingOverlay() {
        val snapshot = uiState.value
        val sample = snapshot.allTransactions.firstOrNull() ?: Transaction(
            id = 0L,
            amountCents = 2880L,
            type = TransactionType.EXPENSE,
            categoryId = snapshot.expenseCategories.firstOrNull()?.id ?: 0L,
            categoryName = "餐饮美食",
            categoryColorHex = 0xFFF57C00,
            categoryIcon = "restaurant",
            merchant = "瑞幸咖啡（预览）",
            channel = PaymentChannel.WECHAT,
            source = CaptureSource.MANUAL,
            accountName = "微信零钱",
            timestamp = System.currentTimeMillis(),
            ledgerId = snapshot.activeLedgerId,
            note = "悬浮确认条预览"
        )
        floatingOverlay.show(
            tx = sample,
            onMarkReimbursed = { id -> markReimbursed(id) },
            onDelete = { id -> deleteTransaction(id) }
        )
        snackbar.value = "已尝试弹出悬浮确认条：需授予「显示在其他应用上层」权限"
    }

    // ---- import / export ---------------------------------------------------

    /** Imports a WeChat / Alipay / 一笔 CSV into the active book. */
    fun importOfficialCsv(csvContent: String) {
        viewModelScope.launch {
            if (csvContent.isBlank()) {
                snackbar.value = "CSV 内容为空"
                return@launch
            }
            val ledgerId = uiState.value.activeLedgerId
            val result = runCatching { csvImporter.importCsvText(csvContent, ledgerId) }.getOrNull()
            snackbar.value = if (result == null) {
                "导入失败：文件无法解析"
            } else {
                "${result.sourceFormat}：导入 ${result.importedCount} 笔，" +
                    "重复跳过 ${result.skippedDuplicates} 笔，失败 ${result.failedRows} 行"
            }
        }
    }

    /** Calls [onReady] on the main dispatcher with the full backup document. */
    fun exportBackupJson(onReady: (String) -> Unit) {
        viewModelScope.launch {
            val json = runCatching { backupManager.exportBackupJson() }.getOrNull()
            if (json == null) {
                snackbar.value = "导出备份失败"
            } else {
                onReady(json)
            }
        }
    }

    /** Idempotent merge of a backup document; reports a human summary through the snackbar. */
    fun restoreBackupJson(jsonText: String) {
        viewModelScope.launch {
            if (jsonText.isBlank()) {
                snackbar.value = "备份内容为空"
                return@launch
            }
            snackbar.value = runCatching { backupManager.restoreBackupJson(jsonText) }
                .getOrElse { "恢复失败：${it.message ?: "未知错误"}" }
        }
    }

    // ---- export / snackbar -------------------------------------------------

    /** Full CSV of every stored transaction; `csvExporter` owns the formatting rules. */
    fun buildCsvExport(): String = csvExporter.exportToCsv(uiState.value.allTransactions)

    fun clearSnackbar() {
        snackbar.value = null
    }

    // ---- helpers -----------------------------------------------------------

    private data class MonthTotals(val expenseCents: Long, val incomeCents: Long, val count: Int)

    private fun calendarOf(timestamp: Long): Calendar =
        Calendar.getInstance().apply { timeInMillis = timestamp }

    /** Matches one row against the user's search text and chips (book scope is applied outside). */
    private fun matchesFilter(transaction: Transaction, filter: TransactionFilter): Boolean {
        val query = filter.query.trim()
        if (query.isNotEmpty()) {
            val needle = query.lowercase()
            val haystacks = listOf(
                transaction.merchant,
                transaction.note,
                transaction.categoryName,
                transaction.accountName
            ) + transaction.tags
            if (haystacks.none { it.lowercase().contains(needle) }) return false
        }
        if (filter.channel != null && transaction.channel != filter.channel) return false
        if (filter.type != null && transaction.type != filter.type) return false
        if (filter.accountId != null && transaction.accountId != filter.accountId) return false
        if (filter.reimbursement != null && transaction.reimbursementStatus != filter.reimbursement) {
            return false
        }
        val tag = filter.tag?.trim()?.removePrefix("#").orEmpty()
        if (tag.isNotEmpty() && transaction.tags.none { it.equals(tag, ignoreCase = true) }) {
            return false
        }
        return true
    }

    /** Totals for one calendar month (transfers move no money, so they are only counted). */
    private fun monthTotals(
        transactions: List<Transaction>,
        year: Int,
        month: Int
    ): MonthTotals {
        var expense = 0L
        var income = 0L
        var count = 0
        transactions.forEach { transaction ->
            val stamp = calendarOf(transaction.timestamp)
            if (stamp.get(Calendar.YEAR) != year || stamp.get(Calendar.MONTH) + 1 != month) {
                return@forEach
            }
            count += 1
            when (transaction.type) {
                TransactionType.EXPENSE -> expense += transaction.amountCents
                TransactionType.INCOME -> income += transaction.amountCents
                TransactionType.TRANSFER -> Unit
            }
        }
        return MonthTotals(expense, income, count)
    }

    /** Day-of-month -> [DaySummary] for the calendar heatmap. */
    private fun daySummaries(
        transactions: List<Transaction>,
        year: Int,
        month: Int
    ): Map<Int, DaySummary> {
        val byDay = LinkedHashMap<Int, DaySummary>()
        transactions.forEach { transaction ->
            val stamp = calendarOf(transaction.timestamp)
            if (stamp.get(Calendar.YEAR) != year || stamp.get(Calendar.MONTH) + 1 != month) {
                return@forEach
            }
            val day = stamp.get(Calendar.DAY_OF_MONTH)
            val previous = byDay[day]
            val expense = (previous?.expenseCents ?: 0L) +
                if (transaction.type == TransactionType.EXPENSE) transaction.amountCents else 0L
            val income = (previous?.incomeCents ?: 0L) +
                if (transaction.type == TransactionType.INCOME) transaction.amountCents else 0L
            byDay[day] = DaySummary(
                year = year,
                month = month,
                day = day,
                expenseCents = expense,
                incomeCents = income,
                count = (previous?.count ?: 0) + 1
            )
        }
        return byDay
    }

    /**
     * First due day for a new recurring template.
     *
     * Daily / weekly templates start today; monthly (and yearly) templates start on the next
     * occurrence of [dayOfPeriod], clamped to the length of the month so "31 号" never overflows.
     */
    private fun firstRunEpochDay(frequency: RecurrenceFrequency, dayOfPeriod: Int): Long {
        val today = LocalDate.now()
        return when (frequency) {
            RecurrenceFrequency.DAILY, RecurrenceFrequency.WEEKLY -> today.toEpochDay()
            RecurrenceFrequency.MONTHLY, RecurrenceFrequency.YEARLY -> {
                val thisMonth = today.withDayOfMonth(dayOfPeriod.coerceIn(1, today.lengthOfMonth()))
                if (!thisMonth.isBefore(today)) {
                    thisMonth.toEpochDay()
                } else {
                    val nextMonth = today.plusMonths(1)
                    nextMonth
                        .withDayOfMonth(dayOfPeriod.coerceIn(1, nextMonth.lengthOfMonth()))
                        .toEpochDay()
                }
            }
        }
    }

    private fun accountColorHex(type: AccountType): Long = when (type) {
        AccountType.WECHAT -> 0xFF07C160
        AccountType.ALIPAY -> 0xFF1677FF
        AccountType.DEBIT_CARD -> 0xFFD97706
        AccountType.CASH -> 0xFF43A047
        AccountType.CREDIT_CARD -> 0xFFE53935
        AccountType.HUABEI -> 0xFF0288D1
        AccountType.INVESTMENT -> 0xFF7E57C2
        AccountType.OTHER -> 0xFF607D8B
    }

    companion object {

        /** Mirrors `DefaultAccountsAndLedgers.DEFAULT_LEDGER_ID`. */
        private const val DEFAULT_LEDGER_ID: Long = 1L

        private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B

        private const val DEFAULT_TRANSFER_COLOR: Long = 0xFF546E7A

        private const val DEFAULT_CATEGORY_ICON = "category"

        private const val MIN_CALENDAR_YEAR = 1970

        private const val MAX_CALENDAR_YEAR = 2999

        /** Palette handed out to newly created books, in order. */
        private val LEDGER_COLORS: List<Long> = listOf(
            0xFF00897B,
            0xFF1E88E5,
            0xFF8E24AA,
            0xFFF57C00,
            0xFF43A047,
            0xFFD81B60
        )

        fun factory(container: AppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(MainViewModel::class.java)) {
                        "Unknown ViewModel class: ${modelClass.name}"
                    }
                    return MainViewModel(container) as T
                }
            }
    }
}
