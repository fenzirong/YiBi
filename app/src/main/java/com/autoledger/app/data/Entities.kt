package com.autoledger.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType

/**
 * Room persistence layer (YiBi / 一笔).
 *
 * Storage conventions mirror [com.autoledger.app.model]:
 *  - money stays `Long` **cents** (never floating point)
 *  - time stays epoch **milliseconds** `Long`; `nextRunEpochDay` is epoch **days** (`LocalDate.toEpochDay`)
 *  - colours stay `Long` ARGB (`0xFFRRGGBB`)
 *  - enums are persisted by `name()` through [Converters]
 *  - free-form tag lists are persisted as a single comma-separated `tagsCsv` TEXT column
 *
 * Entities are storage-only. Domain objects are produced by the `toDomain()` / `toEntity()`
 * mappers at the bottom of this file, which never touch Android or Room APIs.
 */

// ---------------------------------------------------------------------------------------------
// Entities
// ---------------------------------------------------------------------------------------------

/**
 * One ledger row.
 *
 * Indexes: `timestamp` backs the newest-first list and the statistics range scans, `categoryId`
 * backs the per-category aggregation / delete-category check, `channel` backs the channel
 * breakdown chart, `ledgerId` backs the "one book at a time" filter, `accountId` backs the
 * per-account drill-down.
 *
 * Category display fields are *not* stored here — [LedgerRepository] joins them in from
 * [CategoryEntity] so a category rename or re-colour propagates to history instantly.
 *
 * `reimbursementStatus` is a plain `String` (the enum's `name()`) rather than a converted enum so
 * [TransactionDao.markReimbursed] can update it with a single `UPDATE … WHERE id = ?` without
 * reading the row back first.
 */
@Entity(
    tableName = "transactions",
    indices = [
        Index(value = ["timestamp"]),
        Index(value = ["categoryId"]),
        Index(value = ["channel"]),
        Index(value = ["ledgerId"]),
        Index(value = ["accountId"])
    ]
)
data class TransactionEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "amountCents")
    val amountCents: Long,
    @ColumnInfo(name = "type")
    val type: TransactionType,
    @ColumnInfo(name = "categoryId")
    val categoryId: Long,
    @ColumnInfo(name = "merchant")
    val merchant: String,
    @ColumnInfo(name = "channel")
    val channel: PaymentChannel,
    @ColumnInfo(name = "source")
    val source: CaptureSource,
    @ColumnInfo(name = "accountName")
    val accountName: String,
    @ColumnInfo(name = "cardLast4")
    val cardLast4: String? = null,
    @ColumnInfo(name = "rawText")
    val rawText: String = "",
    @ColumnInfo(name = "note")
    val note: String = "",
    @ColumnInfo(name = "timestamp")
    val timestamp: Long,
    @ColumnInfo(name = "isConfirmed")
    val isConfirmed: Boolean = true,
    @ColumnInfo(name = "fingerprint")
    val fingerprint: String = "",
    /** Which [LedgerBookEntity] this row belongs to. Never `null`: every row lives in a book. */
    @ColumnInfo(name = "ledgerId")
    val ledgerId: Long = 1L,
    /** Source account (the payer for EXPENSE, the payee for INCOME, the "from" side of a TRANSFER). */
    @ColumnInfo(name = "accountId")
    val accountId: Long? = null,
    /** Destination account; only meaningful for [TransactionType.TRANSFER]. */
    @ColumnInfo(name = "toAccountId")
    val toAccountId: Long? = null,
    /** `tags` serialised as `a,b,c`; see [Transaction.tags]. */
    @ColumnInfo(name = "tagsCsv")
    val tagsCsv: String = "",
    @ColumnInfo(name = "reimbursementStatus")
    val reimbursementStatus: String = ReimbursementStatus.NONE.name
)

/**
 * One spending / income / transfer category.
 *
 * `id` is `autoGenerate = true` so user-created categories get fresh ids, while the seventeen
 * built-ins are inserted with their explicit ids 1..17 (SQLite honours an explicit rowid even on
 * an autoincrement column), which keeps [DefaultCategories] and the database in lock-step.
 */
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "iconName")
    val iconName: String,
    @ColumnInfo(name = "colorHex")
    val colorHex: Long,
    @ColumnInfo(name = "type")
    val type: TransactionType,
    @ColumnInfo(name = "sortOrder")
    val sortOrder: Int = 0,
    @ColumnInfo(name = "isBuiltIn")
    val isBuiltIn: Boolean = true
)

