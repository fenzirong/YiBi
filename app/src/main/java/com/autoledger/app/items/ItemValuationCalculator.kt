package com.autoledger.app.items

import com.autoledger.app.model.ItemCategoryStat
import com.autoledger.app.model.ItemMetrics
import com.autoledger.app.model.ItemPortfolioSummary
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.OwnedItem
import java.time.LocalDate

/**
 * 归物本的核心算账器：一件东西「每天花了我多少钱」。
 *
 * 纯 Kotlin，不依赖 `android.*`、Room、协程，因此可以直接跑 JVM 单测，也可以在预览 / 截图里
 * 反复调用而没有任何 I/O。
 *
 * 三条设计约定，读代码前先记住：
 *
 * 1. **只算钱，不算感情。** 所有金额都是 `Long` 分，除法一律**向下取整**：宁可少报一分钱，
 *    也不要在汇总里凭空多出一分。
 * 2. **时间是一等输入。** `todayEpochDay` 默认取系统当天，但永远可以被传进来 —— 这是唯一让
 *    「退役日冻结」「保修还剩几天」这类断言可测的方式，也顺带躲开了跨零点运行时结果漂移。
 * 3. **天数是包含两端的。** 3 月 1 日买、3 月 1 日算，算作 **1 天**，不是 0 天：那个 `+ 1L`
 *    不能省，否则当天买的东西一上手就是「除以 0 天」，或者显示成天价每日成本。
 *
 * 生活的语义都体现在 [ItemStatus] 的分支里：
 *
 * | 状态 | 天数怎么算 | 折旧 | 估值 |
 * |------|-----------|------|------|
 * | 服役中 / 闲置中 | 一路算到今天 | 按寿命比例，封顶 1.0 | 购买价按折旧折算 |
 * | 已退役 / 已出二手 | 冻结在退役日（缺省则今天） | 固定 1.0 | `0` |
 *
 * 「闲置」不冻结天数：东西还在手上、还占着地方、还在贬值，只是没在用而已。
 */
class ItemValuationCalculator {

    /**
     * 算一件东西的全部指标。
     *
     * @param item 待评估物品；[OwnedItem.status] 与 [OwnedItem.category] 决定折旧与冻结方式
     * @param todayEpochDay 「今天」的 epoch day，默认取系统当天；测试请显式传入
     */
    fun evaluateItem(
        item: OwnedItem,
        todayEpochDay: Long = LocalDate.now().toEpochDay()
    ): ItemMetrics {
        // 总投入 = 买价 + 配件 / 安装 / 延保这类「为了用它而额外花的钱」。
        val totalInputCents = item.purchasePriceCents + item.extraCostCents

        // 净成本 = 总投入 - 二手卖回来的钱。卖掉的钱如果比投入还多（收藏品涨价），净成本按 0 算，
        // 不产生「负成本」这种在图表上无法表达的东西。
        val netCostCents = (totalInputCents - item.resalePriceCents).coerceAtLeast(0L)

        val closed = item.isClosed()

        // 退役 / 出手的那一天，成本曲线就停住了：之后每多过一天都不该让「每天多少钱」继续变便宜。
        val endDay = if (closed) (item.retireEpochDay ?: todayEpochDay) else todayEpochDay

        // 含两端：购买当天已算 1 天，且永远不会出现 0 天（避免除零）。
        val serviceDays = (endDay - item.purchaseEpochDay + 1L).coerceAtLeast(1L)

        val dailyCostCents = netCostCents / serviceDays

        // 「按次打卡」：用了 N 次就摊到 N 次上；一次没用过时退回全部净成本 ——
        // 显示「每次 0 元」会让人误以为这东西不要钱。
        val perUseCostCents = if (item.usageCount > 0) netCostCents / item.usageCount else netCostCents

        // 寿命比例：品类自带默认寿命（数码 3 年、家电 6 年…），超过就封顶 1.0，不会出现负折旧。
        val depreciationRatio = if (closed) {
            1f
        } else {
            val lifespanDays = item.category.defaultLifespanDays.toFloat()
            (serviceDays.toFloat() / lifespanDays).coerceIn(0f, 1f)
        }

        // 估值只折购买价，不折配件钱：配件基本没有二手残值，摊进估值只会让数字虚高。
        val estimatedValueCents = if (closed) {
            0L
        } else {
            (item.purchasePriceCents * (1f - depreciationRatio)).toLong().coerceAtLeast(0L)
        }

        // 负数表示「已经过期 / 已经过保」，界面据此显示红色；这里不做裁剪，交给展示层决定。
        val warrantyDaysLeft = item.warrantyEndEpochDay?.let { it - todayEpochDay }
        val expiryDaysLeft = item.expiryEpochDay?.let { it - todayEpochDay }

        return ItemMetrics(
            item = item,
            totalInputCents = totalInputCents,
            netCostCents = netCostCents,
            serviceDays = serviceDays,
            dailyCostCents = dailyCostCents,
            perUseCostCents = perUseCostCents,
            estimatedValueCents = estimatedValueCents,
            depreciationRatio = depreciationRatio,
            warrantyDaysLeft = warrantyDaysLeft,
            expiryDaysLeft = expiryDaysLeft
        )
    }

