package com.autoledger.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.app.model.CategoryStat
import com.autoledger.app.model.ItemCategory
import com.autoledger.app.model.ItemCategoryStat
import com.autoledger.app.model.ItemCostMode
import com.autoledger.app.model.ItemMetrics
import com.autoledger.app.model.ItemPortfolioSummary
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.OwnedItem
import com.autoledger.app.model.WishItem
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.ConvertWishDialog
import com.autoledger.app.ui.components.DonutChart
import com.autoledger.app.ui.components.EmptyState
import com.autoledger.app.ui.components.ItemEditorDialog
import com.autoledger.app.ui.components.LegendRow
import com.autoledger.app.ui.components.SelectableChip
import com.autoledger.app.ui.components.ShareBar
import com.autoledger.app.ui.components.WishEditorDialog
import com.autoledger.app.ui.components.categoryIconFor
import com.autoledger.app.ui.components.colorFromHex
import com.autoledger.app.ui.components.decodeItemPhotoThumb
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import com.autoledger.app.ui.components.formatCentsWithSymbol
import com.autoledger.app.ui.components.formatEpochDayCompact
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.LocalYiBiPalette
import com.autoledger.app.ui.theme.TransferSlate
import com.autoledger.app.ui.theme.WarmAccent
import java.time.LocalDate
import kotlin.math.abs

/**
 * 归物本 tab: 实物资产组合、日均成本、收纳位置、保修/有效期提醒、心愿冷静期。
 *
 * 四个子页面共用一张 hero 与一套筛选状态：
 *  - 全部物品：搜索（名称 / 品牌 / 位置 / 标签）+ 状态与分类筛选 + 物品卡片（含 +1 打卡）；
 *  - 按位置找物：按 `storageLocation` 分组，找东西只花 1 秒；
 *  - 心愿单：冷静期倒计时 + 心动指数 + 一键拔草；
 *  - 物品统计：品类估值环图 + 品类排序 + 日均成本最高 / 最划算。
 *
 * 所有金额都是 `Long` 分，日期都是 `epochDay`；换算只发生在显示层。
 */

private enum class ItemPane(val label: String) {
    ALL("全部物品"),
    LOCATION("按位置找物"),
    WISH("心愿单"),
    STATS("物品统计")
}

/** 保修 / 有效期提前多少天开始提醒。 */
private const val ALERT_WINDOW_DAYS = 30L

private const val NO_LOCATION_LABEL = "未设置位置"

