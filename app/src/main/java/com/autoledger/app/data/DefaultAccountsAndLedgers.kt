package com.autoledger.app.data

import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.LedgerBook

/**
 * The built-in ledger books and accounts shipped with YiBi (一笔).
 *
 * Ids are hard-coded and must never change for the same reason as [DefaultCategories]: persisted
 * transactions store `ledgerId` / `accountId`, and `AppSettings.activeLedgerId` defaults to
 * [DEFAULT_LEDGER_ID], so shifting an id would silently re-home historical rows. Rows are seeded on
 * first database creation ([AutoLedgerDatabase] callback) and re-checked idempotently by
 * [LedgerRepository.ensureSeeded], so a wiped `ledgers` / `accounts` table heals itself on the next
 * launch.
 *
 * Balance convention (see [LedgerRepository] for the writer side):
 *  - asset accounts ([AccountType.isLiability] `== false`) store the money you **hold**, so a spend
 *    lowers the number;
 *  - liability accounts (`CREDIT_CARD`, `HUABEI`) store the money you **owe**, so a spend raises it
 *    and a repayment lowers it.
 */
object DefaultAccountsAndLedgers {

    // ---- Ledger books ------------------------------------------------------

    const val DAILY_LEDGER_ID: Long = 1L
    const val TRAVEL_LEDGER_ID: Long = 2L

    /** Mirrors `AppSettings.activeLedgerId`'s default; the app always opens on a real ledger. */
    const val DEFAULT_LEDGER_ID: Long = DAILY_LEDGER_ID

    // ---- Accounts ----------------------------------------------------------

    const val ACCOUNT_WECHAT: Long = 1L
    const val ACCOUNT_ALIPAY: Long = 2L
    const val ACCOUNT_DEBIT_CARD: Long = 3L
    const val ACCOUNT_HUABEI: Long = 4L
    const val ACCOUNT_CASH: Long = 5L

    /** Fallback id used when a caller cannot resolve the active ledger (deleted / unknown id). */
    const val FALLBACK_LEDGER_ID: Long = DAILY_LEDGER_ID

    /** All built-in ledger books, in the exact id order 1..2. */
    val builtInLedgers: List<LedgerBook> = listOf(
        LedgerBook(
            id = DAILY_LEDGER_ID,
            name = "日常账本",
            description = "默认生活收支账本",
            iconName = "menu_book",
            colorHex = 0xFF00897B,
            isDefault = true
        ),
        LedgerBook(
            id = TRAVEL_LEDGER_ID,
            name = "旅行专项",
            description = "出差与旅行专项记录",
            iconName = "flight_takeoff",
            colorHex = 0xFF1E88E5,
            isDefault = false
        )
    )

    /**
     * All built-in accounts, in the exact id order 1..5.
     *
     * `sortOrder` follows the display order inside the account picker: the three everyday spend
     * sources first, then the credit line, then cash.
     */
    val builtInAccounts: List<Account> = listOf(
        Account(
            id = ACCOUNT_WECHAT,
            name = "微信零钱",
            type = AccountType.WECHAT,
            balanceCents = 0L,
            colorHex = 0xFF07C160,
            includeInNetWorth = true,
            sortOrder = 0
        ),
        Account(
            id = ACCOUNT_ALIPAY,
            name = "支付宝余额",
            type = AccountType.ALIPAY,
            balanceCents = 0L,
            colorHex = 0xFF1677FF,
            includeInNetWorth = true,
            sortOrder = 1
        ),
        Account(
            id = ACCOUNT_DEBIT_CARD,
            name = "默认储蓄卡",
            type = AccountType.DEBIT_CARD,
            balanceCents = 0L,
            colorHex = 0xFFD97706,
            includeInNetWorth = true,
            sortOrder = 2
        ),
        Account(
            id = ACCOUNT_HUABEI,
            name = "蚂蚁花呗",
            type = AccountType.HUABEI,
            balanceCents = 0L,
            creditLimitCents = 1000000L,
            colorHex = 0xFF0288D1,
            includeInNetWorth = true,
            sortOrder = 3
        ),
        Account(
            id = ACCOUNT_CASH,
            name = "现金钱包",
            type = AccountType.CASH,
            balanceCents = 0L,
            colorHex = 0xFF43A047,
            includeInNetWorth = true,
            sortOrder = 4
        )
    )

    /** O(1) lookup table for the ledger picker / repository fallbacks. */
    val builtInLedgerById: Map<Long, LedgerBook> = builtInLedgers.associateBy { it.id }

    /** O(1) lookup table for the account picker / balance synchroniser. */
    val builtInAccountById: Map<Long, Account> = builtInAccounts.associateBy { it.id }

    /** The ledger the app opens on; falls back to the daily book if the id was renamed away. */
    val defaultLedger: LedgerBook = requireNotNull(builtInLedgerById[DEFAULT_LEDGER_ID]) {
        "default ledger $DEFAULT_LEDGER_ID missing from builtInLedgers"
    }

    /** Account used to park anything whose `accountId` could not be resolved. */
    val fallbackAccount: Account = requireNotNull(builtInAccountById[ACCOUNT_WECHAT]) {
        "fallback account $ACCOUNT_WECHAT missing from builtInAccounts"
    }

    /** Resolves [ledgerId] against the built-ins, degrading to [defaultLedger]. */
    fun ledgerOrFallback(ledgerId: Long?): LedgerBook =
        ledgerId?.let { builtInLedgerById[it] } ?: defaultLedger

    /** Resolves [accountId] against the built-ins, degrading to [fallbackAccount]. */
    fun accountOrFallback(accountId: Long?): Account =
        accountId?.let { builtInAccountById[it] } ?: fallbackAccount
}
