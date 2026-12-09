package com.autoledger.app.items

import com.autoledger.app.model.ItemCategory
import com.autoledger.app.model.ItemCostMode
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.OwnedItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 归物本算账器的 JVM 单测。
 *
 * 所有用例都显式传 `todayEpochDay`，不碰 `LocalDate.now()`：
 *  - 断言与运行机器的时区、日期无关，凌晨跑 CI 也不会飘
 *  - 「退役后曲线冻结」这类用例必须能假装今天是三年后
 *
 * 基准日 [TODAY] = 20044。默认物品在 [TODAY] 之前 44 天买入，因此 `serviceDays` 恒为 45
 * （含两端：20044 - 20000 + 1 = 45）。45 天 / 180 天寿命 = 25%，这个比例在多处被复用。
 */
class ItemValuationCalculatorTest {

    private lateinit var calculator: ItemValuationCalculator

    @Before
    fun setUp() {
        calculator = ItemValuationCalculator()
    }

    // ------------------------------------------------------------------ 成本摊销（按天）

    @Test
    fun `daily cost divides net cost by inclusive service days`() {
        val item = ownedItem(purchasePriceCents = 90_000L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(45L, metrics.serviceDays)
        assertEquals(90_000L, metrics.totalInputCents)
        assertEquals(90_000L, metrics.netCostCents)
        assertEquals(2_000L, metrics.dailyCostCents)
    }

    @Test
    fun `purchase day itself counts as one day, never zero`() {
        val item = ownedItem(purchaseEpochDay = TODAY)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(1L, metrics.serviceDays)
        // 除零会让首日的「每天多少钱」直接崩掉或显示成天文数字，这里必须等于全额。
        assertEquals(90_000L, metrics.dailyCostCents)
    }

    @Test
    fun `one day old item counts two days`() {
        val item = ownedItem(purchaseEpochDay = TODAY - 1L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(2L, metrics.serviceDays)
    }

    @Test
    fun `integer division floors instead of rounding up`() {
        // 100000 / 45 = 2222.22…，向下取整是 2222；汇总里宁可少报一分钱也不能凭空多一分。
        val item = ownedItem(purchasePriceCents = 100_000L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(2_222L, metrics.dailyCostCents)
    }

    // ------------------------------------------------------------------ 按次打卡

    @Test
    fun `per use cost spreads net cost over check-ins`() {
        val item = ownedItem(purchasePriceCents = 90_000L, usageCount = 9)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(10_000L, metrics.perUseCostCents)
    }

    @Test
    fun `per use cost falls back to full net cost when never used`() {
        val item = ownedItem(purchasePriceCents = 90_000L, usageCount = 0)

        val metrics = calculator.evaluateItem(item, TODAY)

        // 显示「每次 0 元」会让人以为这东西不要钱，所以未使用时回到全额净成本。
        assertEquals(90_000L, metrics.perUseCostCents)
    }

    @Test
    fun `per use cost keeps flooring on uneven division`() {
        val item = ownedItem(purchasePriceCents = 100_000L, usageCount = 3)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(33_333L, metrics.perUseCostCents)
    }

    // ------------------------------------------------------------------ 额外成本与二手回血

    @Test
    fun `extra cost is folded into total input`() {
        val item = ownedItem(purchasePriceCents = 100_000L, extraCostCents = 20_000L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(120_000L, metrics.totalInputCents)
        assertEquals(120_000L, metrics.netCostCents)
        assertEquals(2_666L, metrics.dailyCostCents)
    }

    @Test
    fun `resale price is deducted from net cost`() {
        val item = ownedItem(
            purchasePriceCents = 100_000L,
            extraCostCents = 20_000L,
            resalePriceCents = 30_000L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(120_000L, metrics.totalInputCents)
        assertEquals(90_000L, metrics.netCostCents)
        assertEquals(2_000L, metrics.dailyCostCents)
        // 二手回血只影响成本，不影响估值口径里的「购买价」。
        assertEquals(100_000L, metrics.item.purchasePriceCents)
    }

    @Test
    fun `resale above total input never yields negative cost`() {
        val item = ownedItem(
            purchasePriceCents = 10_000L,
            extraCostCents = 0L,
            resalePriceCents = 50_000L,
            status = ItemStatus.SOLD,
            retireEpochDay = TODAY
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(0L, metrics.netCostCents)
        assertEquals(0L, metrics.dailyCostCents)
        assertEquals(0L, metrics.perUseCostCents)
    }

    // ------------------------------------------------------------------ 退役 / 出手后冻结

    @Test
    fun `retired item freezes service days at retirement day`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            purchaseEpochDay = 20_000L,
            status = ItemStatus.RETIRED,
            retireEpochDay = 20_029L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        // 20029 - 20000 + 1 = 30 天，锁死在退役当天。
        assertEquals(30L, metrics.serviceDays)
        assertEquals(3_000L, metrics.dailyCostCents)
    }

    @Test
    fun `retired item ignores later today values`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            purchaseEpochDay = 20_000L,
            status = ItemStatus.RETIRED,
            retireEpochDay = 20_029L
        )

        val atRetirement = calculator.evaluateItem(item, 20_030L)
        val threeYearsLater = calculator.evaluateItem(item, 21_000L)

        assertEquals(atRetirement.serviceDays, threeYearsLater.serviceDays)
        assertEquals(atRetirement.dailyCostCents, threeYearsLater.dailyCostCents)
    }

    @Test
    fun `sold item freezes the same way as retired`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            purchaseEpochDay = 20_000L,
            status = ItemStatus.SOLD,
            retireEpochDay = 20_029L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(30L, metrics.serviceDays)
        assertEquals(0L, metrics.estimatedValueCents)
    }

    @Test
    fun `closed item without retirement day falls back to today`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            purchaseEpochDay = 20_000L,
            status = ItemStatus.RETIRED,
            retireEpochDay = null
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(45L, metrics.serviceDays)
        assertEquals(2_000L, metrics.dailyCostCents)
    }

    @Test
    fun `idle item keeps accumulating days`() {
        val item = ownedItem(status = ItemStatus.IDLE)

        val metrics = calculator.evaluateItem(item, TODAY)

        // 闲置不冻结：东西还在手上、还在贬值，只是没在用。
        assertEquals(45L, metrics.serviceDays)
        assertEquals(2_000L, metrics.dailyCostCents)
    }

    // ------------------------------------------------------------------ 折旧与估值

    @Test
    fun `depreciation ratio tracks elapsed days against category lifespan`() {
        // 45 天 / 180 天（日用消耗）= 25%
        val item = ownedItem(purchasePriceCents = 90_000L, category = ItemCategory.DAILY)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(0.25f, metrics.depreciationRatio, 0.0001f)
        assertEquals(67_500L, metrics.estimatedValueCents)
    }

    @Test
    fun `depreciation ratio caps at one when outliving the lifespan`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            category = ItemCategory.DAILY,
            purchaseEpochDay = TODAY - 400L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(1f, metrics.depreciationRatio, 0.0001f)
        assertEquals(0L, metrics.estimatedValueCents)
    }