@Composable
fun ItemsScreen(
    state: MainUiState,
    onSaveOwnedItem: (OwnedItem, Boolean) -> Unit,
    onDeleteOwnedItem: (Long) -> Unit,
    onCheckInOwnedItem: (Long) -> Unit,
    onRetireOrSellOwnedItem: (OwnedItem, ItemStatus, Long, Long, Boolean) -> Unit,
    onSaveWishItem: (WishItem) -> Unit,
    onDeleteWishItem: (Long) -> Unit,
    onConvertWishToOwnedItem: (WishItem, Long, String, Boolean) -> Unit,
    onCopyItemPhoto: (Uri) -> String?
) {
    val summary = state.itemPortfolio
    val ownedItems = state.ownedItems
    val wishItems = state.wishItems
    val today = remember { LocalDate.now().toEpochDay() }

    val metricsById = remember(summary.itemMetrics) {
        summary.itemMetrics.associateBy { it.item.id }
    }

    var paneIndex by rememberSaveable { mutableStateOf(0) }
    val pane = ItemPane.values()[paneIndex.coerceIn(0, ItemPane.values().lastIndex)]
    var query by rememberSaveable { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf<ItemStatus?>(null) }
    var categoryFilter by remember { mutableStateOf<ItemCategory?>(null) }
    var alertMode by rememberSaveable { mutableStateOf(false) }

    var editorVisible by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<OwnedItem?>(null) }
    var wishEditorVisible by remember { mutableStateOf(false) }
    var editingWish by remember { mutableStateOf<WishItem?>(null) }
    var convertingWish by remember { mutableStateOf<WishItem?>(null) }

    val openNewItem: () -> Unit = {
        editingItem = null
        editorVisible = true
    }
    val openItem: (OwnedItem) -> Unit = { target ->
        editingItem = target
        editorVisible = true
    }

    val visibleItems = remember(ownedItems, metricsById, query, statusFilter, categoryFilter, alertMode) {
        ownedItems
            .filter { item ->
                val metrics = metricsById[item.id]
                val alertHit = !alertMode || isAlertMetric(metrics)
                val textHit = query.isBlank() || matchesItemQuery(item, query)
                val statusHit = statusFilter == null || item.status == statusFilter
                val categoryHit = categoryFilter == null || item.category == categoryFilter
                alertHit && textHit && statusHit && categoryHit
            }
            .sortedWith(
                compareBy<OwnedItem> { statusRank(it.status) }
                    .thenByDescending { it.purchasePriceCents }
            )
    }

    val alertCount = summary.warrantySoonCount + summary.expiringSoonCount

    val locationGroups = remember(ownedItems) {
        ownedItems
            .filter { it.status == ItemStatus.IN_USE || it.status == ItemStatus.IDLE }
            .groupBy { it.storageLocation.trim().ifBlank { NO_LOCATION_LABEL } }
            .toList()
            .sortedBy { entry -> entry.first }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 120.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "1 秒找到每件东西",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    modifier = Modifier.clickable { openNewItem() },
                    shape = RoundedCornerShape(percent = 50),
                    color = MaterialTheme.colorScheme.primary,
                    shadowElevation = 2.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "归物",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(10.dp)) }

        item { BelongingsHero(summary = summary) }

        if (alertCount > 0) {
            item { Spacer(Modifier.height(12.dp)) }
            item {
                ItemAlertBanner(
                    warrantyCount = summary.warrantySoonCount,
                    expiryCount = summary.expiringSoonCount,
                    active = alertMode,
                    onClick = {
                        alertMode = !alertMode
                        if (alertMode) {
                            paneIndex = ItemPane.ALL.ordinal
                            statusFilter = null
                            categoryFilter = null
                            query = ""
                        }
                    }
                )
            }
        }

        item { Spacer(Modifier.height(14.dp)) }
        item { PanePillRow(selectedIndex = paneIndex, onSelect = { paneIndex = it }) }
        item { Spacer(Modifier.height(12.dp)) }

        when (pane) {
            ItemPane.ALL -> {
                item { ItemSearchField(query = query, onQueryChange = { query = it }) }
                item { Spacer(Modifier.height(10.dp)) }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectableChip(
                            text = "全部状态",
                            selected = statusFilter == null,
                            onClick = { statusFilter = null }
                        )
                        ItemStatus.values().forEach { option ->
                            SelectableChip(
                                text = option.displayName,
                                selected = statusFilter == option,
                                onClick = {
                                    statusFilter = if (statusFilter == option) null else option
                                }
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(8.dp)) }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectableChip(
                            text = "全部分类",
                            selected = categoryFilter == null,
                            onClick = { categoryFilter = null }
                        )
                        ItemCategory.values().forEach { option ->
                            SelectableChip(
                                text = option.displayName,
                                selected = categoryFilter == option,
                                onClick = {
                                    categoryFilter =
                                        if (categoryFilter == option) null else option
                                },
                                accent = colorFromHex(option.colorHex)
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }

                if (visibleItems.isEmpty()) {
                    item {
                        EmptyState(
                            icon = Icons.Rounded.Search,
                            title = if (alertMode) "没有临近到期的物品" else "还没记录物品",
                            message = if (alertMode) {
                                "近 30 天没有保修或有效期到期的东西，安心用。"
                            } else {
                                "记一件东西，就能看到它每天花掉几块钱，也能记住它放在哪。"
                            },
                            actionLabel = if (alertMode) null else "记第一件归物",
                            onAction = if (alertMode) null else openNewItem
                        )
                    }
                } else {
                    items(items = visibleItems, key = { item -> "item-${item.id}" }) { item ->
                        ItemCard(
                            item = item,
                            metrics = metricsById[item.id],
                            onCheckIn = { onCheckInOwnedItem(item.id) },
                            onClick = { openItem(item) }
                        )
                    }
                }
            }

            ItemPane.LOCATION -> {
                if (locationGroups.isEmpty()) {
                    item {
                        EmptyState(
                            icon = Icons.Rounded.Search,
                            title = "还没有在用的物品",
                            message = "记下物品和它的位置，「书房抽屉里那根线在哪」这种问题就没了。",
                            actionLabel = "记一件归物",
                            onAction = openNewItem
                        )
                    }
                } else {
                    items(items = locationGroups, key = { entry -> "loc-${entry.first}" }) { entry ->
                        LocationGroupCard(
                            location = entry.first,
                            rows = entry.second,
                            metricsById = metricsById,
                            onCheckIn = onCheckInOwnedItem,
                            onClick = openItem
                        )
                    }
                }
            }

            ItemPane.WISH -> {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${wishItems.size} 个心愿 · 冷静期是唯一的闸门",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            modifier = Modifier.clickable {
                                editingWish = null
                                wishEditorVisible = true
                            },
                            shape = RoundedCornerShape(percent = 50),
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)
                            )
                        ) {
                            Text(
                                text = "+ 添心愿",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(10.dp)) }

                if (wishItems.isEmpty()) {
                    item {
                        EmptyState(
                            icon = Icons.Rounded.Star,
                            title = "心愿单是空的",
                            message = "想买又犹豫的东西先写进来，过了冷静期还在想，再拔草。",
                            actionLabel = "添加第一个心愿",
                            onAction = {
                                editingWish = null
                                wishEditorVisible = true
                            }
                        )
                    }
                } else {
                    items(items = wishItems, key = { wish -> "wish-${wish.id}" }) { wish ->
                        WishCard(
                            wish = wish,
                            todayEpochDay = today,
                            onConvert = { convertingWish = wish },
                            onDelete = { onDeleteWishItem(wish.id) },
                            onEdit = {
                                editingWish = wish
                                wishEditorVisible = true
                            }
                        )
                    }
                }
            }

            ItemPane.STATS -> {
                item { ItemStatsOverview(summary = summary) }
                item { Spacer(Modifier.height(12.dp)) }
                item { ItemDailyCostLeaders(metrics = summary.itemMetrics) }
            }
        }
    }

    if (editorVisible) {
        ItemEditorDialog(
            initial = editingItem,
            onCopyPhoto = onCopyItemPhoto,
            onSave = { item, syncExpense ->
                onSaveOwnedItem(item, syncExpense)
                editorVisible = false
                editingItem = null
            },
            onRetireOrSell = { item, newStatus, resaleCents, retireEpochDay, recordIncome ->
                onRetireOrSellOwnedItem(item, newStatus, resaleCents, retireEpochDay, recordIncome)
                editorVisible = false
                editingItem = null
            },
            onDelete = { id ->
                onDeleteOwnedItem(id)
                editorVisible = false
                editingItem = null
            },
            onDismiss = {
                editorVisible = false
                editingItem = null
            }
        )
    }

    if (wishEditorVisible) {
        WishEditorDialog(
            initial = editingWish,
            onSave = { wish ->
                onSaveWishItem(wish)
                wishEditorVisible = false
                editingWish = null
            },
            onDelete = { id ->
                onDeleteWishItem(id)
                wishEditorVisible = false
                editingWish = null
            },
            onDismiss = {
                wishEditorVisible = false
                editingWish = null
            }
        )
    }

    val pendingConvert = convertingWish
    if (pendingConvert != null) {
        ConvertWishDialog(
            wish = pendingConvert,
            onConfirm = { priceCents, location, syncExpense ->
                onConvertWishToOwnedItem(pendingConvert, priceCents, location, syncExpense)
                convertingWish = null
            },
            onDismiss = { convertingWish = null }
        )
    }
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