/**
 * Keyword -> category mapping used by the classifier.
 *
 * `channelFilter` is nullable on purpose: `NULL` means "applies to every payment channel".
 */
@Entity(tableName = "classification_rules")
data class ClassificationRuleEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "keyword")
    val keyword: String,
    @ColumnInfo(name = "matchType")
    val matchType: RuleMatchType = RuleMatchType.CONTAINS,
    @ColumnInfo(name = "categoryId")
    val categoryId: Long,
    @ColumnInfo(name = "channelFilter")
    val channelFilter: PaymentChannel? = null,
    @ColumnInfo(name = "priority")
    val priority: Int = 100,
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true
)

/**
 * One wallet / bank card / credit line.
 *
 * `balanceCents` is the running balance the capture pipeline keeps in sync with every transaction
 * ([LedgerRepository] does the arithmetic). For a liability account ([AccountType.isLiability]) the
 * number is the outstanding **debt**, so a spend raises it and a repayment lowers it.
 *
 * `creditLimitCents` is only meaningful for liabilities; `0` means "no limit recorded".
 */
@Entity(
    tableName = "accounts",
    indices = [Index(value = ["type"]), Index(value = ["sortOrder"])]
)
data class AccountEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "type")
    val type: AccountType,
    @ColumnInfo(name = "balanceCents")
    val balanceCents: Long = 0L,
    @ColumnInfo(name = "creditLimitCents")
    val creditLimitCents: Long = 0L,
    @ColumnInfo(name = "cardLast4")
    val cardLast4: String? = null,
    @ColumnInfo(name = "colorHex")
    val colorHex: Long = 0xFF00897B,
    @ColumnInfo(name = "includeInNetWorth")
    val includeInNetWorth: Boolean = true,
    @ColumnInfo(name = "sortOrder")
    val sortOrder: Int = 0
)

/**
 * One ledger book ("日常账本", "旅行专项", …).
 *
 * `isDefault` marks the book new rows fall into when no active ledger is selected; the database
 * does not enforce "exactly one default", [DefaultAccountsAndLedgers] ships the invariant.
 */
@Entity(tableName = "ledgers")
data class LedgerBookEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "description")
    val description: String = "",
    @ColumnInfo(name = "iconName")
    val iconName: String = "menu_book",
    @ColumnInfo(name = "colorHex")
    val colorHex: Long = 0xFF00897B,
    @ColumnInfo(name = "isDefault")
    val isDefault: Boolean = false
)

/**
 * A recurring rule the UI materialises into a real transaction on its due date.
 *
 * `nextRunEpochDay` is an epoch **day** (`LocalDate.of(...).toEpochDay()`), not millis: a monthly
 * template fires on a calendar day, and storing days avoids any DST / timezone ambiguity.
 */
@Entity(
    tableName = "recurring_templates",
    indices = [Index(value = ["nextRunEpochDay"]), Index(value = ["ledgerId"])]
)
data class RecurringTemplateEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "amountCents")
    val amountCents: Long,
    @ColumnInfo(name = "type")
    val type: TransactionType,
    @ColumnInfo(name = "categoryId")
    val categoryId: Long,
    @ColumnInfo(name = "accountId")
    val accountId: Long? = null,
    @ColumnInfo(name = "ledgerId")
    val ledgerId: Long = 1L,
    @ColumnInfo(name = "channel")
    val channel: PaymentChannel = PaymentChannel.MANUAL,
    @ColumnInfo(name = "frequency")
    val frequency: RecurrenceFrequency = RecurrenceFrequency.MONTHLY,
    /** Day of month (1..31) or day of week (1..7, Monday = 1), depending on [frequency]. */
    @ColumnInfo(name = "dayOfPeriod")
    val dayOfPeriod: Int = 1,
    @ColumnInfo(name = "nextRunEpochDay")
    val nextRunEpochDay: Long,
    @ColumnInfo(name = "note")
    val note: String = "",
    @ColumnInfo(name = "enabled")
    val enabled: Boolean = true
)