    @Test
    fun `depreciation ratio is fully depreciated for retired items`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            category = ItemCategory.DAILY,
            purchaseEpochDay = 20_000L,
            status = ItemStatus.RETIRED,
            retireEpochDay = 20_029L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(1f, metrics.depreciationRatio, 0.0001f)
        assertEquals(0L, metrics.estimatedValueCents)
    }

    @Test
    fun `half of lifespan leaves half the purchase price`() {
        val item = ownedItem(
            purchasePriceCents = 100_000L,
            category = ItemCategory.DAILY,
            purchaseEpochDay = TODAY - 89L
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(90L, metrics.serviceDays)
        assertEquals(0.5f, metrics.depreciationRatio, 0.0001f)
        assertEquals(50_000L, metrics.estimatedValueCents)
    }

    @Test
    fun `estimated value ignores extra cost and floors at zero`() {
        val item = ownedItem(
            purchasePriceCents = 90_000L,
            extraCostCents = 30_000L,
            category = ItemCategory.DAILY
        )

        val metrics = calculator.evaluateItem(item, TODAY)

        // 估值只折购买价：配件没有二手残值，摊进去只会让数字虚高。
        assertEquals(67_500L, metrics.estimatedValueCents)
        assertTrue(metrics.estimatedValueCents >= 0L)
    }

    // ------------------------------------------------------------------ 保修 / 保质期

    @Test
    fun `warranty and expiry are reported as remaining days`() {
        val item = ownedItem(warrantyEndEpochDay = 20_074L, expiryEpochDay = 20_054L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(30L, metrics.warrantyDaysLeft)
        assertEquals(10L, metrics.expiryDaysLeft)
    }

    @Test
    fun `missing warranty and expiry stay null`() {
        val item = ownedItem(warrantyEndEpochDay = null, expiryEpochDay = null)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertNull(metrics.warrantyDaysLeft)
        assertNull(metrics.expiryDaysLeft)
    }

    @Test
    fun `expired dates report negative days instead of null`() {
        val item = ownedItem(warrantyEndEpochDay = 20_000L, expiryEpochDay = 20_004L)

        val metrics = calculator.evaluateItem(item, TODAY)

        assertEquals(-44L, metrics.warrantyDaysLeft)
        assertEquals(-40L, metrics.expiryDaysLeft)
    }

    @Test
    fun `warranty alert includes day thirty and excludes day thirty one`() {
        val onBoundary = ownedItem(warrantyEndEpochDay = TODAY + 30L)
        val pastBoundary = ownedItem(warrantyEndEpochDay = TODAY + 31L)

        assertEquals(1, calculator.summarizePortfolio(listOf(onBoundary), TODAY).warrantySoonCount)
        assertEquals(0, calculator.summarizePortfolio(listOf(pastBoundary), TODAY).warrantySoonCount)
    }

    @Test
    fun `warranty alert excludes already expired items`() {
        val expired = ownedItem(warrantyEndEpochDay = TODAY - 1L)

        assertEquals(0, calculator.summarizePortfolio(listOf(expired), TODAY).warrantySoonCount)
    }

    @Test
    fun `expiry alert includes day fifteen and overdue items`() {
        val onBoundary = ownedItem(expiryEpochDay = TODAY + 15L)
        val overdue = ownedItem(expiryEpochDay = TODAY - 3L)
        val farAway = ownedItem(expiryEpochDay = TODAY + 16L)

        assertEquals(1, calculator.summarizePortfolio(listOf(onBoundary), TODAY).expiringSoonCount)
        // 「已经过期」比「快过期」更需要被看见，所以负数也计入。
        assertEquals(1, calculator.summarizePortfolio(listOf(overdue), TODAY).expiringSoonCount)
        assertEquals(0, calculator.summarizePortfolio(listOf(farAway), TODAY).expiringSoonCount)
    }

    @Test
    fun `alerts ignore retired items`() {
        val retired = ownedItem(
            status = ItemStatus.RETIRED,
            retireEpochDay = TODAY - 10L,
            warrantyEndEpochDay = TODAY + 5L,
            expiryEpochDay = TODAY + 5L
        )

        val summary = calculator.summarizePortfolio(listOf(retired), TODAY)

        assertEquals(0, summary.warrantySoonCount)
        assertEquals(0, summary.expiringSoonCount)
    }

    // ------------------------------------------------------------------ 组合汇总

    @Test
    fun `empty portfolio summarizes to zeros`() {
        val summary = calculator.summarizePortfolio(emptyList(), TODAY)

        assertEquals(0, summary.totalCount)
        assertEquals(0L, summary.totalPurchaseCents)
        assertEquals(0L, summary.totalEstimatedValueCents)
        assertEquals(0L, summary.combinedDailyCostCents)
        assertTrue(summary.itemMetrics.isEmpty())
        assertTrue(summary.categoryStats.isEmpty())
    }

    @Test
    fun `portfolio summarizes counts, money and daily burn`() {
        val summary = calculator.summarizePortfolio(portfolio(), TODAY)

        assertEquals(4, summary.totalCount)
        assertEquals(1, summary.inUseCount)
        assertEquals(1, summary.idleCount)
        // 退役 + 出手 合并成一个「不再服役」的数字。
        assertEquals(2, summary.retiredCount)

        assertEquals(220_000L, summary.totalPurchaseCents)
        assertEquals(112_500L, summary.totalEstimatedValueCents)
        assertEquals(195_000L, summary.totalNetCostCents)
        assertEquals(25_000L, summary.totalResaleCents)

        // 只有服役中 (2000) 与闲置中 (1333) 计入每日成本；退役 / 出手的不再消耗「今天的钱」。
        assertEquals(3_333L, summary.combinedDailyCostCents)

        assertEquals(1, summary.expiringSoonCount)
        assertEquals(1, summary.warrantySoonCount)
        assertEquals(4, summary.itemMetrics.size)
    }

    @Test
    fun `portfolio category stats are sorted by value descending`() {
        val summary = calculator.summarizePortfolio(portfolio(), TODAY)

        assertEquals(2, summary.categoryStats.size)

        val top = summary.categoryStats[0]
        assertEquals(ItemCategory.DAILY, top.category)
        assertEquals(2, top.count)
        assertEquals(112_500L, top.totalValueCents)
        assertEquals(100f, top.percentage, 0.01f)

        val bottom = summary.categoryStats[1]
        assertEquals(ItemCategory.DIGITAL, bottom.category)
        assertEquals(2, bottom.count)
        // 两件数码都已退役 / 出手，估值归零，但仍然出现在清单里。
        assertEquals(0L, bottom.totalValueCents)
        assertEquals(0f, bottom.percentage, 0.01f)
    }

    @Test
    fun `portfolio percentages stay zero when nothing has residual value`() {
        val retired = listOf(
            ownedItem(status = ItemStatus.RETIRED, retireEpochDay = TODAY - 1L),
            ownedItem(status = ItemStatus.SOLD, retireEpochDay = TODAY - 1L)
        )

        val summary = calculator.summarizePortfolio(retired, TODAY)

        assertEquals(0L, summary.totalEstimatedValueCents)
        assertTrue(summary.categoryStats.all { it.percentage == 0f })
    }

    @Test
    fun `portfolio keeps one metric row per item in input order`() {
        val items = portfolio()

        val summary = calculator.summarizePortfolio(items, TODAY)

        assertEquals(items.map { it.name }, summary.itemMetrics.map { it.item.name })
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * 组合样本：两件仍在服役（估值分别为 67500 / 45000），一件退役，一件已出手。
     *
     * 每一笔都挑成可以整除的数字，断言才不用带误差：
     *  - kindle：90000 / 45 天 = 2000 每天；45 / 180 = 25%，估值 67500
     *  - lamp：  60000 / 45 天 = 1333 每天（向下取整）；估值 45000
     *  - router：366 天，已退役 -> 估值 0
     *  - camera：501 天，净成本 15000（40000 - 25000），已出手 -> 估值 0
     */
    private fun portfolio(): List<OwnedItem> = listOf(
        ownedItem(
            name = "kindle",
            category = ItemCategory.DAILY,
            purchasePriceCents = 90_000L,
            purchaseEpochDay = TODAY - 44L,
            warrantyEndEpochDay = TODAY + 30L
        ),
        ownedItem(
            name = "lamp",
            category = ItemCategory.DAILY,
            status = ItemStatus.IDLE,
            purchasePriceCents = 60_000L,
            purchaseEpochDay = TODAY - 44L,
            expiryEpochDay = TODAY + 15L
        ),
        ownedItem(
            name = "router",
            category = ItemCategory.DIGITAL,
            status = ItemStatus.RETIRED,
            purchasePriceCents = 30_000L,
            purchaseEpochDay = 19_000L,
            retireEpochDay = 19_365L,
            warrantyEndEpochDay = 19_000L
        ),
        ownedItem(
            name = "camera",
            category = ItemCategory.DIGITAL,
            status = ItemStatus.SOLD,
            purchasePriceCents = 40_000L,
            resalePriceCents = 25_000L,
            purchaseEpochDay = 19_500L,
            retireEpochDay = 20_000L
        )
    )

    /** 构造一件默认「刚好 45 天」的物品，个别用例只覆盖自己关心的字段。 */
    private fun ownedItem(
        name: String = "测试物品",
        category: ItemCategory = ItemCategory.DAILY,
        status: ItemStatus = ItemStatus.IN_USE,
        costMode: ItemCostMode = ItemCostMode.BY_DAY,
        purchasePriceCents: Long = 90_000L,
        extraCostCents: Long = 0L,
        resalePriceCents: Long = 0L,
        purchaseEpochDay: Long = TODAY - 44L,
        retireEpochDay: Long? = null,
        warrantyEndEpochDay: Long? = null,
        expiryEpochDay: Long? = null,
        usageCount: Int = 0
    ): OwnedItem = OwnedItem(
        name = name,
        category = category,
        status = status,
        costMode = costMode,
        purchasePriceCents = purchasePriceCents,
        extraCostCents = extraCostCents,
        resalePriceCents = resalePriceCents,
        purchaseEpochDay = purchaseEpochDay,
        retireEpochDay = retireEpochDay,
        warrantyEndEpochDay = warrantyEndEpochDay,
        expiryEpochDay = expiryEpochDay,
        usageCount = usageCount
    )

    private companion object {

        /** 基准日：比默认购买日 (20000) 晚 44 天，因此默认 serviceDays = 45。 */
        const val TODAY = 20_044L
    }
}
