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
import com.autoledger.app.items.ItemValuationCalculator
import com.autoledger.app.model.AutoRecordHandler
import com.autoledger.app.ocr.ReceiptOcrRecognizer
import com.autoledger.app.ocr.ReceiptTextParser
import com.autoledger.app.parser.BillParserEngine
import com.autoledger.app.parser.DeduplicationEngine
import com.autoledger.app.parser.NaturalLanguageBillParser
import com.autoledger.app.quick.DeepLinkParser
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

    // ---- zero-permission quick capture ------------------------------------
    // 三条零权限入口（截图 OCR / 一句话速记 / yibi:// 快捷指令）共用这三个无状态对象；
    // 它们都不碰数据库、不发网络请求，构造零副作用，所以可以直接放进 eager 图里。

    /** 本地离线中文 OCR：只在 UI 主动传入图片 Uri 时才真正跑识别。 */
    val receiptOcrRecognizer: ReceiptOcrRecognizer = ReceiptOcrRecognizer()

    /** 把 OCR 出来的小票文本解析成 [com.autoledger.app.model.ParsedBill]。 */
    val receiptTextParser: ReceiptTextParser = ReceiptTextParser()

    /** 「一句话速记」的自然语言解析：口语 -> [com.autoledger.app.parser.NaturalLanguageBillParser.QuickDraft]。 */
    val naturalLanguageParser: NaturalLanguageBillParser = NaturalLanguageBillParser()

    /**
     * `yibi://record?...` 深链解析。
     *
     * 依赖 [naturalLanguageParser]：短链里的 `text` 参数仍然走同一套口语解析，保证三个入口
     * 对「午饭 32 微信」这类输入的理解完全一致。
     */
    val deepLinkParser: DeepLinkParser = DeepLinkParser(naturalLanguageParser)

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

    // ---- 归物本 (owned items / wish list) ----------------------------------

    /**
     * 归物本估值引擎：日均成本、次均成本、折旧与残值、组合汇总。
     *
     * 纯计算、无状态、不碰数据库，和 [statisticsCalculator] 一样是「传进去一批行，返回一批数字」
     * 的对象，所以直接放进 eager 图里，由 [com.autoledger.app.ui.MainViewModel] 在合成 UI 状态时调用。
     */
    val itemValuationCalculator: ItemValuationCalculator = ItemValuationCalculator()
}