/**
 * Per-category monthly spending cap inside one ledger book.
 *
 * `(categoryId, ledgerId)` is UNIQUE so [CategoryBudgetDao.upsert] can `REPLACE` on conflict —
 * one budget per category per book, which is exactly what the progress bar in the UI assumes.
 */
@Entity(
    tableName = "category_budgets",
    indices = [Index(value = ["categoryId", "ledgerId"], unique = true)]
)
data class CategoryBudgetEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,
    @ColumnInfo(name = "categoryId")
    val categoryId: Long,
    @ColumnInfo(name = "ledgerId")
    val ledgerId: Long = 1L,
    @ColumnInfo(name = "monthlyLimitCents")
    val monthlyLimitCents: Long
)

// ---------------------------------------------------------------------------------------------
// Type converters
// ---------------------------------------------------------------------------------------------

/**
 * Enum <-> TEXT converters.
 *
 * Declared explicitly (rather than relying on Room's built-in enum adapter) so an unknown /
 * corrupted value degrades to a sane default instead of throwing while a list is being read.
 * Nullable variants are required for [ClassificationRuleEntity.channelFilter].
 */
class Converters {

    @TypeConverter
    fun fromTransactionType(value: TransactionType?): String? = value?.name

    @TypeConverter
    fun toTransactionType(value: String?): TransactionType? = when (value) {
        null -> null
        TransactionType.EXPENSE.name -> TransactionType.EXPENSE
        TransactionType.INCOME.name -> TransactionType.INCOME
        TransactionType.TRANSFER.name -> TransactionType.TRANSFER
        else -> TransactionType.EXPENSE
    }

    @TypeConverter
    fun fromPaymentChannel(value: PaymentChannel?): String? = value?.name

    @TypeConverter
    fun toPaymentChannel(value: String?): PaymentChannel? = when (value) {
        null -> null
        PaymentChannel.WECHAT.name -> PaymentChannel.WECHAT
        PaymentChannel.ALIPAY.name -> PaymentChannel.ALIPAY
        PaymentChannel.BANK_CARD.name -> PaymentChannel.BANK_CARD
        PaymentChannel.UNIONPAY.name -> PaymentChannel.UNIONPAY
        PaymentChannel.OTHER_APP.name -> PaymentChannel.OTHER_APP
        PaymentChannel.MANUAL.name -> PaymentChannel.MANUAL
        else -> PaymentChannel.OTHER_APP
    }

    @TypeConverter
    fun fromCaptureSource(value: CaptureSource?): String? = value?.name

    @TypeConverter
    fun toCaptureSource(value: String?): CaptureSource? = when (value) {
        null -> null
        CaptureSource.NOTIFICATION.name -> CaptureSource.NOTIFICATION
        CaptureSource.SMS.name -> CaptureSource.SMS
        CaptureSource.ACCESSIBILITY.name -> CaptureSource.ACCESSIBILITY
        CaptureSource.MANUAL.name -> CaptureSource.MANUAL
        CaptureSource.SIMULATOR.name -> CaptureSource.SIMULATOR
        CaptureSource.CSV_IMPORT.name -> CaptureSource.CSV_IMPORT
        CaptureSource.RECURRING.name -> CaptureSource.RECURRING
        else -> CaptureSource.MANUAL
    }

    @TypeConverter
    fun fromRuleMatchType(value: RuleMatchType?): String? = value?.name

    @TypeConverter
    fun toRuleMatchType(value: String?): RuleMatchType? = when (value) {
        null -> null
        RuleMatchType.CONTAINS.name -> RuleMatchType.CONTAINS
        RuleMatchType.REGEX.name -> RuleMatchType.REGEX
        RuleMatchType.EXACT.name -> RuleMatchType.EXACT
        else -> RuleMatchType.CONTAINS
    }

    @TypeConverter
    fun fromAccountType(value: AccountType?): String? = value?.name

    @TypeConverter
    fun toAccountType(value: String?): AccountType? = when (value) {
        null -> null
        AccountType.WECHAT.name -> AccountType.WECHAT
        AccountType.ALIPAY.name -> AccountType.ALIPAY
        AccountType.DEBIT_CARD.name -> AccountType.DEBIT_CARD
        AccountType.CASH.name -> AccountType.CASH
        AccountType.CREDIT_CARD.name -> AccountType.CREDIT_CARD
        AccountType.HUABEI.name -> AccountType.HUABEI
        AccountType.INVESTMENT.name -> AccountType.INVESTMENT
        AccountType.OTHER.name -> AccountType.OTHER
        else -> AccountType.OTHER
    }

