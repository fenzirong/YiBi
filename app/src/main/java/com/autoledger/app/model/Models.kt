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

enum class AppThemeStyle(val displayName: String, val subtitle: String) {
    JADE("宣纸玉青", "温润黛青 · 东方经典"),
    INK_GOLD("墨韵鎏金", "徽墨炭黑 · 琥珀鎏金"),
    SAKURA("樱雾绯红", "淡雅樱白 · 温柔绯红"),
    INDIGO("靛蓝青花", "青瓷沉静 · 商务蓝调"),
    AMBER("琥珀暖橘", "暖杏米白 · 焦糖活力"),
    LAVENDER("暮山紫韵", "淡雾紫烟 · 雅致清透")
}

enum class ThemeMode(val displayName: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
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
    val keepAliveForegroundEnabled: Boolean = false,
    val themeStyle: AppThemeStyle = AppThemeStyle.JADE,
    val themeMode: ThemeMode = ThemeMode.SYSTEM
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

// ============================================================================
// 归物本 (Personal Belongings, Depreciation, Cost-Per-Day/Use, Warranty & Wish)
// ============================================================================

enum class ItemCategory(val displayName: String, val iconName: String, val colorHex: Long, val defaultLifespanDays: Int) {
    DIGITAL("数码电子", "devices", 0xFF1E88E5, 1095),
    APPLIANCE("家具家电", "home", 0xFF00897B, 2190),
    CLOTHING("衣物鞋包", "shopping_bag", 0xFF8E24AA, 730),
    BEAUTY("美妆护肤", "spa", 0xFFEC407A, 365),
    SPORTS("运动户外", "fitness_center", 0xFF43A047, 1095),
    BOOK_HOBBY("书籍潮玩", "school", 0xFFFB8C00, 1825),
    DAILY("日用消耗", "shopping_cart", 0xFF26A69A, 180),
    OTHER("其他物品", "category", 0xFF607D8B, 730)
}

enum class ItemStatus(val displayName: String) {
    IN_USE("服役中"),
    IDLE("闲置中"),
    RETIRED("已退役"),
    SOLD("已出二手")
}

enum class ItemCostMode(val displayName: String) {
    BY_DAY("按天摊销"),
    BY_USE("按次打卡")
}

data class OwnedItem(
    val id: Long = 0,
    val name: String,
    val brand: String = "",
    val category: ItemCategory = ItemCategory.DIGITAL,
    val status: ItemStatus = ItemStatus.IN_USE,
    val costMode: ItemCostMode = ItemCostMode.BY_DAY,
    val purchasePriceCents: Long,
    val extraCostCents: Long = 0L,
    val resalePriceCents: Long = 0L,
    val purchaseEpochDay: Long,
    val retireEpochDay: Long? = null,
    val warrantyEndEpochDay: Long? = null,
    val expiryEpochDay: Long? = null,
    val usageCount: Int = 0,
    val lastUsedEpochDay: Long? = null,
    val storageLocation: String = "",
    val tags: List<String> = emptyList(),
    val photoPath: String? = null,
    val linkedTransactionId: Long? = null,
    val note: String = ""
)

data class WishItem(
    val id: Long = 0,
    val name: String,
    val category: ItemCategory = ItemCategory.DIGITAL,
    val estimatedPriceCents: Long,
    val desireLevel: Int = 3,
    val coolingDays: Int = 7,
    val createdEpochDay: Long,
    val purchased: Boolean = false,
    val note: String = ""
)

data class ItemMetrics(
    val item: OwnedItem,
    val totalInputCents: Long,
    val netCostCents: Long,
    val serviceDays: Long,
    val dailyCostCents: Long,
    val perUseCostCents: Long,
    val estimatedValueCents: Long,
    val depreciationRatio: Float,
    val warrantyDaysLeft: Long? = null,
    val expiryDaysLeft: Long? = null
)

data class ItemCategoryStat(
    val category: ItemCategory,
    val count: Int,
    val totalValueCents: Long,
    val percentage: Float
)

data class ItemPortfolioSummary(
    val totalCount: Int = 0,
    val inUseCount: Int = 0,
    val idleCount: Int = 0,
    val retiredCount: Int = 0,
    val totalPurchaseCents: Long = 0L,
    val totalEstimatedValueCents: Long = 0L,
    val totalNetCostCents: Long = 0L,
    val totalResaleCents: Long = 0L,
    val combinedDailyCostCents: Long = 0L,
    val expiringSoonCount: Int = 0,
    val warrantySoonCount: Int = 0,
    val itemMetrics: List<ItemMetrics> = emptyList(),
    val categoryStats: List<ItemCategoryStat> = emptyList()
)