private fun statusRank(status: ItemStatus): Int = when (status) {
    ItemStatus.IN_USE -> 0
    ItemStatus.IDLE -> 1
    ItemStatus.SOLD -> 2
    ItemStatus.RETIRED -> 3
}

private fun statusTint(status: ItemStatus): Color = when (status) {
    ItemStatus.IN_USE -> IncomeGreen
    ItemStatus.IDLE -> WarmAccent
    ItemStatus.SOLD -> Color(0xFF5B8DEF)
    ItemStatus.RETIRED -> TransferSlate
}

private fun matchesItemQuery(item: OwnedItem, query: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    if (item.name.lowercase().contains(needle)) return true
    if (item.brand.lowercase().contains(needle)) return true
    if (item.storageLocation.lowercase().contains(needle)) return true
    if (item.tags.any { tag -> tag.lowercase().contains(needle) }) return true
    if (item.note.lowercase().contains(needle)) return true
    return item.category.displayName.lowercase().contains(needle)
}

private fun isAlertMetric(metrics: ItemMetrics?): Boolean {
    if (metrics == null) return false
    val warranty = metrics.warrantyDaysLeft
    val expiry = metrics.expiryDaysLeft
    val warrantyHit = warranty != null && warranty in 0..ALERT_WINDOW_DAYS
    val expiryHit = expiry != null && expiry in 0..ALERT_WINDOW_DAYS
    return warrantyHit || expiryHit
}

