package com.autoledger.app.model

import kotlinx.coroutines.flow.Flow

interface BillParser {
    val name: String
    fun canHandle(event: RawPaymentEvent): Boolean
    fun parse(event: RawPaymentEvent): ParsedBill?
}

interface LedgerRepositoryContract {
    fun observeTransactions(): Flow<List<Transaction>>
    fun observeTransactionsInRange(startMillis: Long, endMillis: Long): Flow<List<Transaction>>
    fun observeCategories(): Flow<List<Category>>
    fun observeRules(): Flow<List<ClassificationRule>>
    fun observeSettings(): Flow<AppSettings>
    fun observeAccounts(): Flow<List<Account>>
    fun observeLedgers(): Flow<List<LedgerBook>>
    fun observeRecurringTemplates(): Flow<List<RecurringTemplate>>
    fun observeCategoryBudgets(): Flow<List<CategoryBudget>>

    suspend fun insertTransaction(tx: Transaction): Long
    suspend fun updateTransaction(tx: Transaction)
    suspend fun deleteTransaction(id: Long)
    suspend fun getAllTransactions(): List<Transaction>
    suspend fun getRecentTransactions(sinceMillis: Long): List<Transaction>
    suspend fun getAllCategories(): List<Category>
    suspend fun getEnabledRules(): List<ClassificationRule>
    suspend fun getAllRules(): List<ClassificationRule>
    suspend fun insertCategory(category: Category): Long
    suspend fun deleteCategory(id: Long)
    suspend fun insertRule(rule: ClassificationRule): Long
    suspend fun updateRule(rule: ClassificationRule)
    suspend fun deleteRule(id: Long)
    suspend fun updateSettings(transform: (AppSettings) -> AppSettings)

    // Accounts & Net Worth
    suspend fun getAllAccounts(): List<Account>
    suspend fun insertAccount(account: Account): Long
    suspend fun updateAccount(account: Account)
    suspend fun deleteAccount(id: Long)
    suspend fun adjustAccountBalance(accountId: Long, deltaCents: Long)

    // Multi-Ledger Books
    suspend fun getAllLedgers(): List<LedgerBook>
    suspend fun insertLedger(ledger: LedgerBook): Long
    suspend fun updateLedger(ledger: LedgerBook)
    suspend fun deleteLedger(id: Long)

    // Recurring Templates
    suspend fun getAllRecurringTemplates(): List<RecurringTemplate>
    suspend fun insertRecurringTemplate(template: RecurringTemplate): Long
    suspend fun updateRecurringTemplate(template: RecurringTemplate)
    suspend fun deleteRecurringTemplate(id: Long)

    // Category Budgets
    suspend fun getAllCategoryBudgets(): List<CategoryBudget>
    suspend fun upsertCategoryBudget(budget: CategoryBudget): Long
    suspend fun deleteCategoryBudget(id: Long)

    // Reimbursement quick action
    suspend fun markReimbursed(transactionId: Long)

    // 归物本 (Owned Items & Wish List)
    fun observeOwnedItems(): Flow<List<OwnedItem>>
    fun observeWishItems(): Flow<List<WishItem>>
    suspend fun getAllOwnedItems(): List<OwnedItem>
    suspend fun insertOwnedItem(item: OwnedItem): Long
    suspend fun updateOwnedItem(item: OwnedItem)
    suspend fun deleteOwnedItem(id: Long)
    suspend fun incrementItemUsage(id: Long, usedEpochDay: Long)
    suspend fun getAllWishItems(): List<WishItem>
    suspend fun insertWishItem(item: WishItem): Long
    suspend fun updateWishItem(item: WishItem)
    suspend fun deleteWishItem(id: Long)
}

interface AutoRecordHandler {
    suspend fun handleRawEvent(event: RawPaymentEvent): Transaction?
    suspend fun simulateEvent(event: RawPaymentEvent): ParseSimulationResult
}
