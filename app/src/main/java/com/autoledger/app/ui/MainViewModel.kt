package com.autoledger.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.autoledger.app.capture.KeepAliveForegroundService
import com.autoledger.app.capture.PaymentNotificationListenerService
import com.autoledger.app.classifier.ClassificationResult
import com.autoledger.app.di.AppContainer
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.DaySummary
import com.autoledger.app.model.ItemCategory
import com.autoledger.app.model.ItemPortfolioSummary
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.OwnedItem
import com.autoledger.app.model.ParseSimulationResult
import com.autoledger.app.model.ParsedBill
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
import com.autoledger.app.model.WishItem
import com.autoledger.app.parser.NaturalLanguageBillParser
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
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
    val selectedCalendarDay: Int? = null,
    // ---- zero-permission quick capture --------------------------------------
    /**
     * 已经预填好、只差用户点「保存」的一条账单。
     *
     * 截图 OCR 与 `yibi://` 深链都走这条路：`id = 0L` 表示还没入库，`TransactionEditorDialog`
     * 拿到它就能省掉全部手填步骤。用户关掉弹窗后必须调用
     * [MainViewModel.consumePendingEditorDraft]，否则下次打开编辑器会重复预填。
     */
    val pendingEditorDraft: Transaction? = null,
    /** OCR 正在跑（本地离线识别，通常 1~2 秒），UI 用它显示进度指示。 */
    val isOcrProcessing: Boolean = false,
    /** 「一句话速记」的实时解析预览：边打字边显示金额 / 分类 / 解析失败原因。 */
    val quickTextPreview: QuickRecordPreview? = null,
    // ---- v1.4.0：长截图批量识别 --------------------------------------------
    /**
     * 长截图一次识别出的多笔待入账草稿（全部 `id = 0L`）。
     *
     * 批量确认面板据此渲染勾选列表；用户确认后走
     * [MainViewModel.commitBatchTransactions]，放弃则走 [MainViewModel.dismissBatchDrafts]。
     * 单笔截图不会写这里 —— 它走 [pendingEditorDraft] 的老路径。
     */
    val pendingBatchDrafts: List<Transaction> = emptyList(),
    // ---- v1.4.4：后台防杀保活中心 ------------------------------------------
    /**
     * 通知监听服务「此刻真的连着系统」吗（区别于「有没有授权」）。
     *
     * 国产 ROM 经常把已经授权的监听服务在后台悄悄回收：权限列表里仍然是已授权，可服务进程
     * 已经不在了，支付通知一条都收不到。UI 靠这个布尔值区分「在线守护中」和
     * 「已授权但被系统断开」，后者要给出「一键重连」。
     */
    val isNotificationListenerConnected: Boolean = false,
    // ---- v1.5.0：归物本（拥有的物品 / 心愿单 / 组合概览） --------------------
    /**
     * 归物本里已经录入的物品（含已退役、已出二手的，由 [ItemStatus] 区分状态）。
     *
     * 与 [transactions] 不同，这里不做账本过滤：物品是全应用共享的一份清单，
     * 无论用户当前切到哪个账本，看「我有哪些东西值多少钱」都该是同一个答案。
     */
    val ownedItems: List<OwnedItem> = emptyList(),
    /** 心愿单条目：[WishItem.purchased] 为 true 的表示已经买到手（已转化过一次）。 */
    val wishItems: List<WishItem> = emptyList(),
    /**
     * 归物本组合汇总：件数、总购入 / 总估值 / 净成本、合计日均成本、临期提醒与分类占比。
     *
     * 由 [MainViewModel] 在合成状态时用 `itemValuationCalculator.summarizePortfolio(ownedItems)`
     * 现算，[ownedItems] 一变它立刻跟着变，UI 不需要自己再算一遍。
     */
    val itemPortfolio: ItemPortfolioSummary = ItemPortfolioSummary()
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
 * 「一句话速记」的解析预览。
 *
 * 保留 [input] 是为了让 UI 能在用户改动输入后判断预览是否过期（`preview.input != currentText`
 * 即视为过期），不必二次解析。解析失败时 [draft] 为 `null`，原因放在 [errorMessage]；
 * 解析成功但分类没命中时 [matchedCategoryId] 仍然是兜底分类（见
 * [com.autoledger.app.classifier.CategoryClassifier] 第三级兜底），不会是 `null`。
 */
