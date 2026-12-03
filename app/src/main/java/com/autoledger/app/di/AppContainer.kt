package com.autoledger.app.di

import android.content.Context
import com.autoledger.app.automation.RecurringBillScheduler
import com.autoledger.app.capture.AutoRecordCoordinator
import com.autoledger.app.capture.FloatingConfirmOverlay
import com.autoledger.app.capture.NotificationHelper
import com.autoledger.app.classifier.CategoryClassifier
import com.autoledger.app.data.AutoLedgerDatabase
import com.autoledger.app.data.LedgerRepository
import com.autoledger.app.data.SettingsStore
import com.autoledger.app.model.AutoRecordHandler
import com.autoledger.app.parser.BillParserEngine
import com.autoledger.app.parser.DeduplicationEngine
import com.autoledger.app.stats.CsvExporter
import com.autoledger.app.stats.StatisticsCalculator
import com.autoledger.app.transfer.BillCsvImporter
import com.autoledger.app.transfer.JsonBackupManager

/**
 * Hand-rolled dependency graph (this project does not use Hilt).
 *
 * Constructed once by `AutoLedgerApp.onCreate`, so every consumer — services, receivers, ViewModels —
 * shares the same database, repository and parser instances. Properties are eager `val`s and nothing
 * here performs I/O: the transfer / automation objects only capture references into this graph and do
 * their work when a caller invokes them.
 */
class AppContainer(context: Context) {

    private val appContext: Context = context.applicationContext

    // ---- storage ----------------------------------------------------------

    val database: AutoLedgerDatabase = AutoLedgerDatabase.create(appContext)

    val settingsStore: SettingsStore = SettingsStore(appContext)

    val repository: LedgerRepository = LedgerRepository(database, settingsStore)

    // ---- parsing / classification ----------------------------------------

    val parserEngine: BillParserEngine = BillParserEngine()

    val dedupEngine: DeduplicationEngine = DeduplicationEngine()

    val classifier: CategoryClassifier = CategoryClassifier()

    // ---- capture ----------------------------------------------------------

    val notificationHelper: NotificationHelper = NotificationHelper(appContext)

    /**
     * 顶部悬浮确认条。
     *
     * 构造零副作用：真正的 `WindowManager.addView` 只在 [FloatingConfirmOverlay.show] 内、并且用户
     * 已授予「显示在其他应用上层」之后才发生。
     */
    val floatingConfirmOverlay: FloatingConfirmOverlay = FloatingConfirmOverlay(appContext)

    val autoRecordHandler: AutoRecordHandler = AutoRecordCoordinator(
        repository = repository,
        parserEngine = parserEngine,
        dedupEngine = dedupEngine,
        classifier = classifier,
        notificationHelper = notificationHelper,
        floatingOverlay = floatingConfirmOverlay
    )

    // ---- transfer (import / backup) ---------------------------------------

    /** 账单 CSV 导入：解析 + 分类 + 指纹去重，逐行写库。 */
    val csvImporter: BillCsvImporter = BillCsvImporter(
        repository = repository,
        classifier = classifier,
        dedupEngine = dedupEngine
    )

    /** JSON 全量备份 / 恢复。 */
    val jsonBackupManager: JsonBackupManager = JsonBackupManager(repository = repository)

    // ---- automation -------------------------------------------------------

    /** 周期账单：按 `RecurringTemplate.nextRunEpochDay` 补记到期模板。 */
    val recurringScheduler: RecurringBillScheduler = RecurringBillScheduler(repository)

    // ---- statistics -------------------------------------------------------

    val statisticsCalculator: StatisticsCalculator = StatisticsCalculator()

    val csvExporter: CsvExporter = CsvExporter()
}
