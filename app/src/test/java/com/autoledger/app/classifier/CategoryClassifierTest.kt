package com.autoledger.app.classifier

import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.Category
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.ParsedBill
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 三级分类器的单元测试：用户规则优先 / 内置词典 / 正则规则 / 类型兜底。
 */
class CategoryClassifierTest {

    private lateinit var classifier: CategoryClassifier
    private lateinit var categories: List<Category>

    @Before
    fun setUp() {
        classifier = CategoryClassifier()
        categories = buildCategories()
    }

    // ------------------------------------------------------------------ 第一级

    @Test
    fun `user rule with smaller priority wins`() {
        val rules = listOf(
            ClassificationRule(
                id = 1L,
                keyword = "瑞幸咖啡",
                matchType = RuleMatchType.CONTAINS,
                categoryId = CAT_ENTERTAINMENT,
                priority = 20
            ),
            ClassificationRule(
                id = 2L,
                keyword = "瑞幸咖啡",
                matchType = RuleMatchType.CONTAINS,
                categoryId = CAT_FINANCE,
                priority = 10
            )
        )

        val result = classifier.classify(bill("瑞幸咖啡"), categories, rules)

        assertEquals(CAT_FINANCE, result.categoryId)
        assertEquals("金融理财", result.categoryName)
        assertTrue(result.ruleDescription.contains("用户规则"))
    }

    @Test
    fun `user regex rule matches merchant`() {
        val rules = listOf(
            ClassificationRule(
                id = 3L,
                keyword = "美团.*外卖",
                matchType = RuleMatchType.REGEX,
                categoryId = CAT_OTHER_EXPENSE,
                priority = 1
            )
        )

        val result = classifier.classify(bill("美团外卖"), categories, rules)

        assertEquals(CAT_OTHER_EXPENSE, result.categoryId)
        assertTrue(result.ruleDescription.contains("正则"))
    }

    @Test
    fun `user exact rule matches whole merchant`() {
        val rules = listOf(
            ClassificationRule(
                id = 4L,
                keyword = "星巴克",
                matchType = RuleMatchType.EXACT,
                categoryId = CAT_EDUCATION,
                priority = 1
            )
        )

        assertEquals(CAT_EDUCATION, classifier.classify(bill("星巴克"), categories, rules).categoryId)
        // 「星巴克咖啡」不是精确相等，应落回内置词典的餐饮美食
        assertEquals(
            CAT_FOOD,
            classifier.classify(bill("星巴克咖啡"), categories, rules).categoryId
        )
    }

    @Test
    fun `user rule respects channel filter`() {
        val rules = listOf(
            ClassificationRule(
                id = 5L,
                keyword = "星巴克",
                matchType = RuleMatchType.CONTAINS,
                categoryId = CAT_SHOPPING,
                channelFilter = PaymentChannel.BANK_CARD,
                priority = 1
            )
        )

        val wechat = classifier.classify(bill("星巴克", channel = PaymentChannel.WECHAT), categories, rules)
        assertEquals(CAT_FOOD, wechat.categoryId)

        val bank = classifier.classify(bill("星巴克", channel = PaymentChannel.BANK_CARD), categories, rules)
        assertEquals(CAT_SHOPPING, bank.categoryId)
    }

    @Test
    fun `disabled user rule is ignored`() {
        val rules = listOf(
            ClassificationRule(
                id = 6L,
                keyword = "瑞幸咖啡",
                matchType = RuleMatchType.CONTAINS,
                categoryId = CAT_FINANCE,
                priority = 1,
                enabled = false
            )
        )

        assertEquals(CAT_FOOD, classifier.classify(bill("瑞幸咖啡"), categories, rules).categoryId)
    }

    // ------------------------------------------------------------------ 第二级

    @Test
    fun `built in dictionary classifies food brands`() {
        assertEquals(CAT_FOOD, classifier.classify(bill("瑞幸咖啡"), categories, emptyList()).categoryId)
        assertEquals(CAT_FOOD, classifier.classify(bill("蜜雪冰城"), categories, emptyList()).categoryId)
        assertEquals(CAT_FOOD, classifier.classify(bill("霸王茶姬"), categories, emptyList()).categoryId)
        assertEquals(CAT_FOOD, classifier.classify(bill("肯德基"), categories, emptyList()).categoryId)
    }

