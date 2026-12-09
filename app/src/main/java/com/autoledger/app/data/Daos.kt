package com.autoledger.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Room DAOs for YiBi (一笔).
 *
 * These interfaces are deliberately thin: they speak `*Entity` types only, and [LedgerRepository]
 * is the single place that converts them to the domain types in
 * [com.autoledger.app.model]. Nothing here joins the category table — the repository decorates
 * rows so a category rename / re-colour shows up in history immediately.
 *
 * Ordering is part of the contract of each query: the UI renders whatever order the DAO returns.
 *  - transactions: newest first (`timestamp DESC`, `id DESC` breaks ties deterministically)
 *  - categories:   `sortOrder ASC`, then `id ASC`
 *  - rules:        `priority DESC`, then `id ASC` (highest priority wins)
 *  - accounts:     `sortOrder ASC`, then `id ASC`
 *  - ledgers:      `id ASC` (insertion order; the built-ins stay 1, 2)
 *  - templates:    `nextRunEpochDay ASC` (the soonest due first), then `id ASC`
 *  - owned items:  status priority (`IN_USE` -> `IDLE` -> `RETIRED` -> `SOLD`), then `purchaseEpochDay DESC`
 *  - wish items:   `purchased ASC`, then `desireLevel DESC`, then `createdEpochDay DESC`
 *
 * Seeding inserts use `OR IGNORE` (`OnConflictStrategy.IGNORE`) so re-running
 * [LedgerRepository.ensureSeeded] is idempotent; user-facing inserts use the plain strategy so a
 * duplicate id fails loudly instead of silently vanishing.
 */

// ---------------------------------------------------------------------------------------------
// Transactions
// ---------------------------------------------------------------------------------------------

@Dao
interface TransactionDao {

    /** Every ledger row, newest first. Re-emits on any insert / update / delete. */
    @Query("SELECT * FROM transactions ORDER BY timestamp DESC, id DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    /** Rows with `start <= timestamp < end`, newest first — backs the statistics screen. */
    @Query("SELECT * FROM transactions WHERE timestamp >= :start AND timestamp < :end ORDER BY timestamp DESC, id DESC")
    fun observeInRange(start: Long, end: Long): Flow<List<TransactionEntity>>

    /** One book only, newest first — the "active ledger" filter. */
    @Query("SELECT * FROM transactions WHERE ledgerId = :ledgerId ORDER BY timestamp DESC, id DESC")
    fun observeForLedger(ledgerId: Long): Flow<List<TransactionEntity>>

    /**
     * Rows at or after [sinceMillis], newest first.
     *
     * Used by the dedup lookup, so it stays `suspend` (one-shot) instead of a `Flow`: the capture
     * pipeline needs a stable snapshot, not a stream that mutates while it is being inspected.
     */
    @Query("SELECT * FROM transactions WHERE timestamp >= :sinceMillis ORDER BY timestamp DESC, id DESC")
    suspend fun getRecentSince(sinceMillis: Long): List<TransactionEntity>

    /**
     * Full one-shot snapshot, newest first.
     *
     * Backs the CSV export and the balance rebuild: both need a stable list rather than a stream,
     * and both may walk every row.
     */
    @Query("SELECT * FROM transactions ORDER BY timestamp DESC, id DESC")
    suspend fun getAll(): List<TransactionEntity>

    /** Single row by id, or `null` when it was already deleted — used to revert balance effects. */
    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TransactionEntity?

    /** Insert a row and return the generated primary key (`0` when Room could not assign one). */
    @Insert
    suspend fun insert(entity: TransactionEntity): Long

    /** Replace the row whose `id` matches [entity]. */
    @Update
    suspend fun update(entity: TransactionEntity)

    /**
     * Flip only the reimbursement column.
     *
     * Written as a targeted `UPDATE` (not a read-modify-write through [update]) so the quick action
     * cannot clobber a concurrent edit of the same row, and so callers do not need the full entity.
     */
    @Query("UPDATE transactions SET reimbursementStatus = :status WHERE id = :id")
    suspend fun markReimbursed(id: Long, status: String)

    /** Delete one row; a missing id is a no-op. */
    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)
}

