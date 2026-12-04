package com.autoledger.app.capture

import com.autoledger.app.classifier.CategoryClassifier
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.AutoRecordHandler
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.LedgerRepositoryContract
import com.autoledger.app.model.ParseSimulationResult
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.Transaction
import com.autoledger.app.parser.BillParserEngine
import com.autoledger.app.parser.DeduplicationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The glue every capture channel funnels into:
 *
 * `settings gate -> parse -> dedup (merge instead of insert) -> classify -> account/ledger stamp -> persist -> notify/overlay`
 *
 * The coordinator is stateless and thread-safe; the notification listener, the SMS receiver and the
 * accessibility service may all call [handleRawEvent] concurrently.
 *
 * @param floatingOverlay 可选的顶部确认条。默认 null，此时整条悬浮窗链路被跳过，构造函数对既有调用方
 *   保持源码兼容。
 */
class AutoRecordCoordinator(
    private val repository: LedgerRepositoryContract,
    private val parserEngine: BillParserEngine,
    private val dedupEngine: DeduplicationEngine,
    private val classifier: CategoryClassifier,
    private val notificationHelper: NotificationHelper,
    private val floatingOverlay: FloatingConfirmOverlay? = null
) : AutoRecordHandler {

    /**
     * 悬浮条按钮回调专用作用域。
     *
     * 用户可能在任何时刻点「标记待报销 / 撤销」，此时 [handleRawEvent] 早已返回、捕获服务的协程也已
     * 结束，所以这里自持一个 `SupervisorJob` + IO 作用域，写库不会被上游取消打断。
     */
    private val overlayScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun handleRawEvent(event: RawPaymentEvent): Transaction? {
        val settings = repository.observeSettings().first()

        // Master switch + per-channel toggles. A simulator run is an explicit user action from the
        // debug screen, so it bypasses the toggles and only the parser's noise filter can reject it.
        if (!isChannelEnabled(event, settings)) return null

        val attempt = parserEngine.parse(event)
        val bill = attempt.bill ?: return null

        // Cross-channel dedup: a WeChat notification and the matching CMB SMS describe the exact same
        // payment a few seconds apart, so merge into the row that already exists.
        val windowSeconds = settings.dedupWindowSeconds.coerceIn(1, MAX_DEDUP_WINDOW_SECONDS)
        val since = System.currentTimeMillis() -
            (windowSeconds.toLong() * 1000L) -
            DEDUP_LOOKBACK_SLACK_MS
        val recent = repository.getRecentTransactions(since)
        val duplicate = dedupEngine.findDuplicate(bill, recent, windowSeconds)
        if (duplicate != null) {
            val merged = dedupEngine.mergeDetails(duplicate, bill)
            repository.updateTransaction(merged)
            return merged
        }

        val categories = repository.getAllCategories()
        val rules = repository.getEnabledRules()
        val classification = classifier.classify(bill, categories, rules)
        val category = categories.firstOrNull { it.id == classification.categoryId }

        // 账户自动匹配：卡号尾号是硬证据，其次才按支付通道挑同类账户。匹配不到就留空
        // （accountId = null），记账本身绝不因为「账户没对上」而失败。
        val matchedAccount = matchAccount(bill)
        val accountName = matchedAccount?.name?.takeIf { bill.accountName.isBlank() }
            ?: bill.accountName

        val pending = Transaction(
            amountCents = bill.amountCents,
            type = bill.type,
            categoryId = classification.categoryId,
            categoryName = classification.categoryName.ifBlank {
                category?.name ?: FALLBACK_CATEGORY_NAME
            },
            categoryColorHex = category?.colorHex ?: FALLBACK_CATEGORY_COLOR,
            categoryIcon = category?.iconName ?: FALLBACK_CATEGORY_ICON,
            merchant = bill.merchant,
            channel = bill.channel,
            source = bill.source,
            accountName = accountName,
            cardLast4 = bill.cardLast4,
            rawText = bill.rawText,
            note = bill.note,
            timestamp = bill.timestamp,
            isConfirmed = bill.confidence >= CONFIDENCE_THRESHOLD,
            fingerprint = dedupEngine.buildFingerprint(bill),
            ledgerId = settings.activeLedgerId,
            accountId = matchedAccount?.id
        )

        val generatedId = repository.insertTransaction(pending)
        val saved = if (generatedId > 0L) pending.copy(id = generatedId) else pending

        if (settings.notifyOnRecord) {
            notificationHelper.notifyTransactionRecorded(saved)
        }

        // 顶部确认条：只有用户显式打开开关、且系统真的给了悬浮窗权限时才会出现在屏幕上。
        val overlay = floatingOverlay
        if (settings.floatingConfirmEnabled && overlay != null) {
            overlay.show(
                tx = saved,
                onMarkReimbursed = { transactionId ->
                    overlayScope.launch {
                        runCatching { repository.markReimbursed(transactionId) }
                    }
                },
                onDelete = { transactionId ->
                    overlayScope.launch {
                        runCatching {
                            repository.deleteTransaction(transactionId)
                            notificationHelper.cancelTransactionRecorded(transactionId)
                        }
                    }
                }
            )
        }

        return saved
    }

    override suspend fun simulateEvent(event: RawPaymentEvent): ParseSimulationResult {
        val attempt = parserEngine.parse(event)
        val bill = attempt.bill
            ?: return ParseSimulationResult(
                matched = false,
                filteredReason = attempt.filteredReason ?: DEFAULT_FILTER_REASON
            )

        val categories = runCatching { repository.getAllCategories() }.getOrDefault(emptyList())
        val rules = runCatching { repository.getEnabledRules() }.getOrDefault(emptyList())
        val classification = runCatching { classifier.classify(bill, categories, rules) }.getOrNull()

        return ParseSimulationResult(
            matched = true,
            filteredReason = null,
            parsedBill = bill,
            matchedCategoryId = classification?.categoryId,
            matchedCategoryName = classification?.categoryName,
            matchedRuleDescription = classification?.ruleDescription
        )
    }

    /**
     * 按「卡号尾号 → 支付通道」的优先级给账单找账户。
     *
     * 尾号是唯一能区分「同一家银行的储蓄卡 / 信用卡」的证据，所以先按 [ParsedBill.cardLast4] 精确匹配；
     * 拿不到尾号时退化为按通道挑同类账户，最后用账户名做一次名称相似确认（「招商银行信用卡」对
     * 「招商银行」）。全都对不上就返回 null，让明细里留空而不是硬塞一个错账户。
     */
    private suspend fun matchAccount(bill: ParsedBill): Account? {
        val accounts = runCatching { repository.getAllAccounts() }.getOrDefault(emptyList())
        if (accounts.isEmpty()) return null

        val last4 = bill.cardLast4?.trim()?.takeIf { it.isNotEmpty() }
        if (last4 != null) {
            accounts.firstOrNull { it.cardLast4?.trim() == last4 }?.let { return it }
        }

        val candidates: List<Account> = when (bill.channel) {
            PaymentChannel.WECHAT -> accounts.filter { it.type == AccountType.WECHAT }

            PaymentChannel.ALIPAY -> {
                // 花呗账单的通道仍然是 ALIPAY，只有账户名/商户名里带「花呗」时才优先挑花呗。
                val preferHuabei = bill.accountName.contains(HUABEI_KEYWORD) ||
                    bill.merchant.contains(HUABEI_KEYWORD)
                if (preferHuabei) {
                    accounts.filter { it.type == AccountType.HUABEI } +
                        accounts.filter { it.type == AccountType.ALIPAY }
                } else {
                    accounts.filter { it.type == AccountType.ALIPAY } +
                        accounts.filter { it.type == AccountType.HUABEI }
                }
            }

            PaymentChannel.BANK_CARD, PaymentChannel.UNIONPAY -> accounts
                .filter {
                    it.type == AccountType.DEBIT_CARD || it.type == AccountType.CREDIT_CARD
                }
                // 银行 App / 短信只带「尾号」时更常见储蓄卡，把借记卡排在前面。
                .sortedBy { if (it.type == AccountType.DEBIT_CARD) 0 else 1 }

            // 其他支付 / 手动记账没有可靠的通道线索，交给用户自己选。
            PaymentChannel.OTHER_APP, PaymentChannel.MANUAL -> emptyList()
        }
        if (candidates.isEmpty()) return null

        val billAccountName = bill.accountName.trim()
        if (billAccountName.isNotEmpty()) {
            candidates.firstOrNull {
                it.name.isNotBlank() &&
                    (billAccountName.contains(it.name) || it.name.contains(billAccountName))
            }?.let { return it }
        }
        return candidates.first()
    }

    /**
     * Master switch plus the per-channel toggles from [AppSettings].
     *
     * Unknown packages are allowed through: the parser's own noise filter is the second line of
     * defence, and being permissive here keeps newly supported payment apps working without a code
     * change.
     */
    private fun isChannelEnabled(event: RawPaymentEvent, settings: AppSettings): Boolean {
        if (!settings.autoRecordEnabled && event.source != CaptureSource.SIMULATOR) return false

        return when (event.source) {
            CaptureSource.SIMULATOR -> true
            CaptureSource.MANUAL -> true
            CaptureSource.SMS -> settings.listenBankSms
            CaptureSource.ACCESSIBILITY -> settings.accessibilityFallbackEnabled
            // 账单导入与周期记账分别由 BillCsvImporter / RecurringBillScheduler 直接写入，
            // 不经过本协调器的自动捕获判定；返回 true 只为保持 when 穷尽，语义等同 MANUAL。
            CaptureSource.CSV_IMPORT -> true
            CaptureSource.RECURRING -> true
            CaptureSource.OCR -> true
            CaptureSource.QUICK_TEXT -> true
            CaptureSource.DEEPLINK -> true
            CaptureSource.NOTIFICATION -> {
                val pkg = event.packageName
                when {
                    pkg == null -> true
                    pkg in PaymentPackages.WECHAT -> settings.listenWeChat
                    pkg in PaymentPackages.ALIPAY -> settings.listenAlipay
                    pkg in PaymentPackages.UNIONPAY -> settings.listenUnionPay
                    pkg in PaymentPackages.BANK_APPS -> settings.listenBankApp
                    // Meituan / JD / Douyin receipts are payments made inside a third-party app;
                    // the bank-app toggle is the closest switch the settings screen exposes.
                    pkg in PaymentPackages.ECOMMERCE -> settings.listenBankApp
                    else -> true
                }
            }
        }
    }

    private companion object {
        /** Confidence at or above this value stores the row as confirmed. */
        const val CONFIDENCE_THRESHOLD = 0.7f
        const val MAX_DEDUP_WINDOW_SECONDS = 3600
        const val DEDUP_LOOKBACK_SLACK_MS = 5_000L
        const val DEFAULT_FILTER_REASON = "未识别到有效的支付信息"
        const val FALLBACK_CATEGORY_NAME = "其他"
        const val FALLBACK_CATEGORY_ICON = "category"
        const val FALLBACK_CATEGORY_COLOR = 0xFF607D8BL

        /** 支付宝账单里出现这个词说明走的是花呗/白条，而不是余额或余额宝。 */
        const val HUABEI_KEYWORD = "花呗"
    }
}
