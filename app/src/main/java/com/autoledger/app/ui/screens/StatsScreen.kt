package com.autoledger.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.CategoryStat
import com.autoledger.app.model.ChannelStat
import com.autoledger.app.model.StatsPeriod
import com.autoledger.app.model.StatsSummary
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.CategoryAvatar
import com.autoledger.app.ui.components.DonutChart
import com.autoledger.app.ui.components.EmptyState
import com.autoledger.app.ui.components.SelectableChip
import com.autoledger.app.ui.components.ShareBar
import com.autoledger.app.ui.components.TrendBarChart
import com.autoledger.app.ui.components.channelBadgeColor
import com.autoledger.app.ui.components.colorFromHex
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import com.autoledger.app.ui.components.formatPercent
import com.autoledger.app.ui.components.normalizeFraction
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.TransferSlate
import com.autoledger.app.ui.theme.WarmAccent
import java.util.Calendar
import kotlin.math.roundToLong

/** Ratio of a budget already spent that triggers the warning styling. */
private const val BUDGET_WARN_THRESHOLD = 0.9f

// ---------------------------------------------------------------------------
// Editorial scaffolding
// ---------------------------------------------------------------------------

/** Tabular figures: every numeral on this screen is a ledger figure and must line up. */
private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 1.dp hairline used instead of shadows to separate content. */
@Composable
private fun statsHairline(): Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

/** The screen's only container shape: crisp 20.dp rice-paper card with a 1.dp hairline. */
@Composable
private fun StatsCard(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, statsHairline()),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (subtitle != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (trailing != null) {
                    trailing()
                }
            }
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

/** Letterspaced micro label that opens a screen, the way a magazine runs an eyebrow line. */
@Composable
private fun StatsEyebrow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 1.6.sp),
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

/**
 * 统计 tab: period + direction switch, KPI grid, per-category budget progress (with overspend
 * warning), category donut, trend bars and channel mix.
 */