private fun warrantyChipText(daysLeft: Long): String = when {
    daysLeft < 0L -> "保修已过 ${abs(daysLeft)} 天"
    daysLeft == 0L -> "保修今天到期"
    else -> "保修剩 $daysLeft 天"
}

private fun expiryChipText(daysLeft: Long): String = when {
    daysLeft < 0L -> "已过期 ${abs(daysLeft)} 天"
    daysLeft == 0L -> "今天到期"
    else -> "有效期剩 $daysLeft 天"
}

private fun costHeadline(item: OwnedItem, metrics: ItemMetrics?): String {
    val serviceDays = metrics?.serviceDays ?: 0L
    val daily = metrics?.dailyCostCents ?: 0L
    val perUse = metrics?.perUseCostCents ?: 0L
    return if (item.costMode == ItemCostMode.BY_USE) {
        "打卡 ${item.usageCount} 次 · 次均 ${formatCentsWithSymbol(perUse)}/次"
    } else {
        "服役 $serviceDays 天 · 日均 ${formatCentsWithSymbol(daily)}/天"
    }
}

// ---------------------------------------------------------------------------
// Hero
// ---------------------------------------------------------------------------

/** 归物本 hero：实物估值 + 全屋日均成本，一块深玉石上把「值多少」「每天花多少」一起说完。 */
@Composable
private fun BelongingsHero(summary: ItemPortfolioSummary) {
    val palette = LocalYiBiPalette.current
    val gradient = Brush.linearGradient(listOf(palette.heroStart, palette.heroEnd))
    val onCard = Color.White
    val gold = palette.accentGold

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(gradient)
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Text(
            text = "实物估值 (CNY)",
            style = MaterialTheme.typography.labelLarge,
            color = gold
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "¥",
                style = MaterialTheme.typography.titleMedium.tnum(),
                color = onCard.copy(alpha = 0.90f),
                modifier = Modifier.padding(bottom = 4.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                text = formatCentsGrouped(summary.totalEstimatedValueCents),
                style = MaterialTheme.typography.displaySmall.tnum(),
                fontWeight = FontWeight.Bold,
                color = onCard,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HeroPanel(
                label = "购入总值",
                value = "¥" + formatCentsGrouped(summary.totalPurchaseCents),
                modifier = Modifier.weight(1f)
            )
            HeroPanel(
                label = "二手回血",
                value = "¥" + formatCentsGrouped(summary.totalResaleCents),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(onCard.copy(alpha = 0.14f))
        )
        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.Bottom) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "全屋日均成本",
                    style = MaterialTheme.typography.labelSmall,
                    color = onCard.copy(alpha = 0.74f)
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = "¥" + formatCents(summary.combinedDailyCostCents),
                        style = MaterialTheme.typography.headlineSmall.tnum(),
                        fontWeight = FontWeight.Bold,
                        color = gold,
                        maxLines = 1
                    )
                    Text(
                        text = " / 天",
                        style = MaterialTheme.typography.labelMedium,
                        color = gold.copy(alpha = 0.80f),
                        modifier = Modifier.padding(bottom = 2.dp)
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "净成本",
                    style = MaterialTheme.typography.labelSmall,
                    color = onCard.copy(alpha = 0.74f)
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "¥" + formatCentsGrouped(summary.totalNetCostCents),
                    style = MaterialTheme.typography.titleMedium.tnum(),
                    fontWeight = FontWeight.SemiBold,
                    color = onCard,
                    maxLines = 1
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(percent = 50),
            color = onCard.copy(alpha = 0.12f)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CountPillDot(color = IncomeGreen)
                Text(
                    text = "服役 ${summary.inUseCount}",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = onCard
                )
                CountPillDot(color = WarmAccent)
                Text(
                    text = "闲置 ${summary.idleCount}",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = onCard
                )
                CountPillDot(color = Color.White.copy(alpha = 0.55f))
                Text(
                    text = "退役 ${summary.retiredCount}",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = onCard.copy(alpha = 0.88f)
                )
            }
        }
    }
}