    @Test
    fun `built in dictionary classifies transport and shopping`() {
        assertEquals(CAT_TRANSPORT, classifier.classify(bill("滴滴出行"), categories, emptyList()).categoryId)
        assertEquals(CAT_TRANSPORT, classifier.classify(bill("12306"), categories, emptyList()).categoryId)
        assertEquals(CAT_TRANSPORT, classifier.classify(bill("中石化"), categories, emptyList()).categoryId)
        assertEquals(CAT_SHOPPING, classifier.classify(bill("京东"), categories, emptyList()).categoryId)
        assertEquals(CAT_SHOPPING, classifier.classify(bill("拼多多"), categories, emptyList()).categoryId)
        assertEquals(CAT_DAILY, classifier.classify(bill("山姆会员店"), categories, emptyList()).categoryId)
        assertEquals(CAT_DAILY, classifier.classify(bill("盒马"), categories, emptyList()).categoryId)
    }

    @Test
    fun `built in dictionary classifies utilities and telecom`() {
        assertEquals(CAT_HOUSING, classifier.classify(bill("国家电网"), categories, emptyList()).categoryId)
        assertEquals(CAT_TELECOM, classifier.classify(bill("中国移动"), categories, emptyList()).categoryId)
        assertEquals(CAT_MEDICAL, classifier.classify(bill("老百姓大药房"), categories, emptyList()).categoryId)
        assertEquals(CAT_ENTERTAINMENT, classifier.classify(bill("Steam"), categories, emptyList()).categoryId)
        assertEquals(CAT_ENTERTAINMENT, classifier.classify(bill("腾讯视频"), categories, emptyList()).categoryId)
    }

    @Test
    fun `income keywords map to income categories`() {
        assertEquals(
            CAT_SALARY,
            classifier.classify(bill("代发工资", type = TransactionType.INCOME), categories, emptyList()).categoryId
        )
        assertEquals(
            CAT_SALARY,
            classifier.classify(bill("报销", type = TransactionType.INCOME), categories, emptyList()).categoryId
        )
        assertEquals(
            CAT_REFUND,
            classifier.classify(bill("退款", type = TransactionType.INCOME), categories, emptyList()).categoryId
        )
        assertEquals(
            CAT_SIDE_INCOME,
            classifier.classify(bill("稿费", type = TransactionType.INCOME), categories, emptyList()).categoryId
        )
    }

    @Test
    fun `longest keyword wins for overlapping entries`() {
        // 「美团外卖」应命中餐饮美食，而不是被更短的词条抢先
        assertEquals(CAT_FOOD, classifier.classify(bill("美团外卖"), categories, emptyList()).categoryId)
        // 「余额宝转出」是自有账户搬运，应命中内部转账
        assertEquals(
            CAT_TRANSFER,
            classifier.classify(bill("余额宝转出", type = TransactionType.TRANSFER), categories, emptyList()).categoryId
        )
    }

    @Test
    fun `dictionary covers at least fifteen categories and one hundred fifty keywords`() {
        assertTrue(CategoryClassifier.COVERED_CATEGORY_NAMES.size >= 15)
        assertTrue(CategoryClassifier.BUILT_IN_RULE_COUNT >= 150)
    }

    // ------------------------------------------------------------------ 第三级

    @Test
    fun `unknown expense falls back to other expense`() {
        val result = classifier.classify(bill("某某不知名小店"), categories, emptyList())

        assertEquals(CAT_OTHER_EXPENSE, result.categoryId)
        assertEquals("其他支出", result.categoryName)
        assertTrue(result.ruleDescription.contains("类型兜底"))
    }

    @Test
    fun `unknown income falls back to other income`() {
        val result = classifier.classify(bill("陌生来款", type = TransactionType.INCOME), categories, emptyList())

        assertEquals(CAT_OTHER_INCOME, result.categoryId)
        assertEquals("其他收入", result.categoryName)
    }