    @TypeConverter
    fun fromRecurrenceFrequency(value: RecurrenceFrequency?): String? = value?.name

    @TypeConverter
    fun toRecurrenceFrequency(value: String?): RecurrenceFrequency? = when (value) {
        null -> null
        RecurrenceFrequency.DAILY.name -> RecurrenceFrequency.DAILY
        RecurrenceFrequency.WEEKLY.name -> RecurrenceFrequency.WEEKLY
        RecurrenceFrequency.MONTHLY.name -> RecurrenceFrequency.MONTHLY
        RecurrenceFrequency.YEARLY.name -> RecurrenceFrequency.YEARLY
        else -> RecurrenceFrequency.MONTHLY
    }
}

// ---------------------------------------------------------------------------------------------
// Mappers
// ---------------------------------------------------------------------------------------------

/**
 * Entity -> domain.
 *
 * The three denormalised category fields are taken from [category] when the repository supplies
 * one; otherwise the [Transaction] defaults are used and [LedgerRepository] fills them later.
 */
fun TransactionEntity.toDomain(category: Category? = null): Transaction = Transaction(
    id = id,
    amountCents = amountCents,
    type = type,
    categoryId = categoryId,
    categoryName = category?.name ?: "",
    categoryColorHex = category?.colorHex ?: DEFAULT_CATEGORY_COLOR,
    categoryIcon = category?.iconName ?: DEFAULT_CATEGORY_ICON,
    merchant = merchant,
    channel = channel,
    source = source,
    accountName = accountName,
    cardLast4 = cardLast4,
    rawText = rawText,
    note = note,
    timestamp = timestamp,
    isConfirmed = isConfirmed,
    fingerprint = fingerprint,
    ledgerId = ledgerId,
    accountId = accountId,
    toAccountId = toAccountId,
    tags = tagsCsv.toTagList(),
    reimbursementStatus = reimbursementStatus.toReimbursementStatus()
)

/** Domain -> entity. A [Transaction.id] of `0` asks Room to generate a fresh primary key. */
fun Transaction.toEntity(): TransactionEntity = TransactionEntity(
    id = id,
    amountCents = amountCents,
    type = type,
    categoryId = categoryId,
    merchant = merchant,
    channel = channel,
    source = source,
    accountName = accountName,
    cardLast4 = cardLast4,
    rawText = rawText,
    note = note,
    timestamp = timestamp,
    isConfirmed = isConfirmed,
    fingerprint = fingerprint,
    ledgerId = ledgerId,
    accountId = accountId,
    toAccountId = toAccountId,
    tagsCsv = tags.toTagsCsv(),
    reimbursementStatus = reimbursementStatus.name
)

/** Entity -> domain. */
fun CategoryEntity.toDomain(): Category = Category(
    id = id,
    name = name,
    iconName = iconName,
    colorHex = colorHex,
    type = type,
    sortOrder = sortOrder,
    isBuiltIn = isBuiltIn
)

/** Domain -> entity. */
fun Category.toEntity(): CategoryEntity = CategoryEntity(
    id = id,
    name = name,
    iconName = iconName,
    colorHex = colorHex,
    type = type,
    sortOrder = sortOrder,
    isBuiltIn = isBuiltIn
)

/** Entity -> domain. */
fun ClassificationRuleEntity.toDomain(): ClassificationRule = ClassificationRule(
    id = id,
    keyword = keyword,
    matchType = matchType,
    categoryId = categoryId,
    channelFilter = channelFilter,
    priority = priority,
    enabled = enabled
)

/** Domain -> entity. */
fun ClassificationRule.toEntity(): ClassificationRuleEntity = ClassificationRuleEntity(
    id = id,
    keyword = keyword,
    matchType = matchType,
    categoryId = categoryId,
    channelFilter = channelFilter,
    priority = priority,
    enabled = enabled
)

