package com.autoledger.app.data

import com.autoledger.app.model.Account
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.LedgerRepositoryContract
import com.autoledger.app.model.OwnedItem
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.model.WishItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Room + DataStore implementation of [LedgerRepositoryContract], and the only writer of money
 * columns in YiBi.
 *
 * Two jobs:
 *
 * 1. **Decoration.** Every observed transaction is joined against the live category table on each
 *    emission, so renaming or re-colouring a category instantly repaints history without touching
 *    the `transactions` rows.
 *
 * 2. **Balance synchronisation.** A transaction that names an account moves that account's balance
 *    in the same call, so `accounts.balanceCents` never drifts from the ledger. The sign convention
 *    (see [DefaultAccountsAndLedgers]) is:
 *
 *    | account kind           | EXPENSE | INCOME | TRANSFER out | TRANSFER in |
 *    |------------------------|---------|--------|--------------|-------------|
 *    | asset (money held)     | `-amt`  | `+amt` | `-amt`       | `+amt`      |
 *    | liability (money owed) | `+amt`  | `-amt` | `+amt`       | `-amt`      |
 *
 *    which collapses to one rule: *value leaving an account is negative for assets and positive for
 *    liabilities*. `updateTransaction` / `deleteTransaction` replay the stored row with the sign
 *    flipped first, so edits and deletes are exactly symmetric with inserts.
 *
 * Nothing here blocks a caller unexpectedly — the suspend methods are thin passthroughs to Room,
 * which already hops off the main thread for queries.
 */