@Composable
private fun CountPillDot(color: Color) {
    Box(
        modifier = Modifier
            .padding(start = 6.dp, end = 4.dp)
            .size(5.dp)
            .background(color, CircleShape)
    )
}

/** 半透明子面板（hero 内部）。 */
@Composable
private fun HeroPanel(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = Color.White.copy(alpha = 0.10f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.72f)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.tnum(),
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 保修 / 有效期提醒
// ---------------------------------------------------------------------------

/** 暖琥珀提醒条：保修或有效期临近时出现，点一下就把列表筛成「该处理的那几件」。 */
@Composable
private fun ItemAlertBanner(
    warrantyCount: Int,
    expiryCount: Int,
    active: Boolean,
    onClick: () -> Unit
) {
    val tint = WarmAccent
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(20.dp),
        color = tint.copy(alpha = if (active) 0.20f else 0.11f),
        border = BorderStroke(1.dp, tint.copy(alpha = if (active) 0.66f else 0.34f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(tint.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.NotificationsActive,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(Modifier.width(11.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "保修 / 有效期提醒",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = tint
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = buildAlertMessage(warrantyCount, expiryCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = tint.copy(alpha = 0.86f)
                )
            }
            Text(
                text = if (active) "取消筛选" else "只看这些",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tint
            )
        }
    }
}

private fun buildAlertMessage(warrantyCount: Int, expiryCount: Int): String {
    val parts = mutableListOf<String>()
    if (warrantyCount > 0) parts.add("$warrantyCount 件保修将到期")
    if (expiryCount > 0) parts.add("$expiryCount 件有效期将到")
    if (parts.isEmpty()) return "一切安好"
    return parts.joinToString(" · ") + "，趁早用掉或送修"
}

// ---------------------------------------------------------------------------
// 子模式 / 搜索
// ---------------------------------------------------------------------------

@Composable
private fun PanePillRow(selectedIndex: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ItemPane.values().forEachIndexed { index, pane ->
            SelectableChip(
                text = pane.label,
                selected = index == selectedIndex,
                onClick = { onSelect(index) }
            )
        }
    }
}

@Composable
private fun ItemSearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.take(30)) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        placeholder = { Text("搜名称、品牌、收纳位置或标签") },
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(19.dp)
            )
        },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除搜索",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    )
}

// ---------------------------------------------------------------------------
// 物品卡片
// ---------------------------------------------------------------------------

@Composable
private fun ItemThumb(item: OwnedItem, size: Int = 52) {
    val tint = colorFromHex(item.category.colorHex)
    val shape = RoundedCornerShape(15.dp)
    val bitmap = remember(item.photoPath) { decodeItemPhotoThumb(item.photoPath) }
    val dimension = size.dp

    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(dimension)
                .clip(shape)
                .border(1.dp, tint.copy(alpha = 0.22f), shape)
        )
    } else {
        Box(
            modifier = Modifier
                .size(dimension)
                .background(
                    brush = Brush.verticalGradient(
                        listOf(tint.copy(alpha = 0.22f), tint.copy(alpha = 0.07f))
                    ),
                    shape = shape
                )
                .border(1.dp, tint.copy(alpha = 0.20f), shape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = categoryIconFor(item.category.iconName),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(dimension * 0.46f)
            )
        }
    }
}

