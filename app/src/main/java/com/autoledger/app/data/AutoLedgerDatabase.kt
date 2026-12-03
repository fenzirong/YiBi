package com.autoledger.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.autoledger.app.model.Account
import com.autoledger.app.model.Category
import com.autoledger.app.model.LedgerBook

/**
 * The single Room database of YiBi (一笔).
 *
 * Seven tables, all storage-only: [TransactionEntity], [CategoryEntity],
 * [ClassificationRuleEntity], [AccountEntity], [LedgerBookEntity],
 * [RecurringTemplateEntity] and [CategoryBudgetEntity] — the `entities` list below is the
 * authoritative set. Enum columns go through [Converters], so they land in SQLite as their
 * `name()` TEXT and a corrupted value degrades to a sane default instead of throwing mid-read.
 *
 * **Schema history**
 *  - `1` — transactions / categories / classification_rules
 *  - `2` — adds `accounts`, `ledgers`, `recurring_templates`, `category_budgets` and the
 *    `ledgerId` / `accountId` / `toAccountId` / `tagsCsv` / `reimbursementStatus` columns on
 *    `transactions`
 *
 * Bumping to `2` ships [RoomDatabase.Builder.fallbackToDestructiveMigration]: v1 only ever existed
 * on development devices, so rebuilding the file is cheaper (and far less error-prone) than
 * hand-writing the `ALTER TABLE` set. Every seeded row is restored immediately by the `onCreate`
 * callback below, so a rebuilt database still opens on a usable app.
 *
 * The built-in rows — [DefaultCategories.builtInCategories],
 * [DefaultAccountsAndLedgers.builtInLedgers], [DefaultAccountsAndLedgers.builtInAccounts] — are
 * written by `onCreate`, before the first query can observe an empty table.
 * [LedgerRepository.ensureSeeded] re-runs the same rows idempotently, so a table that was wiped
 * later (debug clear, partial restore) heals itself on the next launch.
 */
@Database(
    entities = [
        TransactionEntity::class,
        CategoryEntity::class,
        ClassificationRuleEntity::class,
        AccountEntity::class,
        LedgerBookEntity::class,
        RecurringTemplateEntity::class,
        CategoryBudgetEntity::class
    ],
    version = 2,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AutoLedgerDatabase : RoomDatabase() {

    abstract fun transactionDao(): TransactionDao

    abstract fun categoryDao(): CategoryDao

    abstract fun ruleDao(): RuleDao

    abstract fun accountDao(): AccountDao

    abstract fun ledgerDao(): LedgerBookDao

    abstract fun recurringTemplateDao(): RecurringTemplateDao

    abstract fun categoryBudgetDao(): CategoryBudgetDao

    companion object {

        /** File name inside `/data/data/com.autoledger.app/databases/`. */
        private const val DATABASE_NAME: String = "autoledger.db"

        /**
         * Explicit ids are written so the `Default*` objects and the tables stay in lock-step;
         * `OR IGNORE` keeps the callback safe even if Room ever re-delivers `onCreate` on a restored
         * file.
         */
        private const val INSERT_CATEGORY_SQL: String =
            "INSERT OR IGNORE INTO categories " +
                "(id, name, iconName, colorHex, type, sortOrder, isBuiltIn) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)"

        private const val INSERT_LEDGER_SQL: String =
            "INSERT OR IGNORE INTO ledgers " +
                "(id, name, description, iconName, colorHex, isDefault) " +
                "VALUES (?, ?, ?, ?, ?, ?)"

        private const val INSERT_ACCOUNT_SQL: String =
            "INSERT OR IGNORE INTO accounts " +
                "(id, name, type, balanceCents, creditLimitCents, cardLast4, colorHex, " +
                "includeInNetWorth, sortOrder) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)"

        @Volatile
        private var instance: AutoLedgerDatabase? = null

        /**
         * Process-wide singleton.
         *
         * Cheap to call: [Room.databaseBuilder] only parses configuration here, the file is not opened
         * until the first query runs, so this is safe from `Application.onCreate`.
         */
        fun create(context: Context): AutoLedgerDatabase =
            instance ?: synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }

        private fun build(context: Context): AutoLedgerDatabase =
            Room.databaseBuilder(context, AutoLedgerDatabase::class.java, DATABASE_NAME)
                .addCallback(SeedCallback)
                .fallbackToDestructiveMigration()
                .build()

        /** Writes the built-in category / ledger / account rows as soon as Room has the schema. */
        private object SeedCallback : RoomDatabase.Callback() {

            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                DefaultCategories.builtInCategories.forEach { category ->
                    db.execSQL(INSERT_CATEGORY_SQL, category.toSeedBindArgs())
                }
                DefaultAccountsAndLedgers.builtInLedgers.forEach { ledger ->
                    db.execSQL(INSERT_LEDGER_SQL, ledger.toSeedBindArgs())
                }
                DefaultAccountsAndLedgers.builtInAccounts.forEach { account ->
                    db.execSQL(INSERT_ACCOUNT_SQL, account.toSeedBindArgs())
                }
            }
        }
    }
}

/**
 * Bind arguments for the category seed statement, in column order.
 *
 * `colorHex` is a `Long` ARGB value such as `0xFFFF7043`; SQLite stores it as a signed 64-bit integer,
 * which round-trips back into the same `Long`. `type` is the enum's `name()` TEXT and `isBuiltIn` is
 * Room's `1` / `0` boolean encoding.
 */
private fun Category.toSeedBindArgs(): Array<Any?> = arrayOf<Any?>(
    id,
    name,
    iconName,
    colorHex,
    type.name,
    sortOrder,
    if (isBuiltIn) 1 else 0
)

/** Bind arguments for the ledger seed statement; `isDefault` uses Room's `1` / `0` encoding. */
private fun LedgerBook.toSeedBindArgs(): Array<Any?> = arrayOf<Any?>(
    id,
    name,
    description,
    iconName,
    colorHex,
    if (isDefault) 1 else 0
)

/**
 * Bind arguments for the account seed statement.
 *
 * `balanceCents` seeds as `0`: balances are rebuilt from real transactions by
 * [LedgerRepository], so hard-coding a starting balance here would be silently double-counted.
 * `type` is the enum's `name()` TEXT (`"HUABEI"`, `"DEBIT_CARD"`, …).
 */
private fun Account.toSeedBindArgs(): Array<Any?> = arrayOf<Any?>(
    id,
    name,
    type.name,
    balanceCents,
    creditLimitCents,
    cardLast4,
    colorHex,
    if (includeInNetWorth) 1 else 0,
    sortOrder
)