@Composable
fun StatsScreen(
    state: MainUiState,
    onPeriodSelected: (StatsPeriod) -> Unit,
    onTypeSelected: (TransactionType) -> Unit,
    onSetCategoryBudget: (categoryId: Long, monthlyLimitCents: Long) -> Unit,
    onDeleteCategoryBudget: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val periodOptions = StatsPeriod.values().toList()
    val periodIndex = periodOptions.indexOf(state.statsPeriod).coerceAtLeast(0)
    val summary = state.stats
    val typeIndex = if (state.statsType == TransactionType.INCOME) 1 else 0
    val overspent = state.categoryBudgets.filter { budget ->
        budget.monthlyLimitCents > 0L && monthSpentCents(state, budget) >= budget.monthlyLimitCents
    }

    var budgetDialogVisible by remember { mutableStateOf(false) }
    var editingCategoryId by remember { mutableStateOf<Long?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            StatsHeader(
                periodLabel = state.statsPeriod.displayName,
                transactionCount = summary?.transactionCount ?: 0
            )
        }

        item {
            StatsFilterPanel(
                periodOptions = periodOptions.map { it.displayName },
                periodIndex = periodIndex,
                onPeriodSelect = { index -> onPeriodSelected(periodOptions[index]) },
                typeIndex = typeIndex,
                onTypeSelect = { index ->
                    onTypeSelected(if (index == 1) TransactionType.INCOME else TransactionType.EXPENSE)
                }
            )
        }

        item { KpiCard(summary = summary, periodLabel = state.statsPeriod.displayName) }

        if (overspent.isNotEmpty()) {
            item { OverspendAlertCard(overspent = overspent, state = state) }
        }

        item {
            BudgetProgressCard(
                state = state,
                onAddBudget = {
                    editingCategoryId = null
                    budgetDialogVisible = true
                },
                onEditBudget = { budget ->
                    editingCategoryId = budget.categoryId
                    budgetDialogVisible = true
                },
                onDeleteBudget = onDeleteCategoryBudget
            )
        }

        item { CategoryBreakdownCard(summary) }

        item { TrendCard(summary, state.statsType == TransactionType.EXPENSE) }

        item { ChannelCard(summary) }
    }

    if (budgetDialogVisible) {
        CategoryBudgetDialog(
            categories = state.expenseCategories,
            budgets = state.categoryBudgets,
            initialCategoryId = editingCategoryId,
            onDismiss = { budgetDialogVisible = false },
            onConfirm = { categoryId, limitCents ->
                onSetCategoryBudget(categoryId, limitCents)
                budgetDialogVisible = false
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Header + filter panel
// ---------------------------------------------------------------------------

@Composable
private fun StatsHeader(periodLabel: String, transactionCount: Int) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(13.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
            )
            Spacer(Modifier.width(8.dp))
            StatsEyebrow(text = "一笔 · 账目分析")
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "统计",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "$periodLabel · 共 $transactionCount 笔记录",
            style = MaterialTheme.typography.bodySmall.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Soft container holding the refined period switcher and the expense / income pill toggle. */
@Composable
private fun StatsFilterPanel(
    periodOptions: List<String>,
    periodIndex: Int,
    onPeriodSelect: (Int) -> Unit,
    typeIndex: Int,
    onTypeSelect: (Int) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, statsHairline()),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            PeriodSwitcher(
                options = periodOptions,
                selectedIndex = periodIndex,
                onSelect = onPeriodSelect
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypePillToggle(selectedIndex = typeIndex, onSelect = onTypeSelect)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (typeIndex == 0) "趋势图聚焦支出" else "趋势图聚焦收入",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** Refined segmented switcher: jade hairline on the selected cell, quiet track behind it. */
@Composable
private fun PeriodSwitcher(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, statsHairline())
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(index) },
                    shape = RoundedCornerShape(11.dp),
                    color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                    border = if (selected) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
                    } else {
                        null
                    },
                    shadowElevation = if (selected) 1.dp else 0.dp
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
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

/** Expense / income pill toggle — red for spend, green for income, never both at once. */
@Composable
private fun TypePillToggle(selectedIndex: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("支出", "收入")
    val accents = listOf(ExpenseRed, IncomeGreen)
    Surface(
        modifier = Modifier.width(168.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, statsHairline())
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val accent = accents[index]
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(index) },
                    shape = RoundedCornerShape(11.dp),
                    color = if (selected) accent.copy(alpha = 0.14f) else Color.Transparent,
                    border = if (selected) {
                        BorderStroke(1.dp, accent.copy(alpha = 0.42f))
                    } else {
                        null
                    }
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// KPI strip
// ---------------------------------------------------------------------------

@Composable
private fun KpiCard(summary: StatsSummary?, periodLabel: String) {
    StatsCard(
        title = "概览",
        subtitle = if (summary == null) "$periodLabel 暂无汇总" else "$periodLabel 汇总 · 金额单位 元"
    ) {
        if (summary == null) {
            Text(
                text = "暂无统计数据",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                KpiCell(
                    label = "总支出",
                    value = "¥" + formatCentsGrouped(summary.totalExpenseCents),
                    valueColor = ExpenseRed,
                    modifier = Modifier.weight(1f)
                )
                KpiRule()
                KpiCell(
                    label = "总收入",
                    value = "¥" + formatCentsGrouped(summary.totalIncomeCents),
                    valueColor = IncomeGreen,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(statsHairline())
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                KpiCell(
                    label = "结余",
                    value = "¥" + formatCentsGrouped(summary.netBalanceCents),
                    valueColor = if (summary.netBalanceCents >= 0L) IncomeGreen else ExpenseRed,
                    modifier = Modifier.weight(1f)
                )
                KpiRule()
                KpiCell(
                    label = "日均支出",
                    value = "¥" + formatCentsGrouped(summary.dailyAverageExpenseCents),
                    valueColor = TransferSlate,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun KpiCell(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.6.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(5.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.tnum(),
            fontWeight = FontWeight.Bold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun KpiRule() {
    Box(
        modifier = Modifier
            .padding(horizontal = 14.dp)
            .width(1.dp)
            .height(34.dp)
            .background(statsHairline())
    )
}

// ---------------------------------------------------------------------------
// Overspend alert
// ---------------------------------------------------------------------------

@Composable
private fun OverspendAlertCard(overspent: List<CategoryBudget>, state: MainUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ExpenseRed.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, ExpenseRed.copy(alpha = 0.28f)),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .background(ExpenseRed.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = null,
                        tint = ExpenseRed,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "超支提醒",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = ExpenseRed
                    )
                    Text(
                        text = "${overspent.size} 个分类已用尽本月预算",
                        style = MaterialTheme.typography.labelSmall.tnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            overspent.take(4).forEach { budget ->
                val category = state.categoryById(budget.categoryId)
                val spent = monthSpentCents(state, budget)
                val excess = (spent - budget.monthlyLimitCents).coerceAtLeast(0L)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = category?.name ?: "未分类",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "超出 ¥" + formatCents(excess),
                        style = MaterialTheme.typography.labelMedium.tnum(),
                        fontWeight = FontWeight.SemiBold,
                        color = ExpenseRed
                    )
                }
            }
            if (overspent.size > 4) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "另有 ${overspent.size - 4} 个分类超支",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Category budget progress
// ---------------------------------------------------------------------------

@Composable
private fun BudgetProgressCard(
    state: MainUiState,
    onAddBudget: () -> Unit,
    onEditBudget: (CategoryBudget) -> Unit,
    onDeleteBudget: (Long) -> Unit
) {
    val budgets = state.categoryBudgets
    val overspent = budgets.count { budget ->
        val spent = monthSpentCents(state, budget)
        budget.monthlyLimitCents > 0L && spent >= budget.monthlyLimitCents
    }

    StatsCard(
        title = "分类预算",
        subtitle = when {
            budgets.isEmpty() -> "为高频分类设置月度上限，超支会标红提醒"
            overspent > 0 -> "本月有 $overspent 个分类已超支"
            else -> "本月共 ${budgets.size} 个分类预算"
        },
        trailing = {
            StatsAddPill(label = "设置分类预算", onClick = onAddBudget)
        }
    ) {
        if (budgets.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.Savings,
                title = "还没有分类预算",
                message = "给「餐饮」「购物」这类高频分类设一条月度红线，用到 90% 就会变红提醒。",
                actionLabel = "设置第一个分类预算",
                onAction = onAddBudget
            )
        } else {
            budgets.forEachIndexed { index, budget ->
                BudgetRow(
                    budget = budget,
                    state = state,
                    onEdit = { onEditBudget(budget) },
                    onDelete = { onDeleteBudget(budget.id) }
                )
                if (index != budgets.lastIndex) {
                    Spacer(Modifier.height(12.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(statsHairline())
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun StatsAddPill(
    label: String,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tint.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f)),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = tint
            )
        }
    }
}

@Composable
private fun BudgetRow(
    budget: CategoryBudget,
    state: MainUiState,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val category = state.categoryById(budget.categoryId)
    val spent = monthSpentCents(state, budget)
    val limit = budget.monthlyLimitCents
    val ratio = if (limit > 0L) spent.toFloat() / limit.toFloat() else 0f
    val over = limit > 0L && spent > limit
    val warn = limit > 0L && (over || ratio >= BUDGET_WARN_THRESHOLD)

    val accent = when {
        over -> ExpenseRed
        warn -> WarmAccent
        else -> category?.let { colorFromHex(it.colorHex) } ?: MaterialTheme.colorScheme.primary
    }
    val remaining = (limit - spent).coerceAtLeast(0L)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (warn) {
            accent.copy(alpha = 0.08f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)
        },
        border = BorderStroke(1.dp, if (warn) accent.copy(alpha = 0.30f) else statsHairline()),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryAvatar(
                    iconName = category?.iconName?.ifBlank { "category" } ?: "category",
                    colorHex = category?.colorHex ?: 0xFF607D8B,
                    size = 28.dp
                )
                Spacer(Modifier.width(9.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = category?.name ?: "未分类",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (warn) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(5.dp),
                                color = accent.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, accent.copy(alpha = 0.34f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.NotificationsActive,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    Text(
                                        text = if (over) "已超支" else "接近上限",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = accent,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "已用 ¥${formatCents(spent)} / 预算 ¥${formatCents(limit)}",
                        style = MaterialTheme.typography.labelSmall.tnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = if (limit > 0L) "${(ratio * 100f).roundToLong()}%" else "—",
                    style = MaterialTheme.typography.bodyMedium.tnum(),
                    fontWeight = FontWeight.SemiBold,
                    color = accent
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clickable { onDelete() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除预算",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(Modifier.height(9.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                val fill = ratio.coerceIn(0f, 1f).coerceAtLeast(if (ratio > 0f) 0.02f else 0f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fill)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(accent)
                )
            }

            Spacer(Modifier.height(6.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (over) {
                        "已超支 ¥${formatCents(spent - limit)}"
                    } else {
                        "剩余 ¥${formatCents(remaining)}"
                    },
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    fontWeight = if (warn) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (warn) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "点按修改",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onEdit() }
                )
            }
        }
    }
}

/** Expense total for [budget]'s category inside the current calendar month. */
private fun monthSpentCents(state: MainUiState, budget: CategoryBudget): Long {
    val (start, end) = currentMonthRange()
    return state.allTransactions
        .asSequence()
        .filter { it.type == TransactionType.EXPENSE }
        .filter { it.categoryId == budget.categoryId }
        .filter { it.timestamp in start until end }
        .filter { budget.ledgerId <= 0L || it.ledgerId == budget.ledgerId }
        .sumOf { it.amountCents }
}

/** `[monthStart, nextMonthStart)` in epoch millis. */
private fun currentMonthRange(): Pair<Long, Long> {
    val calendar = Calendar.getInstance()
    calendar.set(Calendar.DAY_OF_MONTH, 1)
    calendar.set(Calendar.HOUR_OF_DAY, 0)
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    val start = calendar.timeInMillis
    calendar.add(Calendar.MONTH, 1)
    return start to calendar.timeInMillis
}

@Composable
private fun CategoryBudgetDialog(
    categories: List<Category>,
    budgets: List<CategoryBudget>,
    initialCategoryId: Long?,
    onDismiss: () -> Unit,
    onConfirm: (categoryId: Long, monthlyLimitCents: Long) -> Unit
) {
    var categoryId by remember(initialCategoryId) {
        mutableStateOf(initialCategoryId ?: categories.firstOrNull()?.id ?: 0L)
    }
    val existing = budgets.firstOrNull { it.categoryId == categoryId }
    var amountText by remember(existing?.id) {
        mutableStateOf(existing?.let { formatCents(it.monthlyLimitCents) } ?: "")
    }

    val cents = remember(amountText) {
        val cleaned = amountText.replace(",", "").trim()
        val yuan = cleaned.toDoubleOrNull() ?: 0.0
        (yuan * 100.0).roundToLong().coerceAtLeast(0L)
    }
    val canSave = categoryId != 0L && cents > 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("设置分类预算", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input ->
                        amountText = input.filter { it.isDigit() || it == '.' }.take(10)
                    },
                    label = { Text("月度上限（元）") },
                    placeholder = { Text("例如 800") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (existing != null) {
                        "该分类已有预算，保存后直接覆盖"
                    } else {
                        "达到上限 90% 时标黄，超出后标红"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "选择分类",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                if (categories.isEmpty()) {
                    Text(
                        text = "暂无支出分类，请先到「规则」页新增",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    categories.chunked(3).forEach { rowCategories ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowCategories.forEach { category ->
                                val budgeted = budgets.any { it.categoryId == category.id }
                                SelectableChip(
                                    text = if (budgeted) "${category.name} ·" else category.name,
                                    selected = category.id == categoryId,
                                    onClick = { categoryId = category.id },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(3 - rowCategories.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(categoryId, cents) },
                enabled = canSave
            ) {
                Text("保存预算")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

// ---------------------------------------------------------------------------
// Category donut / trend bars / channel mix
// ---------------------------------------------------------------------------

@Composable
private fun CategoryBreakdownCard(summary: StatsSummary?) {
    val stats = summary?.categoryStats.orEmpty()
    val total = stats.sumOf { it.amountCents }

    StatsCard(
        title = "分类构成",
        subtitle = if (stats.isEmpty()) "本周期还没有分类数据" else "共 ${stats.size} 个分类 · 按金额排序"
    ) {
        if (stats.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.BarChart,
                title = "暂无分类数据",
                message = "记几笔账之后，这里会出现颜色分明的占比环形图。"
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DonutChart(
                    stats = stats,
                    totalCents = total,
                    modifier = Modifier.size(140.dp),
                    centerLabel = "分类合计"
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    stats.sortedByDescending { it.amountCents }.take(4).forEach { stat ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .background(colorFromHex(stat.colorHex), CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stat.categoryName,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatPercent(shareOf(stat, total)),
                                style = MaterialTheme.typography.labelSmall.tnum(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(statsHairline())
            )
            Spacer(Modifier.height(6.dp))

            stats.sortedByDescending { it.amountCents }.forEach { stat ->
                CategoryRankRow(stat = stat, total = total)
            }
        }
    }
}

@Composable
private fun CategoryRankRow(stat: CategoryStat, total: Long) {
    val fraction = shareOf(stat, total)
    Column(modifier = Modifier.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryAvatar(
                iconName = stat.iconName.ifBlank { "category" },
                colorHex = stat.colorHex,
                size = 28.dp
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stat.categoryName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${stat.count} 笔 · ${formatPercent(fraction)}",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = "¥" + formatCents(stat.amountCents),
                style = MaterialTheme.typography.bodyMedium.tnum(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End
            )
        }
        Spacer(Modifier.height(7.dp))
        ShareBar(
            fraction = fraction,
            color = colorFromHex(stat.colorHex),
            modifier = Modifier.padding(start = 38.dp)
        )
    }
}

private fun shareOf(stat: CategoryStat, total: Long): Float {
    val byPercent = normalizeFraction(stat.percentage)
    if (byPercent > 0f) return byPercent
    if (total <= 0L) return 0f
    return (stat.amountCents.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun TrendCard(summary: StatsSummary?, showExpense: Boolean) {
    val points = summary?.trendPoints.orEmpty()
    StatsCard(
        title = if (showExpense) "支出趋势" else "收入趋势",
        subtitle = when {
            points.isEmpty() -> "本周期还没有趋势数据"
            showExpense -> "按时段统计支出金额"
            else -> "按时段统计收入金额"
        }
    ) {
        if (points.isEmpty()) {
            EmptyState(
                icon = Icons.Rounded.BarChart,
                title = "暂无趋势",
                message = "有了账单之后，这里会画出每一段的起伏。"
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f))
                    .padding(horizontal = 8.dp, vertical = 10.dp)
            ) {
                TrendBarChart(
                    points = points,
                    showExpense = showExpense,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            val total = points.sumOf { if (showExpense) it.expenseCents else it.incomeCents }
            val peak = points.maxByOrNull { if (showExpense) it.expenseCents else it.incomeCents }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "合计 ¥" + formatCentsGrouped(total),
                    style = MaterialTheme.typography.labelMedium.tnum(),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (peak != null) {
                    Text(
                        text = "最高 ${peak.label} · ¥" + formatCents(
                            if (showExpense) peak.expenseCents else peak.incomeCents
                        ),
                        style = MaterialTheme.typography.labelSmall.tnum(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelCard(summary: StatsSummary?) {
    val channels = summary?.channelStats.orEmpty().sortedByDescending { it.amountCents }
    val total = channels.sumOf { it.amountCents }

    StatsCard(
        title = "支付渠道占比",
        subtitle = if (channels.isEmpty()) "本周期还没有渠道数据" else "微信 / 支付宝 / 银行卡的使用分布"
    ) {
        if (channels.isEmpty()) {
            Text(
                text = "暂无可统计的渠道",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            channels.forEachIndexed { index, stat ->
                ChannelRow(stat = stat, total = total)
                if (index != channels.lastIndex) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(statsHairline())
                    )
                    Spacer(Modifier.height(10.dp))
                }
            }
        }
    }
}

@Composable
private fun ChannelRow(stat: ChannelStat, total: Long) {
    val tint = channelBadgeColor(stat.channel)
    val stored = normalizeFraction(stat.percentage)
    val fraction = if (stored > 0f) {
        stored
    } else if (total > 0L) {
        (stat.amountCents.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = tint.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, tint.copy(alpha = 0.30f))
            ) {
                Text(
                    text = stat.channel.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = tint,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = "${stat.count} 笔",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "¥" + formatCents(stat.amountCents),
                style = MaterialTheme.typography.bodyMedium.tnum(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatPercent(fraction),
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(7.dp))
        ShareBar(fraction = fraction, color = tint)
    }
}
