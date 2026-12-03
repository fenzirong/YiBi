package com.autoledger.app.data

import com.autoledger.app.model.Category
import com.autoledger.app.model.TransactionType

/**
 * The seventeen built-in categories shipped with YiBi (一笔).
 *
 * Ids are hard-coded and must never change: persisted transactions, classification rules and the
 * CSV / statistics layers all key off them. Rows are seeded on first database creation
 * ([AutoLedgerDatabase] callback) and re-checked idempotently by
 * [LedgerRepository.ensureSeeded] so a wiped `categories` table heals itself.
 *
 * `sortOrder` follows the display order inside the category picker: expenses first (0..11),
 * then income (12..15), then transfers (16).
 */
object DefaultCategories {

    // ---- EXPENSE -----------------------------------------------------------

    const val EXPENSE_FOOD: Long = 1L
    const val EXPENSE_TRANSPORT: Long = 2L
    const val EXPENSE_SHOPPING: Long = 3L
    const val EXPENSE_DAILY_GOODS: Long = 4L
    const val EXPENSE_ENTERTAINMENT: Long = 5L
    const val EXPENSE_HOUSING: Long = 6L
    const val EXPENSE_MEDICAL: Long = 7L
    const val EXPENSE_TELECOM: Long = 8L
    const val EXPENSE_EDUCATION: Long = 9L
    const val EXPENSE_FINANCE: Long = 10L
    const val EXPENSE_SOCIAL: Long = 11L
    const val EXPENSE_OTHER: Long = 12L

    // ---- INCOME ------------------------------------------------------------

    const val INCOME_SALARY: Long = 13L
    const val INCOME_PARTTIME: Long = 14L
    const val INCOME_REFUND: Long = 15L
    const val INCOME_OTHER: Long = 16L

    // ---- TRANSFER ----------------------------------------------------------

    const val TRANSFER_INTERNAL: Long = 17L

    /** Fallback used when a stored transaction points at a deleted category. */
    const val FALLBACK_CATEGORY_ID: Long = EXPENSE_OTHER

    /** All built-in rows, in the exact id order 1..17. */
    val builtInCategories: List<Category> = listOf(
        // -- EXPENSE --------------------------------------------------------
        Category(
            id = EXPENSE_FOOD,
            name = "餐饮美食",
            iconName = "restaurant",
            colorHex = 0xFFFF7043,
            type = TransactionType.EXPENSE,
            sortOrder = 0,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_TRANSPORT,
            name = "交通出行",
            iconName = "directions_car",
            colorHex = 0xFF42A5F5,
            type = TransactionType.EXPENSE,
            sortOrder = 1,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_SHOPPING,
            name = "购物消费",
            iconName = "shopping_bag",
            colorHex = 0xFFAB47BC,
            type = TransactionType.EXPENSE,
            sortOrder = 2,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_DAILY_GOODS,
            name = "日用百货",
            iconName = "shopping_cart",
            colorHex = 0xFF26A69A,
            type = TransactionType.EXPENSE,
            sortOrder = 3,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_ENTERTAINMENT,
            name = "休闲娱乐",
            iconName = "sports_esports",
            colorHex = 0xFFEC407A,
            type = TransactionType.EXPENSE,
            sortOrder = 4,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_HOUSING,
            name = "居住缴费",
            iconName = "home",
            colorHex = 0xFF7E57C2,
            type = TransactionType.EXPENSE,
            sortOrder = 5,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_MEDICAL,
            name = "医疗健康",
            iconName = "local_hospital",
            colorHex = 0xFFEF5350,
            type = TransactionType.EXPENSE,
            sortOrder = 6,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_TELECOM,
            name = "通讯网费",
            iconName = "wifi",
            colorHex = 0xFF29B6F6,
            type = TransactionType.EXPENSE,
            sortOrder = 7,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_EDUCATION,
            name = "学习教育",
            iconName = "school",
            colorHex = 0xFF5C6BC0,
            type = TransactionType.EXPENSE,
            sortOrder = 8,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_FINANCE,
            name = "金融理财",
            iconName = "account_balance",
            colorHex = 0xFFFFA726,
            type = TransactionType.EXPENSE,
            sortOrder = 9,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_SOCIAL,
            name = "人情往来",
            iconName = "card_giftcard",
            colorHex = 0xFFFF8A65,
            type = TransactionType.EXPENSE,
            sortOrder = 10,
            isBuiltIn = true
        ),
        Category(
            id = EXPENSE_OTHER,
            name = "其他支出",
            iconName = "more_horiz",
            colorHex = 0xFF78909C,
            type = TransactionType.EXPENSE,
            sortOrder = 11,
            isBuiltIn = true
        ),

        // -- INCOME ---------------------------------------------------------
        Category(
            id = INCOME_SALARY,
            name = "工资薪酬",
            iconName = "payments",
            colorHex = 0xFF66BB6A,
            type = TransactionType.INCOME,
            sortOrder = 12,
            isBuiltIn = true
        ),
        Category(
            id = INCOME_PARTTIME,
            name = "兼职理财",
            iconName = "trending_up",
            colorHex = 0xFF26A69A,
            type = TransactionType.INCOME,
            sortOrder = 13,
            isBuiltIn = true
        ),
        Category(
            id = INCOME_REFUND,
            name = "退款返现",
            iconName = "replay",
            colorHex = 0xFF4DD0E1,
            type = TransactionType.INCOME,
            sortOrder = 14,
            isBuiltIn = true
        ),
        Category(
            id = INCOME_OTHER,
            name = "其他收入",
            iconName = "attach_money",
            colorHex = 0xFF9CCC65,
            type = TransactionType.INCOME,
            sortOrder = 15,
            isBuiltIn = true
        ),

        // -- TRANSFER -------------------------------------------------------
        Category(
            id = TRANSFER_INTERNAL,
            name = "内部转账",
            iconName = "swap_horiz",
            colorHex = 0xFF8D6E63,
            type = TransactionType.TRANSFER,
            sortOrder = 16,
            isBuiltIn = true
        )
    )

    /** O(1) lookup table for the classification pipeline. */
    val builtInById: Map<Long, Category> = builtInCategories.associateBy { it.id }

    /** Category used to park anything the classifier could not resolve. */
    val fallback: Category = requireNotNull(builtInById[FALLBACK_CATEGORY_ID]) {
        "fallback category $FALLBACK_CATEGORY_ID missing from builtInCategories"
    }

    /** Built-in rows for one [TransactionType], in display order. */
    fun forType(type: TransactionType): List<Category> = builtInCategories.filter { it.type == type }
}