@Composable
private fun StatusPill(status: ItemStatus) {
    val tint = statusTint(status)
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f))
    ) {
        Text(
            text = status.displayName,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = tint,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun ItemCard(
    item: OwnedItem,
    metrics: ItemMetrics?,
    onCheckIn: () -> Unit,
    onClick: () -> Unit
) {
    val warrantyDays = metrics?.warrantyDaysLeft
    val expiryDays = metrics?.expiryDaysLeft
    val activeItem = item.status == ItemStatus.IN_USE || item.status == ItemStatus.IDLE

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 14.dp, vertical = 13.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ItemThumb(item = item)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = item.name.ifBlank { "未命名物品" },
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(6.dp))
                        StatusPill(status = item.status)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append(item.category.displayName)
                            if (item.brand.isNotBlank()) append(" · ${item.brand}")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = costHeadline(item, metrics),
                        style = MaterialTheme.typography.labelLarge.tnum(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (activeItem) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier.clickable { onCheckIn() },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "+1 打卡",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)
                        )
                    }
                }
            }

            val hasLocation = item.storageLocation.isNotBlank()
            val hasWarranty = warrantyDays != null
            val hasExpiry = expiryDays != null
            if (hasLocation || hasWarranty || hasExpiry) {
                Spacer(Modifier.height(9.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasLocation) {
                        InfoChip(
                            text = "📍${item.storageLocation}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (hasWarranty) {
                        val days = warrantyDays ?: 0L
                        InfoChip(
                            text = warrantyChipText(days),
                            tint = if (days in 0..ALERT_WINDOW_DAYS) {
                                WarmAccent
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (hasExpiry) Spacer(Modifier.width(6.dp))
                    }
                    if (hasExpiry) {
                        val days = expiryDays ?: 0L
                        InfoChip(
                            text = expiryChipText(days),
                            tint = if (days in 0..ALERT_WINDOW_DAYS) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }
    }
}

/** 极轻的信息 chip（位置 / 保修 / 有效期），只有底色没有边框，免得卡片变嘈杂。 */
@Composable
private fun InfoChip(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = tint.copy(alpha = 0.10f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// 按位置找物
// ---------------------------------------------------------------------------

@Composable
private fun LocationGroupCard(
    location: String,
    rows: List<OwnedItem>,
    metricsById: Map<Long, ItemMetrics>,
    onCheckIn: (Long) -> Unit,
    onClick: (OwnedItem) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = "📍", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = location,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${rows.size} 件",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(10.dp))
            rows.forEachIndexed { index, item ->
                if (index > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 7.dp)
                            .height(1.dp)
                            .background(
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            )
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onClick(item) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ItemThumb(item = item, size = 34)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name.ifBlank { "未命名物品" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = costHeadline(item, metricsById[item.id]),
                            style = MaterialTheme.typography.labelSmall.tnum(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        modifier = Modifier.clickable { onCheckIn(item.id) },
                        shape = RoundedCornerShape(11.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "+1",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 心愿单
// ---------------------------------------------------------------------------

@Composable
private fun WishCard(
    wish: WishItem,
    todayEpochDay: Long,
    onConvert: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit
) {
    val elapsed = todayEpochDay - wish.createdEpochDay
    val remaining = wish.coolingDays.toLong() - elapsed
    val cooling = remaining > 0L
    val tint = if (cooling) WarmAccent else IncomeGreen

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onEdit() }
                .padding(horizontal = 15.dp, vertical = 13.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = wish.name.ifBlank { "未命名心愿" },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        (1..5).forEach { level ->
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = null,
                                tint = if (level <= wish.desireLevel) {
                                    WarmAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
                                },
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = wish.category.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = "¥" + formatCentsGrouped(wish.estimatedPriceCents),
                    style = MaterialTheme.typography.titleMedium.tnum(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }

            Spacer(Modifier.height(9.dp))
            Surface(
                shape = RoundedCornerShape(percent = 50),
                color = tint.copy(alpha = 0.11f)
            ) {
                Text(
                    text = if (cooling) {
                        "冷静期还剩 $remaining 天 · " +
                            "${formatEpochDayCompact(wish.createdEpochDay + wish.coolingDays)} 到期"
                    } else {
                        "已过冷静期 · 可理性评估"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = tint,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }

            if (wish.note.isNotBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(
                    text = wish.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.height(11.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    modifier = Modifier.clickable { onConvert() },
                    shape = RoundedCornerShape(13.dp),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = "拔草入库",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    modifier = Modifier.clickable { onDelete() },
                    shape = RoundedCornerShape(13.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Text(
                        text = "放弃",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    text = "已忍 $elapsed 天",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 物品统计
// ---------------------------------------------------------------------------

@Composable
private fun ItemStatsOverview(summary: ItemPortfolioSummary) {
    val donutStats: List<CategoryStat> = remember(summary.categoryStats) {
        summary.categoryStats.map { stat ->
            CategoryStat(
                categoryId = stat.category.ordinal.toLong(),
                categoryName = stat.category.displayName,
                colorHex = stat.category.colorHex,
                iconName = stat.category.iconName,
                amountCents = stat.totalValueCents,
                percentage = stat.percentage,
                count = stat.count
            )
        }
    }
    val ranked: List<ItemCategoryStat> = remember(summary.categoryStats) {
        summary.categoryStats.sortedByDescending { it.totalValueCents }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "品类估值构成",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${summary.totalCount} 件物品 · 估值按使用年限折旧估算",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp)
                )
                Spacer(Modifier.height(14.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp),
                    contentAlignment = Alignment.Center
                ) {
                    DonutChart(
                        stats = donutStats,
                        totalCents = summary.totalEstimatedValueCents,
                        centerLabel = "实物估值",
                        modifier = Modifier.size(176.dp)
                    )
                }
                if (ranked.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    ranked.forEach { stat ->
                        LegendRow(
                            colorHex = stat.category.colorHex,
                            label = stat.category.displayName,
                            amountText = "¥" + formatCentsGrouped(stat.totalValueCents),
                            percentText = "${(stat.percentage * 100f).toInt()}%",
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                        Spacer(Modifier.height(5.dp))
                        ShareBar(
                            fraction = stat.percentage,
                            color = colorFromHex(stat.category.colorHex)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ItemDailyCostLeaders(metrics: List<ItemMetrics>) {
    val usable = remember(metrics) { metrics.filter { it.serviceDays > 0L } }
    val priciest = remember(usable) {
        usable.sortedByDescending { it.dailyCostCents }.take(3)
    }
    val cheapest = remember(usable) {
        usable.filter { it.dailyCostCents > 0L }.sortedBy { it.dailyCostCents }.take(3)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
            )
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "日均成本排行",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "同样一天，谁在悄悄变贵",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp)
                )

                if (usable.isEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "还没有服役满一天的物品，过几天再来看。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Spacer(Modifier.height(12.dp))
                    CostLeaderGroup(
                        title = "最贵的一天",
                        tint = MaterialTheme.colorScheme.error,
                        rows = priciest
                    )
                    if (cheapest.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        CostLeaderGroup(
                            title = "最划算",
                            tint = IncomeGreen,
                            rows = cheapest
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CostLeaderGroup(title: String, tint: Color, rows: List<ItemMetrics>) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = tint
    )
    Spacer(Modifier.height(4.dp))
    rows.forEachIndexed { index, metric ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${index + 1}",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = metric.item.name.ifBlank { "未命名物品" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "服役 ${metric.serviceDays} 天 · ${metric.item.category.displayName}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = "¥${formatCents(metric.dailyCostCents)}/天",
                style = MaterialTheme.typography.labelLarge.tnum(),
                fontWeight = FontWeight.SemiBold,
                color = tint,
                maxLines = 1
            )
        }
    }
}