// ---------------------------------------------------------------------------------------------
// Categories
// ---------------------------------------------------------------------------------------------

@Dao
interface CategoryDao {

    /** Categories in display order: [CategoryEntity.sortOrder], then id. */
    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    /** One-shot snapshot of every category, display order — the classifier builds a lookup table. */
    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<CategoryEntity>

    /**
     * Insert one category and return its id.
     *
     * `IGNORE` matters for seeding: the seventeen built-ins are inserted with explicit ids 1..17, and
     * re-running [LedgerRepository.ensureSeeded] after a partial wipe must not throw on an id that
     * already exists.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entity: CategoryEntity): Long

    /** Bulk insert used by the seeding paths; conflicting ids are silently skipped. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entities: List<CategoryEntity>)

    /** Delete one category. Transactions pointing at it are left alone; reads fall back. */
    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** Row count — the cheap "is the table empty / wiped?" probe used by seeding. */
    @Query("SELECT COUNT(*) FROM categories")
    suspend fun count(): Int
}

// ---------------------------------------------------------------------------------------------
// Classification rules
// ---------------------------------------------------------------------------------------------

@Dao
interface RuleDao {

    /** Every rule, highest priority first. Re-emits on any rule change. */
    @Query("SELECT * FROM classification_rules ORDER BY priority DESC, id ASC")
    fun observeAll(): Flow<List<ClassificationRuleEntity>>

    /** Enabled rules only, highest priority first — exactly what the classifier consumes. */
    @Query("SELECT * FROM classification_rules WHERE enabled = 1 ORDER BY priority DESC, id ASC")
    suspend fun getEnabled(): List<ClassificationRuleEntity>

    /** Every rule, highest priority first — the rules screen edits disabled ones too. */
    @Query("SELECT * FROM classification_rules ORDER BY priority DESC, id ASC")
    suspend fun getAll(): List<ClassificationRuleEntity>

    /** Insert a rule and return its generated id. */
    @Insert
    suspend fun insert(entity: ClassificationRuleEntity): Long

    /** Replace the rule whose `id` matches [entity] (used by the enable / disable toggle). */
    @Update
    suspend fun update(entity: ClassificationRuleEntity)

    /** Delete one rule; a missing id is a no-op. */
    @Query("DELETE FROM classification_rules WHERE id = :id")
    suspend fun deleteById(id: Long)
}

// ---------------------------------------------------------------------------------------------
// Accounts
// ---------------------------------------------------------------------------------------------

@Dao
interface AccountDao {