    /**
     * 把整个归物本汇总成首页要显示的那几个数字。
     *
     * 空列表直接返回全零的 [ItemPortfolioSummary]（而不是抛异常或返回 null）：新用户的首页也要能渲染。
     *
     * 几个刻意的口径：
     *  - [ItemPortfolioSummary.combinedDailyCostCents] 只累加**在用 + 闲置**的物品。已经退役 / 出手的
     *    东西不再消耗「今天的钱」，把它们算进每日成本会让用户误以为开销始终没降下来。
     *  - [ItemPortfolioSummary.totalResaleCents] 是全部物品的二手成交价合计，与
     *    [ItemPortfolioSummary.totalNetCostCents] 里的抵减口径保持一致。
     *  - [ItemPortfolioSummary.warrantySoonCount] 只统计 `0..30` 天：已经过保的不再提醒（否则清单永远
     *    清不掉），30 天以外的现在提醒也没意义。
     *  - [ItemPortfolioSummary.expiringSoonCount] 只统计 `<= 15` 天，并且**包含已经过期**的部分，
     *    因为「已经过期」比「快过期」更需要被看见。
     *
     * @param items 全部物品（含已退役 / 已出手）
     * @param todayEpochDay 「今天」的 epoch day，默认取系统当天
     */
    fun summarizePortfolio(
        items: List<OwnedItem>,
        todayEpochDay: Long = LocalDate.now().toEpochDay()
    ): ItemPortfolioSummary {
        if (items.isEmpty()) return ItemPortfolioSummary()

        val itemMetrics = items.map { evaluateItem(it, todayEpochDay) }

        var inUseCount = 0
        var idleCount = 0
        var retiredCount = 0
        var totalPurchaseCents = 0L
        var totalEstimatedValueCents = 0L
        var totalNetCostCents = 0L
        var totalResaleCents = 0L
        var combinedDailyCostCents = 0L
        var expiringSoonCount = 0
        var warrantySoonCount = 0

        itemMetrics.forEach { metrics ->
            val item = metrics.item
            totalPurchaseCents += item.purchasePriceCents
            totalEstimatedValueCents += metrics.estimatedValueCents
            totalNetCostCents += metrics.netCostCents
            totalResaleCents += item.resalePriceCents

            when (item.status) {
                ItemStatus.IN_USE -> inUseCount++
                ItemStatus.IDLE -> idleCount++
                // 「退役」和「出手」对首页是同一件事：不再服役。合成一个数字，避免多一行没人看的统计。
                ItemStatus.RETIRED, ItemStatus.SOLD -> retiredCount++
            }

            if (item.isActive()) {
                combinedDailyCostCents += metrics.dailyCostCents

                val expiryDaysLeft = metrics.expiryDaysLeft
                if (expiryDaysLeft != null && expiryDaysLeft <= EXPIRING_SOON_DAYS) {
                    expiringSoonCount++
                }

                val warrantyDaysLeft = metrics.warrantyDaysLeft
                if (warrantyDaysLeft != null && warrantyDaysLeft in 0L..WARRANTY_SOON_DAYS) {
                    warrantySoonCount++
                }
            }
        }

        return ItemPortfolioSummary(
            totalCount = items.size,
            inUseCount = inUseCount,
            idleCount = idleCount,
            retiredCount = retiredCount,
            totalPurchaseCents = totalPurchaseCents,
            totalEstimatedValueCents = totalEstimatedValueCents,
            totalNetCostCents = totalNetCostCents,
            totalResaleCents = totalResaleCents,
            combinedDailyCostCents = combinedDailyCostCents,
            expiringSoonCount = expiringSoonCount,
            warrantySoonCount = warrantySoonCount,
            itemMetrics = itemMetrics,
            categoryStats = buildCategoryStats(itemMetrics, totalEstimatedValueCents)
        )
    }

    /**
     * 按品类聚合并**按估值降序**排。
     *
     * 降序是刻意的：用户真正想看到的是「我这些年最贵的其实是家电」，占比最高的一行应该在最上面。
     * 同估值（含全部为 0）时按品类枚举顺序兜底，保证每次渲染顺序稳定、不会在两帧之间跳来跳去。
     */
    private fun buildCategoryStats(
        itemMetrics: List<ItemMetrics>,
        totalEstimatedValueCents: Long
    ): List<ItemCategoryStat> = itemMetrics
        .groupBy { it.item.category }
        .map { (category, metricsInCategory) ->
            val totalValueCents = metricsInCategory.sumOf { it.estimatedValueCents }
            val percentage = if (totalEstimatedValueCents > 0L) {
                totalValueCents.toFloat() / totalEstimatedValueCents.toFloat() * 100f
            } else {
                0f
            }
            ItemCategoryStat(
                category = category,
                count = metricsInCategory.size,
                totalValueCents = totalValueCents,
                percentage = percentage
            )
        }
        .sortedWith(
            compareByDescending<ItemCategoryStat> { it.totalValueCents }
                .thenBy { it.category.ordinal }
        )

    /** 已经退出服役：成本曲线冻结、估值为 0。 */
    private fun OwnedItem.isClosed(): Boolean =
        status == ItemStatus.RETIRED || status == ItemStatus.SOLD

    /** 还在消耗「今天的钱」：服役中或闲置中。 */
    private fun OwnedItem.isActive(): Boolean =
        status == ItemStatus.IN_USE || status == ItemStatus.IDLE

    companion object {

        /** 保质期剩余天数在这个阈值以内就要提醒（含已过期）。 */
        const val EXPIRING_SOON_DAYS: Long = 15L

        /** 保修剩余天数落在这个区间才提醒：`0..30`，已过保的不再刷存在感。 */
        const val WARRANTY_SOON_DAYS: Long = 30L
    }
}