    @Test
    fun `transfer falls back to internal transfer`() {
        val result = classifier.classify(bill("张三", type = TransactionType.TRANSFER), categories, emptyList())

        assertEquals(CAT_TRANSFER, result.categoryId)
        assertEquals("内部转账", result.categoryName)
    }

    @Test
    fun `empty category table returns virtual category`() {
        val result = classifier.classify(bill("瑞幸咖啡"), emptyList(), emptyList())

        assertEquals(CategoryClassifier.UNCATEGORIZED_ID, result.categoryId)
        assertEquals("其他支出", result.categoryName)
    }

    // ------------------------------------------------------------------ 夹具

    private fun bill(
        merchant: String,
        type: TransactionType = TransactionType.EXPENSE,
        channel: PaymentChannel = PaymentChannel.WECHAT,
        note: String = ""
    ): ParsedBill = ParsedBill(
        amountCents = 2000L,
        type = type,
        channel = channel,
        merchant = merchant,
        accountName = "微信零钱",
        cardLast4 = null,
        balanceCents = null,
        rawText = merchant,
        source = CaptureSource.NOTIFICATION,
        timestamp = 1_700_000_000_000L,
        confidence = 0.9f,
        note = note
    )

    private fun buildCategories(): List<Category> = listOf(
        category(CAT_FOOD, "餐饮美食", TransactionType.EXPENSE, 1),
        category(CAT_TRANSPORT, "交通出行", TransactionType.EXPENSE, 2),
        category(CAT_SHOPPING, "购物消费", TransactionType.EXPENSE, 3),
        category(CAT_DAILY, "日用百货", TransactionType.EXPENSE, 4),
        category(CAT_ENTERTAINMENT, "休闲娱乐", TransactionType.EXPENSE, 5),
        category(CAT_HOUSING, "居住缴费", TransactionType.EXPENSE, 6),
        category(CAT_MEDICAL, "医疗健康", TransactionType.EXPENSE, 7),
        category(CAT_TELECOM, "通讯网费", TransactionType.EXPENSE, 8),
        category(CAT_EDUCATION, "学习教育", TransactionType.EXPENSE, 9),
        category(CAT_FINANCE, "金融理财", TransactionType.EXPENSE, 10),
        category(CAT_SOCIAL, "人情往来", TransactionType.EXPENSE, 11),
        category(CAT_SALARY, "工资薪酬", TransactionType.INCOME, 12),
        category(CAT_SIDE_INCOME, "兼职理财", TransactionType.INCOME, 13),
        category(CAT_REFUND, "退款返现", TransactionType.INCOME, 14),
        category(CAT_TRANSFER, "内部转账", TransactionType.TRANSFER, 15),
        category(CAT_OTHER_EXPENSE, "其他支出", TransactionType.EXPENSE, 16),
        category(CAT_OTHER_INCOME, "其他收入", TransactionType.INCOME, 17)
    )

    private fun category(id: Long, name: String, type: TransactionType, order: Int): Category =
        Category(
            id = id,
            name = name,
            iconName = "category",
            colorHex = 0xFF607D8B,
            type = type,
            sortOrder = order,
            isBuiltIn = true
        )

    private companion object {
        const val CAT_FOOD = 1L
        const val CAT_TRANSPORT = 2L
        const val CAT_SHOPPING = 3L
        const val CAT_DAILY = 4L
        const val CAT_ENTERTAINMENT = 5L
        const val CAT_HOUSING = 6L
        const val CAT_MEDICAL = 7L
        const val CAT_TELECOM = 8L
        const val CAT_EDUCATION = 9L
        const val CAT_FINANCE = 10L
        const val CAT_SOCIAL = 11L
        const val CAT_SALARY = 12L
        const val CAT_SIDE_INCOME = 13L
        const val CAT_REFUND = 14L
        const val CAT_TRANSFER = 15L
        const val CAT_OTHER_EXPENSE = 16L
        const val CAT_OTHER_INCOME = 17L
    }
}