/** Entity -> domain. */
fun AccountEntity.toDomain(): Account = Account(
    id = id,
    name = name,
    type = type,
    balanceCents = balanceCents,
    creditLimitCents = creditLimitCents,
    cardLast4 = cardLast4,
    colorHex = colorHex,
    includeInNetWorth = includeInNetWorth,
    sortOrder = sortOrder
)

/** Domain -> entity. */
fun Account.toEntity(): AccountEntity = AccountEntity(
    id = id,
    name = name,
    type = type,
    balanceCents = balanceCents,
    creditLimitCents = creditLimitCents,
    cardLast4 = cardLast4,
    colorHex = colorHex,
    includeInNetWorth = includeInNetWorth,
    sortOrder = sortOrder
)

/** Entity -> domain. */
fun LedgerBookEntity.toDomain(): LedgerBook = LedgerBook(
    id = id,
    name = name,
    description = description,
    iconName = iconName,
    colorHex = colorHex,
    isDefault = isDefault
)

/** Domain -> entity. */
fun LedgerBook.toEntity(): LedgerBookEntity = LedgerBookEntity(
    id = id,
    name = name,
    description = description,
    iconName = iconName,
    colorHex = colorHex,
    isDefault = isDefault
)

/** Entity -> domain. */
fun RecurringTemplateEntity.toDomain(): RecurringTemplate = RecurringTemplate(
    id = id,
    name = name,
    amountCents = amountCents,
    type = type,
    categoryId = categoryId,
    accountId = accountId,
    ledgerId = ledgerId,
    channel = channel,
    frequency = frequency,
    dayOfPeriod = dayOfPeriod,
    nextRunEpochDay = nextRunEpochDay,
    note = note,
    enabled = enabled
)

/** Domain -> entity. */
fun RecurringTemplate.toEntity(): RecurringTemplateEntity = RecurringTemplateEntity(
    id = id,
    name = name,
    amountCents = amountCents,
    type = type,
    categoryId = categoryId,
    accountId = accountId,
    ledgerId = ledgerId,
    channel = channel,
    frequency = frequency,
    dayOfPeriod = dayOfPeriod,
    nextRunEpochDay = nextRunEpochDay,
    note = note,
    enabled = enabled
)

/** Entity -> domain. */
fun CategoryBudgetEntity.toDomain(): CategoryBudget = CategoryBudget(
    id = id,
    categoryId = categoryId,
    ledgerId = ledgerId,
    monthlyLimitCents = monthlyLimitCents
)

/** Domain -> entity. */
fun CategoryBudget.toEntity(): CategoryBudgetEntity = CategoryBudgetEntity(
    id = id,
    categoryId = categoryId,
    ledgerId = ledgerId,
    monthlyLimitCents = monthlyLimitCents
)

// ---------------------------------------------------------------------------------------------
// Column helpers
// ---------------------------------------------------------------------------------------------

/**
 * `tags` -> `tagsCsv`.
 *
 * Blank entries are dropped and duplicates collapsed, so `["工作", "", "工作"]` stores as `工作`
 * instead of drifting into a separator-heavy string the UI would then render as empty chips.
 */
private fun List<String>.toTagsCsv(): String = asSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .joinToString(TAG_SEPARATOR)

/** `tagsCsv` -> `tags`; an empty column yields an empty list, never `[""]`. */
private fun String.toTagList(): List<String> = split(TAG_SEPARATOR)
    .asSequence()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .toList()

/** Unknown / legacy values degrade to [ReimbursementStatus.NONE] rather than throwing. */
private fun String.toReimbursementStatus(): ReimbursementStatus = when (this) {
    ReimbursementStatus.PENDING.name -> ReimbursementStatus.PENDING
    ReimbursementStatus.REIMBURSED.name -> ReimbursementStatus.REIMBURSED
    else -> ReimbursementStatus.NONE
}

/** Matches `Transaction.categoryColorHex`'s default so an unjoined row still renders sensibly. */
private const val DEFAULT_CATEGORY_COLOR: Long = 0xFF607D8B

/** Matches `Transaction.categoryIcon`'s default. */
private const val DEFAULT_CATEGORY_ICON: String = "category"

/** Separator used by [TransactionEntity.tagsCsv]; a comma cannot appear inside a stored tag. */
private const val TAG_SEPARATOR: String = ","
