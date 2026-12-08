package com.autoledger.app.model

enum class TransactionType(val displayName: String) {
    EXPENSE("支出"),
    INCOME("收入"),
    TRANSFER("转账")
}

enum class PaymentChannel(val displayName: String) {
    WECHAT("微信"),
    ALIPAY("支付宝"),
    BANK_CARD("银行卡"),
    UNIONPAY("云闪付"),
    OTHER_APP("其他支付"),
    MANUAL("手动记账")
}

enum class CaptureSource(val displayName: String) {
    NOTIFICATION("通知监听"),
    SMS("银行短信"),
    ACCESSIBILITY("无障碍辅助"),
    MANUAL("手动录入"),
    SIMULATOR("模拟测试"),
    CSV_IMPORT("账单导入"),
    RECURRING("周期记账"),
    OCR("截图识别"),
    QUICK_TEXT("一句话速记"),
    DEEPLINK("快捷指令")
}

enum class RuleMatchType(val displayName: String) {
    CONTAINS("包含关键词"),
    REGEX("正则表达式"),
    EXACT("精确匹配")
}

enum class StatsPeriod(val displayName: String) {
    WEEK("本周"),
    MONTH("本月"),
    YEAR("本年")
}

enum class AccountType(val displayName: String, val isLiability: Boolean) {
    WECHAT("微信", false),
    ALIPAY("支付宝", false),
    DEBIT_CARD("储蓄卡", false),
    CASH("现金", false),
    CREDIT_CARD("信用卡", true),
    HUABEI("花呗/白条", true),
    INVESTMENT("理财账户", false),
    OTHER("其他账户", false)
}

enum class ReimbursementStatus(val displayName: String) {
    NONE("无需报销"),
    PENDING("待报销"),
    REIMBURSED("已报销")
}

enum class RecurrenceFrequency(val displayName: String) {
    DAILY("每天"),
    WEEKLY("每周"),
    MONTHLY("每月"),
    YEARLY("每年")
}

data class Account(
    val id: Long = 0,
    val name: String,
    val type: AccountType,
    val balanceCents: Long = 0L,
    val creditLimitCents: Long = 0L,
    val cardLast4: String? = null,
    val colorHex: Long = 0xFF00897B,
    val includeInNetWorth: Boolean = true,
    val sortOrder: Int = 0
)

data class LedgerBook(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val iconName: String = "menu_book",
    val colorHex: Long = 0xFF00897B,
    val isDefault: Boolean = false
)

data class RecurringTemplate(
    val id: Long = 0,
    val name: String,
    val amountCents: Long,
    val type: TransactionType,
    val categoryId: Long,
    val accountId: Long? = null,
    val ledgerId: Long = 1L,
    val channel: PaymentChannel = PaymentChannel.MANUAL,
    val frequency: RecurrenceFrequency = RecurrenceFrequency.MONTHLY,
    val dayOfPeriod: Int = 1,
    val nextRunEpochDay: Long,
    val note: String = "",
    val enabled: Boolean = true
)

data class CategoryBudget(
    val id: Long = 0,
    val categoryId: Long,
    val ledgerId: Long = 1L,
    val monthlyLimitCents: Long
)

data class TransactionFilter(
    val query: String = "",
    val ledgerId: Long? = null,
    val channel: PaymentChannel? = null,
    val type: TransactionType? = null,
    val accountId: Long? = null,
    val reimbursement: ReimbursementStatus? = null,
    val tag: String? = null
)

data class ImportResult(
    val sourceFormat: String,
    val totalRows: Int,
    val importedCount: Int,
    val skippedDuplicates: Int,
    val failedRows: Int
)

data class DaySummary(
    val year: Int,
    val month: Int,
    val day: Int,
    val expenseCents: Long,
    val incomeCents: Long,
    val count: Int
)

data class RawPaymentEvent(
    val source: CaptureSource,
    val packageName: String? = null,
    val sender: String? = null,
    val title: String = "",
    val content: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

data class ParsedBill(
    val amountCents: Long,
    val type: TransactionType,
    val channel: PaymentChannel,
    val merchant: String,
    val accountName: String,
    val cardLast4: String? = null,
    val balanceCents: Long? = null,
    val rawText: String,
    val source: CaptureSource,
    val timestamp: Long,
    val confidence: Float = 1.0f,
    val note: String = ""
)

data class Category(
    val id: Long = 0,
    val name: String,
    val iconName: String,
    val colorHex: Long,
    val type: TransactionType,
    val sortOrder: Int = 0,
    val isBuiltIn: Boolean = true
)

data class ClassificationRule(
    val id: Long = 0,
    val keyword: String,
    val matchType: RuleMatchType = RuleMatchType.CONTAINS,
    val categoryId: Long,
    val channelFilter: PaymentChannel? = null,
    val priority: Int = 100,
    val enabled: Boolean = true
)

data class Transaction(
    val id: Long = 0,
    val amountCents: Long,
    val type: TransactionType,
    val categoryId: Long,
    val categoryName: String = "",
    val categoryColorHex: Long = 0xFF607D8B,
    val categoryIcon: String = "category",
    val merchant: String,
    val channel: PaymentChannel,
    val source: CaptureSource,
    val accountName: String,
    val cardLast4: String? = null,
    val rawText: String = "",
    val note: String = "",
    val timestamp: Long,
    val isConfirmed: Boolean = true,
    val fingerprint: String = "",
    val ledgerId: Long = 1L,
    val accountId: Long? = null,
    val toAccountId: Long? = null,
    val tags: List<String> = emptyList(),
    val reimbursementStatus: ReimbursementStatus = ReimbursementStatus.NONE
)

data class AppSettings(
    val autoRecordEnabled: Boolean = true,
    val listenWeChat: Boolean = true,
    val listenAlipay: Boolean = true,
    val listenBankSms: Boolean = true,
    val listenBankApp: Boolean = true,
    val listenUnionPay: Boolean = true,
    val accessibilityFallbackEnabled: Boolean = false,
    val notifyOnRecord: Boolean = true,
    val dedupWindowSeconds: Int = 90,
    val monthlyBudgetCents: Long = 500000L,
    val activeLedgerId: Long = 1L,
    val floatingConfirmEnabled: Boolean = false,
    val keepAliveForegroundEnabled: Boolean = false
)

data class CategoryStat(
    val categoryId: Long,
    val categoryName: String,
    val colorHex: Long,
    val iconName: String,
    val amountCents: Long,
    val percentage: Float,
    val count: Int
)

data class TrendPoint(
    val label: String,
    val expenseCents: Long,
    val incomeCents: Long
)

data class ChannelStat(
    val channel: PaymentChannel,
    val amountCents: Long,
    val percentage: Float,
    val count: Int
)

data class StatsSummary(
    val period: StatsPeriod,
    val totalExpenseCents: Long,
    val totalIncomeCents: Long,
    val netBalanceCents: Long,
    val dailyAverageExpenseCents: Long,
    val transactionCount: Int,
    val categoryStats: List<CategoryStat>,
    val trendPoints: List<TrendPoint>,
    val channelStats: List<ChannelStat>
)

data class ParseSimulationResult(
    val matched: Boolean,
    val filteredReason: String? = null,
    val parsedBill: ParsedBill? = null,
    val matchedCategoryId: Long? = null,
    val matchedCategoryName: String? = null,
    val matchedRuleDescription: String? = null
)
