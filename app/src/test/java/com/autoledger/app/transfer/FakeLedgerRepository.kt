package com.autoledger.app.transfer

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
import com.autoledger.app.model.WishItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 内存版 [LedgerRepositoryContract]，两个测试类共用。
 *
 * 用假对象而不是 `mockk`，是因为这些测试关心的是「写了什么」——插入顺序、字段值、模板推进结果，
 * 手写实现读起来更像「账本真的变了」，也顺手把接口当成编译期契约检查住：
 * 契约一改，这里立刻红。
 *
 * 只实现真正会被调用的语义，其余方法保持无副作用：
 *  - [insertTransaction] / [insertRecurringTemplate] 会分配自增 id 并记录快照
 *  - [updateRecurringTemplate] 会就地替换并记录快照
 *  - 归物本：`insertOwnedItem` / `insertWishItem` 同样分配自增 id，[incrementItemUsage] 复刻
 *    `OwnedItemDao.incrementUsage` 的「在原值上加一」语义
 *  - 所有 `observeXxx` 一次性发射当前快照（测试不用收集流）
 */
class FakeLedgerRepository(
    categories: List<Category> = emptyList(),
    rules: List<ClassificationRule> = emptyList(),
    transactions: List<Transaction> = emptyList(),
    templates: List<RecurringTemplate> = emptyList(),
    ledgers: List<LedgerBook> = emptyList(),
    accounts: List<Account> = emptyList(),
    budgets: List<CategoryBudget> = emptyList(),
    ownedItems: List<OwnedItem> = emptyList(),
    wishItems: List<WishItem> = emptyList()
) : LedgerRepositoryContract {

    private val categoryStore: MutableList<Category> = categories.toMutableList()
    private val ruleStore: MutableList<ClassificationRule> = rules.toMutableList()
    private val transactionStore: MutableList<Transaction> = transactions.toMutableList()
    private val templateStore: MutableList<RecurringTemplate> = templates.toMutableList()
    private val ledgerStore: MutableList<LedgerBook> = ledgers.toMutableList()
    private val accountStore: MutableList<Account> = accounts.toMutableList()
    private val budgetStore: MutableList<CategoryBudget> = budgets.toMutableList()
    private val ownedItemStore: MutableList<OwnedItem> = ownedItems.toMutableList()
    private val wishItemStore: MutableList<WishItem> = wishItems.toMutableList()

    private var settings: AppSettings = AppSettings()
    private var nextTransactionId: Long = FIRST_GENERATED_ID
    private var nextForeignId: Long = FIRST_GENERATED_ID

    /** 按落库顺序记录每一次 [insertTransaction]。 */
    val insertedTransactions: MutableList<Transaction> = mutableListOf()

    /** 记录每一次 [updateRecurringTemplate] 的快照，便于断言「推进了几次、推到哪里」。 */
    val updatedTemplates: MutableList<RecurringTemplate> = mutableListOf()

    // ------------------------------------------------------------------ 观察

    override fun observeTransactions(): Flow<List<Transaction>> = flowOf(transactionStore.toList())

    override fun observeTransactionsInRange(startMillis: Long, endMillis: Long): Flow<List<Transaction>> =
        flowOf(transactionStore.filter { it.timestamp in startMillis..endMillis })

    override fun observeCategories(): Flow<List<Category>> = flowOf(categoryStore.toList())

    override fun observeRules(): Flow<List<ClassificationRule>> = flowOf(ruleStore.toList())

    override fun observeSettings(): Flow<AppSettings> = flowOf(settings)

    override fun observeAccounts(): Flow<List<Account>> = flowOf(accountStore.toList())

    override fun observeLedgers(): Flow<List<LedgerBook>> = flowOf(ledgerStore.toList())

    override fun observeRecurringTemplates(): Flow<List<RecurringTemplate>> =
        flowOf(templateStore.toList())

    override suspend fun observeCategoryBudgets(): Flow<List<CategoryBudget>> = flowOf(budgetStore.toList())

    override fun observeOwnedItems(): Flow<List<OwnedItem>> = flowOf(ownedItemStore.toList())

    override fun observeWishItems(): Flow<List<WishItem>> = flowOf(wishItemStore.toList())

    // ------------------------------------------------------------------ 账单

    override suspend fun insertTransaction(tx: Transaction): Long {
        val id = if (tx.id != 0L) tx.id else nextTransactionId++
        val stored = tx.copy(id = id)
        transactionStore.add(stored)
        insertedTransactions.add(stored)
        return id
    }

    override suspend fun updateTransaction(tx: Transaction) {
        val index = transactionStore.indexOfFirst { it.id == tx.id }
        if (index >= 0) transactionStore[index] = tx else transactionStore.add(tx)
    }

    override suspend fun deleteTransaction(id: Long) {
        transactionStore.removeAll { it.id == id }
    }

    override suspend fun getAllTransactions(): List<Transaction> = transactionStore.toList()

    override suspend fun getRecentTransactions(sinceMillis: Long): List<Transaction> =
        transactionStore.filter { it.timestamp >= sinceMillis }

    // ------------------------------------------------------------------ 分类 / 规则

    override suspend fun getAllCategories(): List<Category> = categoryStore.toList()

    override suspend fun getEnabledRules(): List<ClassificationRule> = ruleStore.filter { it.enabled }

    override suspend fun getAllRules(): List<ClassificationRule> = ruleStore.toList()

    override suspend fun insertCategory(category: Category): Long {
        val id = if (category.id != 0L) category.id else nextForeignId++
        categoryStore.add(category.copy(id = id))
        return id
    }

    override suspend fun deleteCategory(id: Long) {
        categoryStore.removeAll { it.id == id }
    }

    override suspend fun insertRule(rule: ClassificationRule): Long {
        val id = if (rule.id != 0L) rule.id else nextForeignId++
        ruleStore.add(rule.copy(id = id))
        return id
    }

    override suspend fun updateRule(rule: ClassificationRule) {
        val index = ruleStore.indexOfFirst { it.id == rule.id }
        if (index >= 0) ruleStore[index] = rule else ruleStore.add(rule)
    }

    override suspend fun deleteRule(id: Long) {
        ruleStore.removeAll { it.id == id }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        settings = transform(settings)
    }

    // ------------------------------------------------------------------ 账户

    override suspend fun getAllAccounts(): List<Account> = accountStore.toList()

    override suspend fun insertAccount(account: Account): Long {
        val id = if (account.id != 0L) account.id else nextForeignId++
        accountStore.add(account.copy(id = id))
        return id
    }

    override suspend fun updateAccount(account: Account) {
        val index = accountStore.indexOfFirst { it.id == account.id }
        if (index >= 0) accountStore[index] = account else accountStore.add(account)
    }

    override suspend fun deleteAccount(id: Long) {
        accountStore.removeAll { it.id == id }
    }

    override suspend fun adjustAccountBalance(accountId: Long, deltaCents: Long) {
        val index = accountStore.indexOfFirst { it.id == accountId }
        if (index >= 0) {
            val account = accountStore[index]
            accountStore[index] = account.copy(balanceCents = account.balanceCents + deltaCents)
        }
    }

    // ------------------------------------------------------------------ 账本

    override suspend fun getAllLedgers(): List<LedgerBook> = ledgerStore.toList()

    override suspend fun insertLedger(ledger: LedgerBook): Long {
        val id = if (ledger.id != 0L) ledger.id else nextForeignId++
        ledgerStore.add(ledger.copy(id = id))
        return id
    }

    override suspend fun updateLedger(ledger: LedgerBook) {
        val index = ledgerStore.indexOfFirst { it.id == ledger.id }
        if (index >= 0) ledgerStore[index] = ledger else ledgerStore.add(ledger)
    }

    override suspend fun deleteLedger(id: Long) {
        ledgerStore.removeAll { it.id == id }
    }

    // ------------------------------------------------------------------ 周期模板

    override suspend fun getAllRecurringTemplates(): List<RecurringTemplate> = templateStore.toList()

    override suspend fun insertRecurringTemplate(template: RecurringTemplate): Long {
        val id = if (template.id != 0L) template.id else nextForeignId++
        templateStore.add(template.copy(id = id))
        return id
    }

    override suspend fun updateRecurringTemplate(template: RecurringTemplate) {
        val index = templateStore.indexOfFirst { it.id == template.id }
        if (index >= 0) templateStore[index] = template else templateStore.add(template)
        updatedTemplates.add(template)
    }

    override suspend fun deleteRecurringTemplate(id: Long) {
        templateStore.removeAll { it.id == id }
    }

    // ------------------------------------------------------------------ 预算 / 报销

    override suspend fun getAllCategoryBudgets(): List<CategoryBudget> = budgetStore.toList()

    override suspend fun upsertCategoryBudget(budget: CategoryBudget): Long {
        val index = budgetStore.indexOfFirst {
            it.categoryId == budget.categoryId && it.ledgerId == budget.ledgerId
        }
        if (index >= 0) {
            budgetStore[index] = budget
        } else {
            budgetStore.add(budget)
        }
        return budget.id
    }

    override suspend fun deleteCategoryBudget(id: Long) {
        budgetStore.removeAll { it.id == id }
    }

    override suspend fun markReimbursed(transactionId: Long) {
        val index = transactionStore.indexOfFirst { it.id == transactionId }
        if (index >= 0) {
            transactionStore[index] = transactionStore[index].copy(
                reimbursementStatus = ReimbursementStatus.REIMBURSED
            )
        }
    }

    // ------------------------------------------------------------------ 归物本

    override suspend fun getAllOwnedItems(): List<OwnedItem> = ownedItemStore.toList()

    override suspend fun insertOwnedItem(item: OwnedItem): Long {
        val id = if (item.id != 0L) item.id else nextForeignId++
        ownedItemStore.add(item.copy(id = id))
        return id
    }

    override suspend fun updateOwnedItem(item: OwnedItem) {
        val index = ownedItemStore.indexOfFirst { it.id == item.id }
        if (index >= 0) ownedItemStore[index] = item else ownedItemStore.add(item)
    }

    override suspend fun deleteOwnedItem(id: Long) {
        ownedItemStore.removeAll { it.id == id }
    }

    /**
     * 打卡一次：次数 +1 并记下最近使用日。
     *
     * 与 [com.autoledger.app.data.OwnedItemDao.incrementUsage] 的 SQL 语义保持一致（在原值上加一，
     * 而不是写死 `1`），否则「连点两下应该记两次」这类断言在假对象上永远测不出来。
     */
    override suspend fun incrementItemUsage(id: Long, usedEpochDay: Long) {
        val index = ownedItemStore.indexOfFirst { it.id == id }
        if (index >= 0) {
            val item = ownedItemStore[index]
            ownedItemStore[index] = item.copy(
                usageCount = item.usageCount + 1,
                lastUsedEpochDay = usedEpochDay
            )
        }
    }

    override suspend fun getAllWishItems(): List<WishItem> = wishItemStore.toList()

    override suspend fun insertWishItem(item: WishItem): Long {
        val id = if (item.id != 0L) item.id else nextForeignId++
        wishItemStore.add(item.copy(id = id))
        return id
    }

    override suspend fun updateWishItem(item: WishItem) {
        val index = wishItemStore.indexOfFirst { it.id == item.id }
        if (index >= 0) wishItemStore[index] = item else wishItemStore.add(item)
    }

    override suspend fun deleteWishItem(id: Long) {
        wishItemStore.removeAll { it.id == id }
    }

    private companion object {
        const val FIRST_GENERATED_ID = 1000L
    }
}