data class QuickRecordPreview(
    val input: String,
    /** 口语解析结果；`null` 表示这句话没解析出金额，见 [errorMessage]。 */
    val draft: NaturalLanguageBillParser.QuickDraft?,
    /** 分类器给出的分类 id；解析失败时为 `null`。 */
    val matchedCategoryId: Long?,
    val matchedCategoryName: String?,
    val errorMessage: String?
)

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
    // Zero-permission capture: all four are stateless and construct-or-free, no I/O.
    private val classifier = container.classifier
    private val naturalLanguageParser = container.naturalLanguageParser
    private val deepLinkParser = container.deepLinkParser
    private val receiptOcrRecognizer = container.receiptOcrRecognizer
    private val receiptTextParser = container.receiptTextParser
    private val dedupEngine = container.dedupEngine
    // 归物本估值：纯计算对象，只在这里被调用（evaluateItem / summarizePortfolio）。
    private val itemValuationCalculator = container.itemValuationCalculator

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
    // ---- zero-permission quick capture --------------------------------------
    private val quickTextPreview = MutableStateFlow<QuickRecordPreview?>(null)
    private val ocrProcessing = MutableStateFlow(false)
    private val pendingEditorDraft = MutableStateFlow<Transaction?>(null)
    /** 长截图一次识别出的多笔草稿；`emptyList()` 表示没有待确认的批量账单。 */
    private val pendingBatchDrafts = MutableStateFlow<List<Transaction>>(emptyList())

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

    /**
     * 归物本的两条流（物品 / 心愿单）。
     *
     * 折成一组再并进 [CoreSnapshot]：顶层 `combine` 已经是 5 个输入（Kotlin 标准重载上限），
     * 再单开一条就编译不过 —— 和 v1.4.4 的 [TransientUi]、v1.4.0 的 [QuickCaptureUi] 是同一套办法。
     */
    private data class ItemSnapshot(
        val ownedItems: List<OwnedItem>,
        val wishItems: List<WishItem>
    )

    private data class CoreSnapshot(
        val ledger: LedgerSnapshot,
        val assets: AssetSnapshot,
        val items: ItemSnapshot
    )

    private data class FilterSnapshot(
        val statsPeriod: StatsPeriod,
        val statsType: TransactionType,
        val filter: TransactionFilter
    )

    private data class CalendarUi(val year: Int, val month: Int, val selectedDay: Int?)

    private data class TransientUi(
        val simulation: ParseSimulationResult?,
        val simulating: Boolean,
        val snackbar: String?,
        /**
         * 通知监听服务此刻是否真的在线（见 [MainUiState.isNotificationListenerConnected]）。
         *
         * v1.4.4 把它折进这一组，而不是单独开一条流：顶层 `combine` 已经用满 5 个输入
         * （Kotlin 的标准重载上限），多拆一条就编译不过。
         */
        val notificationListenerConnected: Boolean
    )

    /**
     * The quick-capture streams, folded together so the top-level `combine` stays at 5 inputs.
     *
     * v1.4.0 把长截图的批量草稿也并进这一组：它和单笔预填是同一类「待确认 UI」，分开做流只会
     * 让顶层 `combine` 超参数。
     */
    private data class QuickCaptureUi(
        val preview: QuickRecordPreview?,
        val ocrProcessing: Boolean,
        val pendingDraft: Transaction?,
        val batchDrafts: List<Transaction>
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

    private val itemFlow = combine(
        repository.observeOwnedItems(),
        repository.observeWishItems()
    ) { ownedItems, wishItems ->
        ItemSnapshot(ownedItems, wishItems)
    }

    private val coreFlow = combine(ledgerFlow, assetFlow, itemFlow) { ledger, assets, items ->
        CoreSnapshot(ledger, assets, items)
    }

    private val filterFlow = combine(statsPeriod, statsType, transactionFilter) { period, type, filter ->
        FilterSnapshot(period, type, filter)
    }

    private val calendarFlow = combine(calendarYear, calendarMonth, selectedCalendarDay) { year, month, day ->
        CalendarUi(year, month, day)
    }

    private val transientFlow = combine(
        simulation,
        simulating,
        snackbar,
        PaymentNotificationListenerService.isConnectedFlow
    ) { sim, busy, message, listenerConnected ->
        TransientUi(sim, busy, message, listenerConnected)
    }

    private val quickCaptureFlow = combine(
        quickTextPreview,
        ocrProcessing,
        pendingEditorDraft,
        pendingBatchDrafts
    ) { preview, processing, pending, batch ->
        QuickCaptureUi(preview, processing, pending, batch)
    }

    val uiState: StateFlow<MainUiState> = combine(
        coreFlow,
        filterFlow,
        calendarFlow,
        transientFlow,
        quickCaptureFlow
    ) { core, filters, calendar, transient, quick ->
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
            selectedCalendarDay = calendar.selectedDay,
            pendingEditorDraft = quick.pendingDraft,
            isOcrProcessing = quick.ocrProcessing,
            quickTextPreview = quick.preview,
            pendingBatchDrafts = quick.batchDrafts,
            isNotificationListenerConnected = transient.notificationListenerConnected,
            // 归物本：两条流直接透传，组合汇总在合成时现算。
            // 估值里任何一条脏数据（未来的购入日期等）都不该把整条 uiState 流打挂，
            // 所以这里兜底成空汇总 —— 最坏情况是概览卡片显示 0，而不是整页白屏。
            ownedItems = core.items.ownedItems,
            wishItems = core.items.wishItems,
            itemPortfolio = runCatching {
                itemValuationCalculator.summarizePortfolio(core.items.ownedItems)
            }.getOrElse { ItemPortfolioSummary() }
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
     *
     * @param timestamp 自定义记账时间（epoch 毫秒）。`null` 保持老行为：编辑时沿用原记录的时间，
     *   新建时取当前时间；非 `null` 时以调用方给的为准 —— 补记昨天的消费就靠它。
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
        reimbursementStatus: ReimbursementStatus = ReimbursementStatus.NONE,
        timestamp: Long? = null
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
            // 自定义时间优先；没给就沿用老记录的时间（编辑）或当前时间（新建）。
            val resolvedTimestamp = timestamp ?: existing?.timestamp ?: System.currentTimeMillis()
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
                timestamp = resolvedTimestamp,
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

    // ---- v1.4.4：后台防杀保活中心 ------------------------------------------

    /**
     * 开关「前台保活通知」，并立刻把常驻通知服务同步到新状态。
     *
     * 两件事必须一起做：先落库（`keepAliveForegroundEnabled`），再调
     * [KeepAliveForegroundService.syncWithSettings] 起 / 停那个静默常驻通知。只改设置不同步
     * 服务，用户会看到开关变了但通知栏毫无反应；只在服务层起停不改设置，下次冷启动又会反着来。
     *
     * 服务同步失败（部分 ROM 限制前台服务）不阻断设置写入 —— 先让开关状态诚实，再用 snackbar
     * 提示结果，用户才知道到底生效没生效。
     */
    fun setKeepAliveEnabled(context: Context, enabled: Boolean) {
        viewModelScope.launch {
            repository.updateSettings { it.copy(keepAliveForegroundEnabled = enabled) }
            runCatching {
                KeepAliveForegroundService.syncWithSettings(context, enabled)
            }
            snackbar.value = if (enabled) {
                "已开启前台保活守护，大幅降低被杀后台概率"
            } else {
                "已关闭前台保活守护"
            }
        }
    }

    /**
     * 「一键重连」：让系统重新绑定通知监听服务。
     *
     * 用于「已授权但被系统断开」这个最常见的国产 ROM 故障 —— 权限还在、服务被回收，
     * [PaymentNotificationListenerService.toggleAndRebind] 会先关再开一次绑定，把服务重新拉回来。
     * 绑定是异步的，所以 snackbar 只说「请求已发出」，真实状态由
     * [MainUiState.isNotificationListenerConnected] 自己刷新。
     */
    fun rebindNotificationListener(context: Context) {
        viewModelScope.launch {
            runCatching {
                PaymentNotificationListenerService.toggleAndRebind(context)
            }
            snackbar.value = "已向系统发送重连请求，请稍候查看在线状态"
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

    // ---- zero-permission quick capture --------------------------------------

    /**
     * 「一句话速记」的试算：解析 + 分类，**不落库**。
     *
     * 结果写进 [MainUiState.quickTextPreview]，速记面板据此实时显示「理解成了多少钱 / 什么分类」。
     * 输入为空时直接清空预览，避免面板上残留上一次的金额。
     */
    fun previewQuickText(input: String) {
        val clean = input.trim()
        if (clean.isEmpty()) {
            quickTextPreview.value = null
            return
        }
        val draft = naturalLanguageParser.parse(clean)
        if (draft == null) {
            quickTextPreview.value = QuickRecordPreview(
                input = clean,
                draft = null,
                matchedCategoryId = null,
                matchedCategoryName = null,
                errorMessage = "没听懂这句话，试试「午饭 32 微信」"
            )
            return
        }
        val snapshot = uiState.value
        val classification = classifier.classify(
            draftToBill(draft, CaptureSource.QUICK_TEXT),
            snapshot.categories,
            snapshot.rules
        )
        quickTextPreview.value = QuickRecordPreview(
            input = clean,
            draft = draft,
            matchedCategoryId = classification.categoryId,
            matchedCategoryName = classification.categoryName,
            errorMessage = null
        )
    }

    /**
     * 一句话速记的「确认」：解析 -> 自动分类 -> 自动匹配账户 -> 直接入库。
     *
     * 真正的零权限闭环：不需要通知读取、无障碍、短信，用户说一句就有一条账单。
     * 成功后清空预览并回调 [onSuccess]（面板关闭由调用方决定）。
     */
    fun commitQuickText(input: String, onSuccess: () -> Unit = {}) {
        val clean = input.trim()
        if (clean.isEmpty()) {
            snackbar.value = "先写点什么，比如「打车 18 支付宝」"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val draft = naturalLanguageParser.parse(clean)
            if (draft == null) {
                snackbar.value = "没听懂「$clean」，试试「咖啡 18 微信」"
                return@launch
            }
            if (draft.amountCents <= 0L) {
                snackbar.value = "没识别出金额，试试「咖啡 18」"
                return@launch
            }
            val classification = classifier.classify(
                draftToBill(draft, CaptureSource.QUICK_TEXT),
                snapshot.categories,
                snapshot.rules
            )
            val transaction = buildQuickTransaction(
                draft = draft,
                classification = classification,
                category = snapshot.categoryById(classification.categoryId),
                account = matchAccount(draft.accountHint, draft.channel),
                source = CaptureSource.QUICK_TEXT,
                ledgerId = snapshot.activeLedgerId
            )
            repository.insertTransaction(transaction)
            quickTextPreview.value = null
            snackbar.value = "已速记：${transaction.merchant} ¥${formatCents(transaction.amountCents)}"
            onSuccess()
        }
    }

    fun clearQuickTextPreview() {
        quickTextPreview.value = null
    }

    /**
     * 截图 / 相册图片 -> 本地离线 OCR -> 小票解析 -> 预填编辑器（或批量面板）。
     *
     * 刻意**不直接入库**：OCR 难免有误差，把结果塞进 [MainUiState.pendingEditorDraft] 让用户
     * 看一眼、改一个数字就能保存，才是「1 次点击记账」而不会记错账。
     *
     * v1.4.0 起改用 `ReceiptTextParser.parseAll`：一张长截图里常常叠着好几笔账单，
     *  - 识别到 0 笔：提示裁剪或手动记账；
     *  - 识别到 1 笔：老路径，`pendingEditorDraft` 预填编辑器；
     *  - 识别到 2 笔以上：全部转成草稿塞进 [MainUiState.pendingBatchDrafts]，走批量确认面板。
     * 两种情况都**保留 OCR 解析出来的时间戳**，截图里的支付时间不会被「现在」覆盖。
     *
     * @param context 用于提供 ML Kit 的 `InputImage.fromFilePath` 所需的 `ContentResolver`
     * @param uri 用户从相册 / 分享面板选中的图片
     */
    fun recognizeReceiptImage(context: Context, uri: Uri) {
        viewModelScope.launch {
            if (ocrProcessing.value) return@launch
            ocrProcessing.value = true
            val bills = runCatching {
                val ocrText = receiptOcrRecognizer.recognizeFromUri(context, uri)
                receiptTextParser.parseAll(ocrText)
            }.getOrElse { emptyList() }
                .filter { it.amountCents > 0L }
            ocrProcessing.value = false

            val snapshot = uiState.value

            if (bills.isEmpty()) {
                pendingEditorDraft.value = null
                pendingBatchDrafts.value = emptyList()
                snackbar.value = "未在截图中识别到有效账单，可尝试裁剪或手动记账"
                return@launch
            }

            if (bills.size == 1) {
                // 单笔：保持原有「预填编辑器 + 一次确认」的体验。
                val draft = buildOcrTransaction(bills.first(), snapshot)
                pendingBatchDrafts.value = emptyList()
                pendingEditorDraft.value = draft
                snackbar.value =
                    "已识别：${draft.merchant} ¥${formatCents(draft.amountCents)}，确认后保存"
                return@launch
            }

            // 多笔：长截图批量入账，全部草稿挂到批量确认面板。
            val drafts = bills.map { bill -> buildOcrTransaction(bill, snapshot) }
            pendingEditorDraft.value = null
            pendingBatchDrafts.value = drafts
            snackbar.value = "长截图识别成功：共发现 ${drafts.size} 笔账单"
        }
    }

    /**
     * 一笔 OCR 结果 -> 待入库 [Transaction]（`id = 0L`）。
     *
     * 单笔预填与长截图批量草稿共用这一个出口，保证两条路径的分类 / 账户 / 时间戳规则完全一致：
     * 分类走三级分类器，账户走「账户名 > 类型关键词 > 通道默认」，时间戳保留
     * [ParsedBill.timestamp]（截图里往往带真实支付时间，不能被"现在"覆盖）。
     */
    private fun buildOcrTransaction(bill: ParsedBill, snapshot: MainUiState): Transaction {
        val classification = classifier.classify(bill, snapshot.categories, snapshot.rules)
        val account = matchAccount(bill.accountName, bill.channel)
        val category = snapshot.categoryById(classification.categoryId)
        return Transaction(
            id = 0L,
            amountCents = bill.amountCents.coerceAtLeast(0L),
            type = bill.type,
            categoryId = classification.categoryId,
            categoryName = classification.categoryName,
            categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
            categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
            merchant = bill.merchant.trim().ifBlank { defaultMerchantLabel(bill.type) },
            channel = bill.channel,
            source = CaptureSource.OCR,
            accountName = account?.name
                ?: bill.accountName.trim().takeIf { it.isNotEmpty() }
                ?: bill.channel.displayName,
            cardLast4 = bill.cardLast4 ?: account?.cardLast4,
            rawText = bill.rawText,
            note = bill.note,
            timestamp = bill.timestamp,
            isConfirmed = true,
            fingerprint = "",
            ledgerId = snapshot.activeLedgerId,
            accountId = account?.id,
            toAccountId = null,
            tags = emptyList(),
            reimbursementStatus = ReimbursementStatus.NONE
        )
    }

    /**
     * 处理 `yibi://record?...`（快捷指令 / 脚本 / 二维码）。
     *
     * 分类优先用链接里的 `category` 提示（按名字匹配当前分类表），匹配不上才回落到分类器；
     * `autosave=1` 时直接入库，否则预填编辑器等一次确认。
     */
    fun handleDeepLink(uriString: String) {
        val payload = runCatching { deepLinkParser.parseUriString(uriString) }.getOrNull()
        if (payload == null) {
            snackbar.value = "无法识别的快捷指令链接"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val draft = payload.draft
            val classification = resolveCategoryByHint(payload.categoryNameHint, draft, snapshot)
                ?: classifier.classify(
                    draftToBill(draft, CaptureSource.DEEPLINK),
                    snapshot.categories,
                    snapshot.rules
                )
            val transaction = buildQuickTransaction(
                draft = draft,
                classification = classification,
                category = snapshot.categoryById(classification.categoryId),
                account = matchAccount(draft.accountHint, draft.channel),
                source = CaptureSource.DEEPLINK,
                ledgerId = snapshot.activeLedgerId
            )
            if (payload.autoSave) {
                repository.insertTransaction(transaction)
                pendingEditorDraft.value = null
                snackbar.value = "已按快捷指令入账：${transaction.merchant} " +
                    "¥${formatCents(transaction.amountCents)}"
            } else {
                pendingEditorDraft.value = transaction
                snackbar.value = "已填充：${transaction.merchant} " +
                    "¥${formatCents(transaction.amountCents)}，确认后保存"
            }
        }
    }

    /** 编辑器消费完预填账单后必须调用，否则下次打开会重复预填同一条。 */
    fun consumePendingEditorDraft() {
        pendingEditorDraft.value = null
    }

    // ---- v1.4.0：长截图批量入账 --------------------------------------------

    /**
     * 把用户在批量面板里勾选的草稿一次性入账。
     *
     * 去重策略复用 [com.autoledger.app.parser.DeduplicationEngine]：先比指纹，再比「同金额 +
     * 同方向 + 商户相近」的最近记录。窗口取 `dedupWindowSeconds` 与
     * [BATCH_DEDUP_WINDOW_SECONDS] 的较小值 —— 批量场景宁紧勿松，避免把「同一张长截图里两杯
     * 同价咖啡」误判成重复。
     *
     * 入账后清空 [MainUiState.pendingBatchDrafts]，因此面板会自动收起。
     */
    fun commitBatchTransactions(selected: List<Transaction>) {
        if (selected.isEmpty()) {
            pendingBatchDrafts.value = emptyList()
            snackbar.value = "没有选中任何账单"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val existing = snapshot.allTransactions
            val windowSeconds = minOf(
                snapshot.settings.dedupWindowSeconds,
                BATCH_DEDUP_WINDOW_SECONDS
            )
            var inserted = 0
            selected.forEach { draft ->
                if (findBatchDuplicate(draft, existing, windowSeconds) != null) return@forEach
                repository.insertTransaction(draft.copy(id = 0L, source = CaptureSource.OCR))
                inserted += 1
            }
            pendingBatchDrafts.value = emptyList()
            snackbar.value = if (inserted > 0) {
                "已批量入账 $inserted 笔账单"
            } else {
                "已批量入账 0 笔账单，选中的记录都已入账"
            }
        }
    }

    /** 关掉批量面板并丢弃全部草稿（不写库）。 */
    fun dismissBatchDrafts() {
        pendingBatchDrafts.value = emptyList()
    }

    /** 批量入账去重：命中既有记录时返回它，否则 `null`。 */
    private fun findBatchDuplicate(
        draft: Transaction,
        existing: List<Transaction>,
        windowSeconds: Int
    ): Transaction? = runCatching {
        dedupEngine.findDuplicate(draft.toParsedBill(), existing, windowSeconds)
    }.getOrNull()

    /** 把待入账草稿还原成 [ParsedBill]，只为复用去重引擎的判定规则。 */
    private fun Transaction.toParsedBill(): ParsedBill = ParsedBill(
        amountCents = amountCents,
        type = type,
        channel = channel,
        merchant = merchant,
        accountName = accountName,
        cardLast4 = cardLast4,
        balanceCents = null,
        rawText = rawText,
        source = source,
        timestamp = timestamp,
        confidence = 1.0f,
        note = note
    )

    // ---- quick capture helpers ---------------------------------------------

    /**
     * 把口语解析结果包成 [ParsedBill]，因为三级分类器只认这个类型。
     *
     * `accountName` 用账户提示兜底通道名，只是为了让分类器看到「花呗」「微信」这类关键词。
     */
    private fun draftToBill(
        draft: NaturalLanguageBillParser.QuickDraft,
        source: CaptureSource
    ): ParsedBill = ParsedBill(
        amountCents = draft.amountCents,
        type = draft.type,
        channel = draft.channel,
        merchant = draft.merchant,
        accountName = draft.accountHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: draft.channel.displayName,
        rawText = draft.rawText.ifBlank { draft.merchant },
        source = source,
        timestamp = draft.timestamp,
        note = draft.note
    )

    /** 单一的「草稿 -> 待入库账单」出口，保证三个入口的字段填充规则完全一致。 */
    private fun buildQuickTransaction(
        draft: NaturalLanguageBillParser.QuickDraft,
        classification: ClassificationResult,
        category: Category?,
        account: Account?,
        source: CaptureSource,
        ledgerId: Long
    ): Transaction = Transaction(
        id = 0L,
        amountCents = draft.amountCents.coerceAtLeast(0L),
        type = draft.type,
        categoryId = classification.categoryId,
        categoryName = category?.name ?: classification.categoryName,
        categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
        categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
        merchant = draft.merchant.trim().ifBlank { defaultMerchantLabel(draft.type) },
        channel = draft.channel,
        source = source,
        accountName = account?.name
            ?: draft.accountHint?.trim()?.takeIf { it.isNotEmpty() }
            ?: draft.channel.displayName,
        cardLast4 = account?.cardLast4,
        rawText = draft.rawText,
        note = draft.note,
        timestamp = draft.timestamp,
        isConfirmed = true,
        fingerprint = "",
        ledgerId = if (ledgerId > 0L) ledgerId else DEFAULT_LEDGER_ID,
        accountId = account?.id,
        toAccountId = null,
        tags = draft.tags,
        reimbursementStatus = draft.reimbursementStatus
    )

    /**
     * 账户自动匹配，优先级：账户名 > 类型关键词（花呗 / 白条 / 信用卡…）> 支付通道默认账户。
     *
     * 匹配不到就返回 `null`，账单只记通道名——宁可少一个 `accountId` 也不要错挂到别的卡上。
     */
    private fun matchAccount(hint: String?, channel: PaymentChannel): Account? {
        val accounts = uiState.value.accounts
        if (accounts.isEmpty()) return null
        val cleanHint = hint?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanHint != null) {
            accounts.firstOrNull { it.name.contains(cleanHint, ignoreCase = true) }
                ?.let { return it }
            accounts.firstOrNull {
                it.name.isNotBlank() && cleanHint.contains(it.name, ignoreCase = true)
            }?.let { return it }
            accountTypeForHint(cleanHint)?.let { type ->
                accounts.firstOrNull { it.type == type }?.let { return it }
            }
        }
        val channelType = accountTypeForChannel(channel) ?: return null
        return accounts.firstOrNull { it.type == channelType }
    }

    private fun accountTypeForHint(hint: String): AccountType? = when {
        hint.contains("花呗") || hint.contains("白条") -> AccountType.HUABEI
        hint.contains("信用卡") -> AccountType.CREDIT_CARD
        hint.contains("储蓄卡") || hint.contains("银行卡") || hint.contains("借记卡") ->
            AccountType.DEBIT_CARD
        hint.contains("微信") -> AccountType.WECHAT
        hint.contains("支付宝") || hint.contains("余额宝") || hint.contains("余额") ->
            AccountType.ALIPAY
        hint.contains("现金") -> AccountType.CASH
        hint.contains("理财") || hint.contains("基金") -> AccountType.INVESTMENT
        else -> null
    }

    private fun accountTypeForChannel(channel: PaymentChannel): AccountType? = when (channel) {
        PaymentChannel.WECHAT -> AccountType.WECHAT
        PaymentChannel.ALIPAY -> AccountType.ALIPAY
        PaymentChannel.BANK_CARD, PaymentChannel.UNIONPAY -> AccountType.DEBIT_CARD
        PaymentChannel.OTHER_APP, PaymentChannel.MANUAL -> null
    }

    /**
     * 深链里的 `category` 提示：先按名字精确匹配（且类型一致），再退化到包含匹配。
     *
     * 返回 `null` 表示「提示没对上任何分类」，调用方回落到 [classifier]。
     */
    private fun resolveCategoryByHint(
        categoryNameHint: String?,
        draft: NaturalLanguageBillParser.QuickDraft,
        snapshot: MainUiState
    ): ClassificationResult? {
        val hint = categoryNameHint?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val categories = snapshot.categories
        val match = categories.firstOrNull {
            it.type == draft.type && it.name.equals(hint, ignoreCase = true)
        } ?: categories.firstOrNull { it.name.equals(hint, ignoreCase = true) }
            ?: categories.firstOrNull {
                it.type == draft.type && it.name.contains(hint, ignoreCase = true)
            } ?: categories.firstOrNull { it.name.contains(hint, ignoreCase = true) }
            ?: return null
        return ClassificationResult(
            categoryId = match.id,
            categoryName = match.name,
            ruleDescription = "快捷指令分类提示：「$hint」→ ${match.name}"
        )
    }

    private fun defaultMerchantLabel(type: TransactionType): String = when (type) {
        TransactionType.EXPENSE -> "支出"
        TransactionType.INCOME -> "收入"
        TransactionType.TRANSFER -> "账户转账"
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

    // ---- v1.5.0：归物本（物品 / 心愿单 / 回血） ------------------------------

    /**
     * 新增或更新一件物品。
     *
     * `id == 0L` 走插入，否则走更新。[syncExpenseTransaction] 只在「新增 + 购入价大于 0」时才真的
     * 记账：编辑一件已经同步过的物品再保存，不应该在账本里多出一条重复支出。补记的那笔消费
     * （`EXPENSE` / `MANUAL` / 备注「归物本同步记账」）落库后，id 会回填到
     * [OwnedItem.linkedTransactionId]，于是「归物本」和「账单」说的是同一笔钱。
     *
     * 时间取 [OwnedItem.purchaseEpochDay] 当天**中午**：刚过零点录入的物品不会掉到前一天。
     */
    fun saveOwnedItem(item: OwnedItem, syncExpenseTransaction: Boolean = false) {
        val cleanName = item.name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入物品名称"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val normalized = item.copy(
                name = cleanName,
                brand = item.brand.trim(),
                storageLocation = item.storageLocation.trim(),
                note = item.note.trim(),
                purchasePriceCents = item.purchasePriceCents.coerceAtLeast(0L),
                extraCostCents = item.extraCostCents.coerceAtLeast(0L),
                resalePriceCents = item.resalePriceCents.coerceAtLeast(0L),
                tags = item.tags
                    .map { it.trim().removePrefix("#") }
                    .filter { it.isNotEmpty() }
                    .distinct()
            )
            val isNew = normalized.id == 0L
            val itemId: Long = if (isNew) {
                repository.insertOwnedItem(normalized)
            } else {
                repository.updateOwnedItem(normalized)
                normalized.id
            }

            val shouldSyncExpense = isNew &&
                syncExpenseTransaction &&
                normalized.purchasePriceCents > 0L &&
                itemId > 0L
            if (shouldSyncExpense) {
                val categoryId = matchingExpenseCategoryId(normalized, snapshot)
                val category = snapshot.categoryById(categoryId)
                val transactionId = repository.insertTransaction(
                    Transaction(
                        id = 0L,
                        amountCents = normalized.purchasePriceCents,
                        type = TransactionType.EXPENSE,
                        categoryId = categoryId,
                        categoryName = category?.name ?: "其他支出",
                        categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
                        categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
                        merchant = normalized.name,
                        channel = PaymentChannel.MANUAL,
                        source = CaptureSource.MANUAL,
                        accountName = PaymentChannel.MANUAL.displayName,
                        cardLast4 = null,
                        rawText = "",
                        note = ITEM_SYNC_EXPENSE_NOTE,
                        timestamp = epochDayToNoonMillis(normalized.purchaseEpochDay),
                        isConfirmed = true,
                        fingerprint = "",
                        ledgerId = snapshot.activeLedgerId,
                        accountId = null,
                        toAccountId = null,
                        tags = emptyList(),
                        reimbursementStatus = ReimbursementStatus.NONE
                    )
                )
                if (transactionId > 0L) {
                    repository.updateOwnedItem(
                        normalized.copy(id = itemId, linkedTransactionId = transactionId)
                    )
                }
            }

            snackbar.value = when {
                !isNew -> "已更新「${normalized.name}」"
                shouldSyncExpense ->
                    "已归档「${normalized.name}」，并同步记一笔支出 " +
                        "¥${formatCents(normalized.purchasePriceCents)}"
                else -> "已归档「${normalized.name}」到归物本"
            }
        }
    }

    /**
     * 从归物本移除一件物品。
     *
     * 刻意**不**连带删除 [OwnedItem.linkedTransactionId] 指向的那笔支出：删物品只是「不再统计它的
     * 日均成本」，那笔钱确实花过，账本该留着。要删账请去账单页操作。
     */
    fun deleteOwnedItem(id: Long) {
        viewModelScope.launch {
            val name = uiState.value.ownedItems.firstOrNull { it.id == id }?.name
            repository.deleteOwnedItem(id)
            snackbar.value = if (name != null) "已从归物本移除「$name」" else "已从归物本移除该物品"
        }
    }

    /** 按次打卡：用一次就把 `usageCount` +1、把今天记成最近使用日，次均成本随之摊薄。 */
    fun checkInOwnedItem(id: Long) {
        viewModelScope.launch {
            repository.incrementItemUsage(id, LocalDate.now().toEpochDay())
            snackbar.value = "已打卡使用 +1，次均成本已更新"
        }
    }

    /**
     * 退役或出二手。
     *
     * 无论哪种结局都写三件事：[ItemStatus]、[OwnedItem.resalePriceCents]、[OwnedItem.retireEpochDay]；
     * 只有 [recordResaleIncome] 为真且真的卖了钱，才额外记一条 `INCOME` 把回血落到账上。
     * 回血商户名带「（二手回血）」后缀，用户在账单页一眼能看出这不是工资类收入。
     */
    fun retireOrSellOwnedItem(
        item: OwnedItem,
        newStatus: ItemStatus,
        resalePriceCents: Long,
        retireEpochDay: Long,
        recordResaleIncome: Boolean
    ) {
        if (item.id == 0L) {
            snackbar.value = "先保存这件物品，再登记退役或出二手"
            return
        }
        viewModelScope.launch {
            val snapshot = uiState.value
            val safeResale = resalePriceCents.coerceAtLeast(0L)
            repository.updateOwnedItem(
                item.copy(
                    status = newStatus,
                    resalePriceCents = safeResale,
                    retireEpochDay = retireEpochDay
                )
            )
            val shouldRecordIncome = recordResaleIncome && safeResale > 0L
            if (shouldRecordIncome) {
                val incomeCategory = snapshot.incomeCategories.firstOrNull {
                    it.name.contains("退款") || it.name.contains("二手")
                } ?: snapshot.incomeCategories.firstOrNull()
                repository.insertTransaction(
                    Transaction(
                        id = 0L,
                        amountCents = safeResale,
                        type = TransactionType.INCOME,
                        categoryId = incomeCategory?.id ?: 0L,
                        categoryName = incomeCategory?.name ?: "其他收入",
                        categoryColorHex = incomeCategory?.colorHex ?: DEFAULT_CATEGORY_COLOR,
                        categoryIcon = incomeCategory?.iconName ?: DEFAULT_CATEGORY_ICON,
                        merchant = "${item.name}（二手回血）",
                        channel = PaymentChannel.MANUAL,
                        source = CaptureSource.MANUAL,
                        accountName = PaymentChannel.MANUAL.displayName,
                        cardLast4 = null,
                        rawText = "",
                        note = ITEM_RESALE_NOTE,
                        timestamp = epochDayToNoonMillis(retireEpochDay),
                        isConfirmed = true,
                        fingerprint = "",
                        ledgerId = snapshot.activeLedgerId,
                        accountId = null,
                        toAccountId = null,
                        tags = emptyList(),
                        reimbursementStatus = ReimbursementStatus.NONE
                    )
                )
            }
            snackbar.value = when {
                shouldRecordIncome ->
                    "「${item.name}」${newStatus.displayName}，回血 " +
                        "¥${formatCents(safeResale)} 已入账"
                newStatus == ItemStatus.SOLD -> "「${item.name}」已标记为出二手"
                newStatus == ItemStatus.RETIRED -> "「${item.name}」已退役，本金定格"
                else -> "「${item.name}」状态已更新为${newStatus.displayName}"
            }
        }
    }

    /** 新增或更新心愿单条目（`id == 0L` 插入，否则更新）。 */
    fun saveWishItem(wish: WishItem) {
        val cleanName = wish.name.trim()
        if (cleanName.isEmpty()) {
            snackbar.value = "请输入心愿物品名称"
            return
        }
        viewModelScope.launch {
            val normalized = wish.copy(
                name = cleanName,
                note = wish.note.trim(),
                estimatedPriceCents = wish.estimatedPriceCents.coerceAtLeast(0L),
                desireLevel = wish.desireLevel.coerceIn(MIN_DESIRE_LEVEL, MAX_DESIRE_LEVEL),
                coolingDays = wish.coolingDays.coerceAtLeast(0)
            )
            if (normalized.id == 0L) {
                repository.insertWishItem(normalized)
                snackbar.value = "已加入心愿单：「${normalized.name}」"
            } else {
                repository.updateWishItem(normalized)
                snackbar.value = "已更新心愿：「${normalized.name}」"
            }
        }
    }

    fun deleteWishItem(id: Long) {
        viewModelScope.launch {
            val name = uiState.value.wishItems.firstOrNull { it.id == id }?.name
            repository.deleteWishItem(id)
            snackbar.value = if (name != null) "已从心愿单移除「$name」" else "已从心愿单移除"
        }
    }

    /**
     * 心愿成真：先在心愿单里打上已购标记，再按**实际成交价**生成一件真实物品。
     *
     * 价格由调用方传 [actualPriceCents] 而不是复用估价，是因为心愿单记的是「我以为要多少钱」，
     * 归物本必须记「我真的花了多少钱」—— 后者才是日均成本的分母。想顺手记账就把
     * [syncExpenseTransaction] 置真，[saveOwnedItem] 会负责补那一笔支出。
     */
    fun convertWishToOwnedItem(
        wish: WishItem,
        actualPriceCents: Long,
        storageLocation: String,
        syncExpenseTransaction: Boolean
    ) {
        viewModelScope.launch {
            if (wish.id > 0L) {
                repository.updateWishItem(wish.copy(purchased = true))
            }
            saveOwnedItem(
                OwnedItem(
                    name = wish.name,
                    category = wish.category,
                    purchasePriceCents = actualPriceCents.coerceAtLeast(0L),
                    purchaseEpochDay = LocalDate.now().toEpochDay(),
                    storageLocation = storageLocation.trim(),
                    note = wish.note
                ),
                syncExpenseTransaction = syncExpenseTransaction
            )
        }
    }

    /**
     * 把用户挑的图片复制到应用私有目录，返回落盘后的绝对路径（失败返回 `null`）。
     *
     * 不存原图：相册照片动辄 4000px 宽，原样塞进 `filesDir` 会白吃几十 MB。这里先用
     * [BitmapFactory.Options.inJustDecodeBounds] 只读尺寸，再按 2 的幂次降采样解码，最后把最长边
     * 压到 [ITEM_PHOTO_MAX_DIMENSION]（1024px）并以 JPEG 85 落盘 —— 一件物品一两百 KB，
     * 列表和详情页都看得清，备份也不会被图片撑爆。
     *
     * 全程 `runCatching` 兜底：`Uri` 读权限被回收、文件损坏、磁盘写满都只返回 `null`，
     * 调用方照旧走「不带头图」的流程，不会因为一张图把归物本弄崩。
     *
     * 这是同步函数（签名由调用方约定）：负责发起选择的 UI 应该在 IO 线程上调它，
     * 或者把它包进 `withContext(Dispatchers.IO)`，别在主线程解码大图。
     */
    fun copyItemPhotoToLocal(context: Context, uri: Uri): String? = runCatching {
        val directory = File(context.filesDir, ITEM_PHOTO_DIR_NAME)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IllegalStateException("cannot create ${directory.absolutePath}")
        }
        val destination = File(directory, "item_${System.currentTimeMillis()}.jpg")

        // 第一遍只读尺寸，不分配像素内存。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = context.contentResolver.openInputStream(uri).use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IllegalStateException("decode failed for $uri")

        var wrote = false
        try {
            val scaled = scaleDown(decoded)
            FileOutputStream(destination).use { output ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, ITEM_PHOTO_QUALITY, output)) {
                    throw IllegalStateException("compress failed for ${destination.absolutePath}")
                }
                output.flush()
            }
            if (scaled !== decoded) scaled.recycle()
            wrote = true
            destination.absolutePath
        } finally {
            decoded.recycle()
            // 中途失败（磁盘满 / 压缩异常）别留下半张打不开的图。
            if (!wrote) destination.delete()
        }
    }.getOrNull()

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

    // ---- 归物本 helpers ----------------------------------------------------

    /**
     * 物品分类 -> 一条支出分类 id，让「同步记账」尽量落在语义最近的分类上。
     *
     * 顺序：分类名直接包含物品分类名（「数码电子」对「数码」这类自定义分类）> 关键词表 >
     * 第一条支出分类。分类表为空时返回 `0L`，账单仍会落库，只是显示「未分类」。
     */
    private fun matchingExpenseCategoryId(item: OwnedItem, snapshot: MainUiState): Long {
        val expenseCategories = snapshot.expenseCategories
        if (expenseCategories.isEmpty()) return 0L
        expenseCategories.firstOrNull {
            it.name.contains(item.category.displayName, ignoreCase = true)
        }?.let { return it.id }
        ITEM_CATEGORY_EXPENSE_KEYWORDS[item.category].orEmpty().forEach { keyword ->
            expenseCategories.firstOrNull { it.name.contains(keyword, ignoreCase = true) }
                ?.let { return it.id }
        }
        return expenseCategories.first().id
    }

    /**
     * epochDay（本地日历日）-> 当天**中午**的毫秒时间戳。
     *
     * 用中午而不是零点：凌晨记账时零点很容易因为时区/夏令时换算掉到「前一天」，
     * 让月度统计把一笔支出算错月份。
     */
    private fun epochDayToNoonMillis(epochDay: Long): Long =
        LocalDate.ofEpochDay(epochDay)
            .atTime(12, 0)
            .atZone(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

    /**
     * 计算 [BitmapFactory.Options.inSampleSize]：只按 2 的幂次缩小，解码出的位图最长边不超过
     * [ITEM_PHOTO_MAX_DIMENSION]，避免 4000px 原图一次性吃掉几十 MB 堆内存。
     */
    private fun sampleSizeFor(width: Int, height: Int): Int {
        var sample = 1
        var longest = maxOf(width, height)
        while (longest > ITEM_PHOTO_MAX_DIMENSION && longest / 2 > 0) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    /** 降采样后最长边可能仍略超限（尺寸不是 2 的幂），再等比缩到 [ITEM_PHOTO_MAX_DIMENSION]。 */
    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= 0 || longest <= ITEM_PHOTO_MAX_DIMENSION) return bitmap
        val ratio = ITEM_PHOTO_MAX_DIMENSION.toFloat() / longest.toFloat()
        val width = (bitmap.width * ratio).toInt().coerceAtLeast(1)
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    companion object {

        /** Mirrors `DefaultAccountsAndLedgers.DEFAULT_LEDGER_ID`. */
        private const val DEFAULT_LEDGER_ID: Long = 1L

        private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B

        private const val DEFAULT_TRANSFER_COLOR: Long = 0xFF546E7A

        private const val DEFAULT_CATEGORY_ICON = "category"

        private const val MIN_CALENDAR_YEAR = 1970

        private const val MAX_CALENDAR_YEAR = 2999

        /**
         * 批量入账的去重窗口上限（秒）。
         *
         * 长截图的每笔账单时间戳来自解析结果，重复入账通常发生在几十秒内；窗口再放宽会把
         * 「同一商户同价的两笔真实消费」误合并。
         */
        private const val BATCH_DEDUP_WINDOW_SECONDS = 180

        // ---- 归物本 ---------------------------------------------------------

        /** 物品照片目录名；相对 `context.filesDir`，不进公共相册，也不需要存储权限。 */
        private const val ITEM_PHOTO_DIR_NAME = "item_photos"

        /** 照片最长边上限（px）：够列表和详情页看清，又不会让私有目录膨胀。 */
        private const val ITEM_PHOTO_MAX_DIMENSION = 1024

        /** JPEG 压缩质量；85 是肉眼无损与文件大小的平衡点。 */
        private const val ITEM_PHOTO_QUALITY = 85

        /** 归物本同步记账写进账单备注的固定文案，用户在账单页搜这四个字就能找到全部。 */
        private const val ITEM_SYNC_EXPENSE_NOTE = "归物本同步记账"

        private const val ITEM_RESALE_NOTE = "归物本二手回血"

        private const val MIN_DESIRE_LEVEL = 1

        private const val MAX_DESIRE_LEVEL = 5

        /** 物品分类 -> 同步记账时优先匹配的支出分类关键词（按顺序尝试，命中即用）。 */
        private val ITEM_CATEGORY_EXPENSE_KEYWORDS: Map<ItemCategory, List<String>> = mapOf(
            ItemCategory.DIGITAL to listOf("数码", "购物", "其他"),
            ItemCategory.APPLIANCE to listOf("居住", "购物", "其他"),
            ItemCategory.CLOTHING to listOf("服饰", "购物", "其他"),
            ItemCategory.BEAUTY to listOf("美妆", "购物", "医疗", "其他"),
            ItemCategory.SPORTS to listOf("运动", "娱乐", "购物", "其他"),
            ItemCategory.BOOK_HOBBY to listOf("学习", "娱乐", "购物", "其他"),
            ItemCategory.DAILY to listOf("日用", "购物", "其他"),
            ItemCategory.OTHER to listOf("其他", "购物")
        )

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
