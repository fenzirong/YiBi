package com.autoledger.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.autoledger.app.model.Account
import com.autoledger.app.model.Category
import com.autoledger.app.model.LedgerBook

/**
 * The single Room database of YiBi (一笔).
 *
 * Nine tables, all storage-only: [TransactionEntity], [CategoryEntity],
 * [ClassificationRuleEntity], [AccountEntity], [LedgerBookEntity],
 * [RecurringTemplateEntity], [CategoryBudgetEntity], [OwnedItemEntity] and [WishItemEntity] —
 * the `entities` list below is the authoritative set. Enum columns go through [Converters], so they
 * land in SQLite as their `name()` TEXT and a corrupted value degrades to a sane default instead of
 * throwing mid-read.
 *
 * **Schema history**
 *  - `1` — transactions / categories / classification_rules
 *  - `2` — adds `accounts`, `ledgers`, `recurring_templates`, `category_budgets` and the
 *    `ledgerId` / `accountId` / `toAccountId` / `tagsCsv` / `reimbursementStatus` columns on
 *    `transactions`
 *  - `3` — adds `owned_items` and `wish_items` (归物本). Written as an explicit, **non-destructive**
 *    [MIGRATION_2_3]: v1.4.x is in users' hands with real ledgers in it, so rebuilding the file
 *    here would silently throw away every record they ever captured. The migration only creates
 *    the two new tables and never touches an existing row.
 *
 * `1 -> 2` still ships [RoomDatabase.Builder.fallbackToDestructiveMigration] (v1 only ever existed
 * on development devices, so rebuilding that file is cheaper and far less error-prone than
 * hand-writing the `ALTER TABLE` set), but `2 -> 3` is an explicit migration and therefore wins over
 * the destructive fallback. Every seeded row is restored immediately by the `onCreate` callback
 * below, so a rebuilt database still opens on a usable app.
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
        CategoryBudgetEntity::class,
        OwnedItemEntity::class,
        WishItemEntity::class
    ],
    version = 3,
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

    abstract fun ownedItemDao(): OwnedItemDao

    abstract fun wishItemDao(): WishItemDao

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
         * `2 -> 3`：归物本的两张新表。
         *
         * **为什么必须手写而不是交给 `fallbackToDestructiveMigration`**：v1.4.x 已经在用户手机上
         * 跑着，库里有真实的账本、账户和截图导入的账单。破坏性回退会在升级那一刻把整个
         * `autoledger.db` 删掉重建 —— 用户看到的是「更新后所有账目都不见了」。这里只做
         * `CREATE TABLE IF NOT EXISTS`，一行旧数据都不动，因此升级是无损的。
         *
         * DDL 与 `@Entity` 字段一一对应，**类型和 NOT NULL 都必须逐字对齐**，否则 Room 打开库时的
         * schema 校验会抛 `IllegalStateException: Migration didn't properly handle …`：
         *  - `Long` -> `INTEGER NOT NULL`，`Long?` -> 可空 `INTEGER`
         *  - `Int` -> `INTEGER NOT NULL`，`Boolean` -> `INTEGER NOT NULL`（Room 用 1 / 0）
         *  - `String` -> `TEXT NOT NULL`，`String?` -> 可空 `TEXT`
         *  - 枚举（`category` / `status` / `costMode`）经 [Converters] 落成 `TEXT NOT NULL`
         *  - `id` 是 `INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL`（`autoGenerate = true`）
         *
         * `IF NOT EXISTS` 让这次迁移可以安全地重跑：某些设备上 `onCreate` 与迁移可能被重复触发，
         * 有了它就不会因为「表已存在」而中止整个升级流程。
         */
        @JvmField
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {

            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(CREATE_OWNED_ITEMS_SQL)
                db.execSQL(CREATE_WISH_ITEMS_SQL)
            }
        }

        /** 与 [OwnedItemEntity] 逐列对齐；见 [MIGRATION_2_3]。 */
        private const val CREATE_OWNED_ITEMS_SQL: String =
            "CREATE TABLE IF NOT EXISTS `owned_items` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`brand` TEXT NOT NULL, " +
                "`category` TEXT NOT NULL, " +
                "`status` TEXT NOT NULL, " +
                "`costMode` TEXT NOT NULL, " +
                "`purchasePriceCents` INTEGER NOT NULL, " +
                "`extraCostCents` INTEGER NOT NULL, " +
                "`resalePriceCents` INTEGER NOT NULL, " +
                "`purchaseEpochDay` INTEGER NOT NULL, " +
                "`retireEpochDay` INTEGER, " +
                "`warrantyEndEpochDay` INTEGER, " +
                "`expiryEpochDay` INTEGER, " +
                "`usageCount` INTEGER NOT NULL, " +
                "`lastUsedEpochDay` INTEGER, " +
                "`storageLocation` TEXT NOT NULL, " +
                "`tagsCsv` TEXT NOT NULL, " +
                "`photoPath` TEXT, " +
                "`linkedTransactionId` INTEGER, " +
                "`note` TEXT NOT NULL" +
                ")"

        /** 与 [WishItemEntity] 逐列对齐；见 [MIGRATION_2_3]。 */
        private const val CREATE_WISH_ITEMS_SQL: String =
            "CREATE TABLE IF NOT EXISTS `wish_items` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, " +
                "`category` TEXT NOT NULL, " +
                "`estimatedPriceCents` INTEGER NOT NULL, " +
                "`desireLevel` INTEGER NOT NULL, " +
                "`coolingDays` INTEGER NOT NULL, " +
                "`createdEpochDay` INTEGER NOT NULL, " +
                "`purchased` INTEGER NOT NULL, " +
                "`note` TEXT NOT NULL" +
                ")"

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

        /**
         * `2 -> 3` 走 [MIGRATION_2_3]（无损）；`fallbackToDestructiveMigration` 只兜住
         * 没有迁移路径的历史版本（`1 -> 2`），一旦某条路径有显式迁移，Room 优先用它。
         */
        private fun build(context: Context): AutoLedgerDatabase =
            Room.databaseBuilder(context, AutoLedgerDatabase::class.java, DATABASE_NAME)
                .addMigrations(MIGRATION_2_3)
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