    /** Every account in picker order. Re-emits on insert / update / delete and on balance moves. */
    @Query("SELECT * FROM accounts ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<AccountEntity>>

    /** One-shot snapshot, picker order. */
    @Query("SELECT * FROM accounts ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<AccountEntity>

    /** One account, or `null` when it was deleted — the balance synchroniser resolves its type. */
    @Query("SELECT * FROM accounts WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): AccountEntity?

    /** Insert one account and return its generated id. */
    @Insert
    suspend fun insert(entity: AccountEntity): Long

    /** Bulk insert used by seeding; conflicting ids are silently skipped. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entities: List<AccountEntity>)

    /** Replace the account whose `id` matches [entity] (rename / re-colour / limit edits). */
    @Update
    suspend fun update(entity: AccountEntity)

    /** Delete one account; a missing id is a no-op. History rows keep their captured account name. */
    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun deleteById(id: Long)

    /**
     * Atomically move a balance by [deltaCents].
     *
     * Done in SQL (`balanceCents = balanceCents + :delta`) rather than read-modify-write so two
     * captures landing at once cannot lose an update. The sign convention lives in
     * [LedgerRepository]; this method only applies it.
     */
    @Query("UPDATE accounts SET balanceCents = balanceCents + :deltaCents WHERE id = :id")
    suspend fun adjustBalance(id: Long, deltaCents: Long)

    /** Row count — the cheap "is the table empty / wiped?" probe used by seeding. */
    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun count(): Int
}

// ---------------------------------------------------------------------------------------------
// Ledger books
// ---------------------------------------------------------------------------------------------

@Dao
interface LedgerBookDao {

    /** Every book in id order. Re-emits on insert / update / delete. */
    @Query("SELECT * FROM ledgers ORDER BY id ASC")
    fun observeAll(): Flow<List<LedgerBookEntity>>

    /** One-shot snapshot, id order — the ledger switcher and the seeding probe. */
    @Query("SELECT * FROM ledgers ORDER BY id ASC")
    suspend fun getAll(): List<LedgerBookEntity>

    /** Insert one book and return its generated id. */
    @Insert
    suspend fun insert(entity: LedgerBookEntity): Long

    /** Bulk insert used by seeding; conflicting ids are silently skipped. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entities: List<LedgerBookEntity>)

    /** Replace the book whose `id` matches [entity] (rename / re-colour edits). */
    @Update
    suspend fun update(entity: LedgerBookEntity)

    /** Delete one book; a missing id is a no-op. Rows in it keep their `ledgerId`. */
    @Query("DELETE FROM ledgers WHERE id = :id")
    suspend fun deleteById(id: Long)

    /** Row count — the cheap "is the table empty / wiped?" probe used by seeding. */
    @Query("SELECT COUNT(*) FROM ledgers")
    suspend fun count(): Int
}

// ---------------------------------------------------------------------------------------------
// Recurring templates
// ---------------------------------------------------------------------------------------------

@Dao
interface RecurringTemplateDao {

    /** Every template, soonest due first. Re-emits on insert / update / delete. */
    @Query("SELECT * FROM recurring_templates ORDER BY nextRunEpochDay ASC, id ASC")
    fun observeAll(): Flow<List<RecurringTemplateEntity>>

    /** One-shot snapshot, soonest due first. */
    @Query("SELECT * FROM recurring_templates ORDER BY nextRunEpochDay ASC, id ASC")
    suspend fun getAll(): List<RecurringTemplateEntity>

    /** Insert one template and return its generated id. */
    @Insert
    suspend fun insert(entity: RecurringTemplateEntity): Long

    /** Replace the template whose `id` matches [entity] (including `nextRunEpochDay` roll-over). */
    @Update
    suspend fun update(entity: RecurringTemplateEntity)

    /** Delete one template; a missing id is a no-op. */
    @Query("DELETE FROM recurring_templates WHERE id = :id")
    suspend fun deleteById(id: Long)
}

// ---------------------------------------------------------------------------------------------
// Category budgets
// ---------------------------------------------------------------------------------------------

@Dao
interface CategoryBudgetDao {

    /** Every budget row. Re-emits on insert / update / delete. */
    @Query("SELECT * FROM category_budgets ORDER BY ledgerId ASC, categoryId ASC")
    fun observeAll(): Flow<List<CategoryBudgetEntity>>

    /** One-shot snapshot, grouped by book then category. */
    @Query("SELECT * FROM category_budgets ORDER BY ledgerId ASC, categoryId ASC")
    suspend fun getAll(): List<CategoryBudgetEntity>

    /** The single budget for one category inside one book, or `null` when none was set. */
    @Query("SELECT * FROM category_budgets WHERE categoryId = :categoryId AND ledgerId = :ledgerId LIMIT 1")
    suspend fun getByCategoryAndLedger(categoryId: Long, ledgerId: Long): CategoryBudgetEntity?

    /**
     * Insert-or-replace on the `(categoryId, ledgerId)` unique index.
     *
     * `REPLACE` deletes the conflicting row and inserts this one, which is what "editing a budget"
     * means; the returned id is the surviving row's id (not necessarily [CategoryBudgetEntity.id]).
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CategoryBudgetEntity): Long

    /** Alias of [upsert] for callers that model this as a plain insert. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: CategoryBudgetEntity): Long

    /** Delete one budget row; a missing id is a no-op. */
    @Query("DELETE FROM category_budgets WHERE id = :id")
    suspend fun deleteById(id: Long)
}

// ---------------------------------------------------------------------------------------------
// 归物本 · owned items
// ---------------------------------------------------------------------------------------------

/**
 * [OwnedItemDao] 的 `SELECT` 常量。
 *
 * `@Query` 只接受编译期常量，所以排序逻辑在这里写死一次，由两个读方法共用 —— 流式与一次性快照
 * 的顺序一旦不一致，界面会在「滚动中刷新」的瞬间跳行。
 */
private const val OWNED_ITEM_SELECT: String =
    "SELECT * FROM owned_items ORDER BY " +
        "CASE status " +
        "WHEN 'IN_USE' THEN 0 " +
        "WHEN 'IDLE' THEN 1 " +
        "WHEN 'RETIRED' THEN 2 " +
        "WHEN 'SOLD' THEN 3 " +
        "ELSE 4 END ASC, " +
        "purchaseEpochDay DESC, id DESC"

/**
 * 「已经买下的东西」。
 *
 * 排序即契约：内置物品按 `status` 的**使用优先级**分组展示（服役中 -> 闲置 -> 已退役 -> 已出二手，
 * 写死的 `CASE` 而不是字典序，否则 `IDLE` 会跑到 `IN_USE` 前面），组内按购买日倒序 —— 最近买的
 * 先出现，正好是「我上个月到底花了多少钱」的阅读顺序。`id DESC` 打破同日并列，保证每次发射稳定。
 */
@Dao
interface OwnedItemDao {

    /** 全部物品，服役中优先、再按购买日倒序。任何写入 / 更新 / 删除都会重新发射。 */
    @Query(OWNED_ITEM_SELECT)
    fun observeAll(): Flow<List<OwnedItemEntity>>

    /** 一次性快照，顺序同 [observeAll] —— 备份导出与组合汇总用稳定列表而不是流。 */
    @Query(OWNED_ITEM_SELECT)
    suspend fun getAll(): List<OwnedItemEntity>

    /** 插入一件物品并返回自增主键。 */
    @Insert
    suspend fun insert(entity: OwnedItemEntity): Long

    /** 就地替换 `id` 匹配的那一行（改名 / 换状态 / 补二手价）。 */
    @Update
    suspend fun update(entity: OwnedItemEntity)

    /** 删除一件物品；id 不存在时是无操作。 */
    @Query("DELETE FROM owned_items WHERE id = :id")
    suspend fun deleteById(id: Long)

    /**
     * 「用了一次」：次数 +1，并记下最近使用日。
     *
     * 写成单条 `UPDATE … usageCount = usageCount + 1` 而不是读改写，是因为「打卡」是最容易被连点的
     * 操作：读改写会让两次快速点击互相覆盖，只剩一次。
     */
    @Query("UPDATE owned_items SET usageCount = usageCount + 1, lastUsedEpochDay = :usedEpochDay WHERE id = :id")
    suspend fun incrementUsage(id: Long, usedEpochDay: Long)
}

// ---------------------------------------------------------------------------------------------
// 归物本 · wish list
// ---------------------------------------------------------------------------------------------

/**
 * 「想买但还没买的东西」。
 *
 * 排序：未买优先（`purchased ASC`），再按心动程度降序，最后按念头出现日倒序。已买下的沉到列表底部
 * 而不是消失 —— 用户需要看到「当初有多想要、最后买了没」这件事本身。
 */
@Dao
interface WishItemDao {

    /** 全部心愿，未买优先、心动程度降序。任何写入 / 更新 / 删除都会重新发射。 */
    @Query("SELECT * FROM wish_items ORDER BY purchased ASC, desireLevel DESC, createdEpochDay DESC, id DESC")
    fun observeAll(): Flow<List<WishItemEntity>>

    /** 一次性快照，顺序同 [observeAll]。 */
    @Query("SELECT * FROM wish_items ORDER BY purchased ASC, desireLevel DESC, createdEpochDay DESC, id DESC")
    suspend fun getAll(): List<WishItemEntity>

    /** 插入一条心愿并返回自增主键。 */
    @Insert
    suspend fun insert(entity: WishItemEntity): Long

    /** 就地替换 `id` 匹配的那一行（改估价 / 改冷静期 / 标记已买）。 */
    @Update
    suspend fun update(entity: WishItemEntity)

    /** 删除一条心愿；id 不存在时是无操作。 */
    @Query("DELETE FROM wish_items WHERE id = :id")
    suspend fun deleteById(id: Long)
}