class LedgerRepository(
    private val database: AutoLedgerDatabase,
    private val settingsStore: SettingsStore
) : LedgerRepositoryContract {

    private val transactionDao: TransactionDao = database.transactionDao()

    private val categoryDao: CategoryDao = database.categoryDao()

    private val ruleDao: RuleDao = database.ruleDao()

    private val accountDao: AccountDao = database.accountDao()

    private val ledgerDao: LedgerBookDao = database.ledgerDao()

    private val recurringDao: RecurringTemplateDao = database.recurringTemplateDao()

    private val budgetDao: CategoryBudgetDao = database.categoryBudgetDao()

    private val ownedItemDao: OwnedItemDao = database.ownedItemDao()

    private val wishItemDao: WishItemDao = database.wishItemDao()

    // ---------------------------------------------------------------------------------------
    // Observation
    // ---------------------------------------------------------------------------------------

    override fun observeTransactions(): Flow<List<Transaction>> =
        decorateTransactions(transactionDao.observeAll())

    override fun observeTransactionsInRange(startMillis: Long, endMillis: Long): Flow<List<Transaction>> =
        decorateTransactions(transactionDao.observeInRange(startMillis, endMillis))

    override fun observeCategories(): Flow<List<Category>> =
        categoryDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeRules(): Flow<List<ClassificationRule>> =
        ruleDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeSettings(): Flow<AppSettings> = settingsStore.settingsFlow

    override fun observeAccounts(): Flow<List<Account>> =
        accountDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeLedgers(): Flow<List<LedgerBook>> =
        ledgerDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeRecurringTemplates(): Flow<List<RecurringTemplate>> =
        recurringDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeCategoryBudgets(): Flow<List<CategoryBudget>> =
        budgetDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    // ---------------------------------------------------------------------------------------
    // Transaction mutations
    // ---------------------------------------------------------------------------------------

    /**
     * Stores [tx] and, when it names an account, moves that account's balance accordingly.
     *
     * A `ledgerId` of `0` (or less) means "wherever the user currently is": the active ledger from
     * [AppSettings] is substituted here rather than in every caller, so a capture from a background
     * service never has to read settings itself.
     */
    override suspend fun insertTransaction(tx: Transaction): Long {
        val normalized = normalizeLedger(tx)
        val id = transactionDao.insert(normalized.toEntity())
        applyBalanceEffects(normalized, sign = 1L)
        return id
    }

    /**
     * Replaces [tx] and keeps the balances honest: the previously stored row's effect is undone
     * before the new one is applied, so changing the amount, the type or the account all work out
     * to the same delta a fresh insert would produce.
     */
    override suspend fun updateTransaction(tx: Transaction) {
        val previous = transactionDao.getById(tx.id)
        if (previous != null) applyBalanceEffects(previous.toDomain(), sign = -1L)
        val normalized = normalizeLedger(tx)
        transactionDao.update(normalized.toEntity())
        applyBalanceEffects(normalized, sign = 1L)
    }

    /** Deletes [id] and reverses whatever balance movement the row had caused. */
    override suspend fun deleteTransaction(id: Long) {
        val previous = transactionDao.getById(id) ?: return
        applyBalanceEffects(previous.toDomain(), sign = -1L)
        transactionDao.deleteById(id)
    }

    /** Marks the row as reimbursed; a no-op `UPDATE` when the id is already gone. */
    override suspend fun markReimbursed(transactionId: Long) {
        transactionDao.markReimbursed(transactionId, ReimbursementStatus.REIMBURSED.name)
    }

    // ---------------------------------------------------------------------------------------
    // Reads used by the capture pipeline / export
    // ---------------------------------------------------------------------------------------

    override suspend fun getAllTransactions(): List<Transaction> {
        val index = categoryIndex()
        return transactionDao.getAll().map { entity ->
            entity.toDomain(resolveCategory(entity.categoryId, index))
        }
    }

    override suspend fun getRecentTransactions(sinceMillis: Long): List<Transaction> {
        val index = categoryIndex()
        return transactionDao.getRecentSince(sinceMillis).map { entity ->
            entity.toDomain(resolveCategory(entity.categoryId, index))
        }
    }

    override suspend fun getAllCategories(): List<Category> =
        categoryDao.getAll().map { it.toDomain() }

    override suspend fun getEnabledRules(): List<ClassificationRule> =
        ruleDao.getEnabled().map { it.toDomain() }

    override suspend fun getAllRules(): List<ClassificationRule> =
        ruleDao.getAll().map { it.toDomain() }

    // ---------------------------------------------------------------------------------------
    // Category mutations
    // ---------------------------------------------------------------------------------------

    override suspend fun insertCategory(category: Category): Long = categoryDao.insert(category.toEntity())

    /**
     * Removes the category row only.
     *
     * History rows that still point at [id] are intentionally left alone: they keep their captured
     * merchant / amount, and reads fall back to [DefaultCategories.fallback] for the display fields,
     * so deleting a category never deletes money the user recorded. Budgets pinned to the category
     * are dropped too — a budget for a category that no longer exists has nothing to measure.
     */
    override suspend fun deleteCategory(id: Long) {
        categoryDao.deleteById(id)
        budgetDao.getAll().filter { it.categoryId == id }.forEach { budgetDao.deleteById(it.id) }
    }

    // ---------------------------------------------------------------------------------------
    // Rule mutations
    // ---------------------------------------------------------------------------------------

    override suspend fun insertRule(rule: ClassificationRule): Long = ruleDao.insert(rule.toEntity())

    override suspend fun updateRule(rule: ClassificationRule) = ruleDao.update(rule.toEntity())

    override suspend fun deleteRule(id: Long) = ruleDao.deleteById(id)

    // ---------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settingsStore.update(transform)
    }

    // ---------------------------------------------------------------------------------------
    // Accounts
    // ---------------------------------------------------------------------------------------

    override suspend fun getAllAccounts(): List<Account> = accountDao.getAll().map { it.toDomain() }

    override suspend fun insertAccount(account: Account): Long = accountDao.insert(account.toEntity())

    override suspend fun updateAccount(account: Account) = accountDao.update(account.toEntity())

    /** Deletes the account row only; rows that named it keep their captured `accountName`. */
    override suspend fun deleteAccount(id: Long) = accountDao.deleteById(id)

    override suspend fun adjustAccountBalance(accountId: Long, deltaCents: Long) {
        if (deltaCents == 0L) return
        accountDao.adjustBalance(accountId, deltaCents)
    }

    // ---------------------------------------------------------------------------------------
    // Ledger books
    // ---------------------------------------------------------------------------------------

    override suspend fun getAllLedgers(): List<LedgerBook> = ledgerDao.getAll().map { it.toDomain() }

    override suspend fun insertLedger(ledger: LedgerBook): Long = ledgerDao.insert(ledger.toEntity())

    override suspend fun updateLedger(ledger: LedgerBook) = ledgerDao.update(ledger.toEntity())

    /**
     * Deletes the book row only.
     *
     * Rows in it keep their `ledgerId`; if the deleted book was the active one, the preference is
     * repointed at the daily book so the UI never opens on a filter that can no longer match.
     */
    override suspend fun deleteLedger(id: Long) {
        ledgerDao.deleteById(id)
        val activeLedgerId = settingsStore.settingsFlow.first().activeLedgerId
        if (activeLedgerId == id) {
            settingsStore.update {
                it.copy(activeLedgerId = DefaultAccountsAndLedgers.FALLBACK_LEDGER_ID)
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Recurring templates
    // ---------------------------------------------------------------------------------------

    override suspend fun getAllRecurringTemplates(): List<RecurringTemplate> =
        recurringDao.getAll().map { it.toDomain() }

    override suspend fun insertRecurringTemplate(template: RecurringTemplate): Long =
        recurringDao.insert(template.toEntity())

    override suspend fun updateRecurringTemplate(template: RecurringTemplate) =
        recurringDao.update(template.toEntity())

    override suspend fun deleteRecurringTemplate(id: Long) = recurringDao.deleteById(id)

    // ---------------------------------------------------------------------------------------
    // Category budgets
    // ---------------------------------------------------------------------------------------

    override suspend fun getAllCategoryBudgets(): List<CategoryBudget> =
        budgetDao.getAll().map { it.toDomain() }

    /**
     * Inserts or replaces the budget for `(categoryId, ledgerId)`.
     *
     * A [CategoryBudget.id] of `0` resolves against the unique index instead of inventing a second
     * row for the same category, which is what the "set a limit" dialog relies on.
     */
    override suspend fun upsertCategoryBudget(budget: CategoryBudget): Long {
        val existing = budgetDao.getByCategoryAndLedger(budget.categoryId, budget.ledgerId)
        val resolvedId = when {
            budget.id != 0L -> budget.id
            existing != null -> existing.id
            else -> 0L
        }
        return budgetDao.upsert(budget.copy(id = resolvedId).toEntity())
    }

    override suspend fun deleteCategoryBudget(id: Long) = budgetDao.deleteById(id)

    // ---------------------------------------------------------------------------------------
    // 归物本 · owned items & wish list
    // ---------------------------------------------------------------------------------------

    override fun observeOwnedItems(): Flow<List<OwnedItem>> =
        ownedItemDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeWishItems(): Flow<List<WishItem>> =
        wishItemDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun getAllOwnedItems(): List<OwnedItem> = ownedItemDao.getAll().map { it.toDomain() }

    /**
     * 插入一件物品并返回它的新 id。
     *
     * 这里刻意**不**顺手建一条支出账单：归物本记录的往往是很久以前买的东西，倒推一条今天的支出
     * 会把当期账目弄脏。想关联时由界面把已有的 `linkedTransactionId` 填进来。
     */
    override suspend fun insertOwnedItem(item: OwnedItem): Long =
        ownedItemDao.insert(item.toEntity())

    override suspend fun updateOwnedItem(item: OwnedItem) = ownedItemDao.update(item.toEntity())

    /** 删除一件物品；`id` 不存在时是无操作（[OwnedItemDao.deleteById] 的 `DELETE` 天然幂等）。 */
    override suspend fun deleteOwnedItem(id: Long) = ownedItemDao.deleteById(id)

    /**
     * 「打卡一次」：次数 +1 并记下最近使用日。
     *
     * 走 SQL 的 `usageCount = usageCount + 1`（见 [OwnedItemDao.incrementUsage]），所以连点两下就是
     * 两次，不会被「读出来 -> 加一 -> 写回去」的竞态吃掉一次。
     */
    override suspend fun incrementItemUsage(id: Long, usedEpochDay: Long) {
        ownedItemDao.incrementUsage(id, usedEpochDay)
    }

    override suspend fun getAllWishItems(): List<WishItem> = wishItemDao.getAll().map { it.toDomain() }

    override suspend fun insertWishItem(item: WishItem): Long = wishItemDao.insert(item.toEntity())

    override suspend fun updateWishItem(item: WishItem) = wishItemDao.update(item.toEntity())

    override suspend fun deleteWishItem(id: Long) = wishItemDao.deleteById(id)

    // ---------------------------------------------------------------------------------------
    // Seeding & maintenance
    // ---------------------------------------------------------------------------------------

    /**
     * Idempotently restores anything the built-in snapshot is missing.
     *
     * [AutoLedgerDatabase] already seeds on `onCreate`; this heals the case where a table was later
     * emptied (debug "clear data", a partial restore, a destructive migration that only rebuilt the
     * schema) while the database file itself survived. Only the missing ids are inserted, so
     * user-created rows and edited built-ins are never disturbed.
     */
    suspend fun ensureSeeded() {
        val existingCategoryIds = categoryDao.getAll().mapTo(mutableSetOf()) { it.id }
        val missingCategories =
            DefaultCategories.builtInCategories.filter { it.id !in existingCategoryIds }
        if (missingCategories.isNotEmpty()) {
            categoryDao.insertAll(missingCategories.map { it.toEntity() })
        }

        val existingLedgerIds = ledgerDao.getAll().mapTo(mutableSetOf()) { it.id }
        val missingLedgers =
            DefaultAccountsAndLedgers.builtInLedgers.filter { it.id !in existingLedgerIds }
        if (missingLedgers.isNotEmpty()) {
            ledgerDao.insertAll(missingLedgers.map { it.toEntity() })
        }

        val existingAccountIds = accountDao.getAll().mapTo(mutableSetOf()) { it.id }
        val missingAccounts =
            DefaultAccountsAndLedgers.builtInAccounts.filter { it.id !in existingAccountIds }
        if (missingAccounts.isNotEmpty()) {
            accountDao.insertAll(missingAccounts.map { it.toEntity() })
        }
    }

    /**
     * Recomputes every account balance from the transaction history.
     *
     * Destructive by design (it zeroes each balance first), so it is only for the explicit "fix my
     * numbers" action and for a restore that replaced the `accounts` table. Inserts already keep
     * balances live; this is the belt-and-braces path.
     */
    suspend fun rebuildAccountBalances() {
        accountDao.getAll().forEach { account ->
            if (account.balanceCents != 0L) accountDao.adjustBalance(account.id, -account.balanceCents)
        }
        transactionDao.getAll().forEach { entity ->
            applyBalanceEffects(entity.toDomain(), sign = 1L)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Balance synchronisation internals
    // ---------------------------------------------------------------------------------------

    /**
     * Applies (or, with `sign = -1L`, reverses) the balance movement [tx] implies.
     *
     * A row with no `accountId`, a non-positive amount, or an account that was deleted in the
     * meantime is skipped — the ledger keeps the row, only the derived balance stops tracking it.
     */
    private suspend fun applyBalanceEffects(tx: Transaction, sign: Long) {
        val amountCents = tx.amountCents
        if (amountCents <= 0L) return

        when (tx.type) {
            TransactionType.EXPENSE ->
                moveBalance(tx.accountId, amountCents, incoming = false, sign = sign)

            TransactionType.INCOME ->
                moveBalance(tx.accountId, amountCents, incoming = true, sign = sign)

            TransactionType.TRANSFER -> {
                // Money moved between two of the user's own accounts. A same-account "transfer" is
                // a UI slip, not a balance event.
                if (tx.accountId != null && tx.accountId == tx.toAccountId) return
                moveBalance(tx.accountId, amountCents, incoming = false, sign = sign)
                moveBalance(tx.toAccountId, amountCents, incoming = true, sign = sign)
            }
        }
    }

    /**
     * Moves one account's balance by one leg of a transaction.
     *
     * Assets and liabilities use opposite signs for the same real-world event, which is why
     * `isLiability` flips the magnitude: spending ¥50 from a debit card leaves `-5000`, while
     * spending ¥50 on Huabei leaves `+5000` of debt.
     */
    private suspend fun moveBalance(
        accountId: Long?,
        amountCents: Long,
        incoming: Boolean,
        sign: Long
    ) {
        if (accountId == null || accountId <= 0L) return
        val account = accountDao.getById(accountId) ?: return
        val magnitude = if (incoming) amountCents else -amountCents
        val delta = if (account.type.isLiability) -magnitude else magnitude
        if (delta == 0L) return
        accountDao.adjustBalance(accountId, delta * sign)
    }

    // ---------------------------------------------------------------------------------------
    // Decoration internals
    // ---------------------------------------------------------------------------------------

    /**
     * Combines a transaction stream with the live category table and stamps every row with its
     * category name / colour / icon.
     *
     * `combine` (rather than a one-off `map`) is what makes a category edit show up in an already
     * collected list without re-subscribing.
     */
    private fun decorateTransactions(
        source: Flow<List<TransactionEntity>>
    ): Flow<List<Transaction>> = combine(source, categoryDao.observeAll()) { rows, categories ->
        val index = categories.associate { it.id to it.toDomain() }
        rows.map { entity -> entity.toDomain(resolveCategory(entity.categoryId, index)) }
    }

    /** Entity-keyed snapshot used by the one-shot (suspend) reads. */
    private suspend fun categoryIndex(): Map<Long, Category> =
        categoryDao.getAll().associate { it.id to it.toDomain() }

    /** A deleted / unknown category id still renders as a real category instead of a blank row. */
    private fun resolveCategory(categoryId: Long, index: Map<Long, Category>): Category =
        index[categoryId] ?: DefaultCategories.fallback

    /**
     * Fills in a missing `ledgerId`.
     *
     * `1L` is the daily book and [Transaction.ledgerId] already defaults to it, so this only fires
     * for a row built with an explicit `0` — a capture path that has not read settings yet.
     */
    private suspend fun normalizeLedger(tx: Transaction): Transaction {
        if (tx.ledgerId > 0L) return tx
        val activeLedgerId = settingsStore.settingsFlow.first().activeLedgerId
        val resolved = if (activeLedgerId > 0L) {
            activeLedgerId
        } else {
            DefaultAccountsAndLedgers.FALLBACK_LEDGER_ID
        }
        return tx.copy(ledgerId = resolved)
    }
}
