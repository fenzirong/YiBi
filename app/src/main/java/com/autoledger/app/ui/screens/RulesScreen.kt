package com.autoledger.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.Account
import com.autoledger.app.model.Category
import com.autoledger.app.model.CategoryBudget
import com.autoledger.app.model.ClassificationRule
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.RecurrenceFrequency
import com.autoledger.app.model.RecurringTemplate
import com.autoledger.app.model.RuleMatchType
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.CategoryAvatar
import com.autoledger.app.ui.components.EmptyState
import com.autoledger.app.ui.components.SegmentedChoice
import com.autoledger.app.ui.components.SelectableChip
import com.autoledger.app.ui.components.categoryIconFor
import com.autoledger.app.ui.components.colorFromHex
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.WarmAccent
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Calendar
import kotlin.math.roundToLong

/** Palette offered when creating a custom category. */
private val CATEGORY_COLORS = listOf(
    0xFFE53935L, 0xFFD81B60L, 0xFF8E24AAL, 0xFF5E35B1L, 0xFF3949ABL, 0xFF1E88E5L,
    0xFF00897BL, 0xFF43A047L, 0xFF7CB342L, 0xFFF4511EL, 0xFFFB8C00L, 0xFF6D4C41L,
    0xFF546E7AL, 0xFF757575L
)

/** Section index of the three top tabs. */
private const val TAB_RULES = 0
private const val TAB_RECURRING = 1
private const val TAB_CATEGORY_BUDGET = 2

// ---------------------------------------------------------------------------
// Editorial scaffolding
// ---------------------------------------------------------------------------

/** Tabular figures so amounts, dates and priorities line up column-perfect. */
private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
private fun rulesHairline(): Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

/** Unified 20.dp list card: rice-paper surface, 1.dp hairline, single elevation step. */
@Composable
private fun RulesCard(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, rulesHairline()),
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
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun RulesEyebrow(text: String) {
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
 * 规则 tab: automatic classification rules, recurring fixed bills and category / budget management,
 * split across three segmented tabs.
 */
@Composable
fun RulesScreen(
    state: MainUiState,
    onAddRule: (String, RuleMatchType, Long, PaymentChannel?) -> Unit,
    onToggleRule: (ClassificationRule) -> Unit,
    onDeleteRule: (Long) -> Unit,
    onAddCategory: (String, TransactionType, Long) -> Unit,
    onAddRecurring: (
        name: String,
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        accountId: Long?,
        frequency: RecurrenceFrequency,
        dayOfPeriod: Int,
        note: String
    ) -> Unit,
    onToggleRecurring: (RecurringTemplate) -> Unit,
    onRunRecurringNow: (RecurringTemplate) -> Unit,
    onDeleteRecurring: (Long) -> Unit,
    onSetCategoryBudget: (categoryId: Long, monthlyLimitCents: Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableStateOf(TAB_RULES) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }
    var showRecurringDialog by remember { mutableStateOf(false) }
    var showBudgetDialog by remember { mutableStateOf(false) }
    var budgetEditCategoryId by remember { mutableStateOf<Long?>(null) }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            RulesHeader()
        }

        item {
            RulesTabBar(selectedIndex = selectedTab, onSelect = { selectedTab = it })
        }

        when (selectedTab) {
            TAB_RULES -> item {
                RulesCard(
                    title = "自动分类",
                    subtitle = "共 ${state.rules.size} 条规则，已启用 ${state.rules.count { it.enabled }} 条",
                    trailing = {
                        AddPill(label = "新增规则", onClick = { showRuleDialog = true })
                    }
                ) {
                    if (state.rules.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.AutoAwesome,
                            title = "还没有自定义规则",
                            message = "例如「关键字 = 星巴克 → 餐饮」，之后所有包含星巴克的支付都会自动归类。",
                            actionLabel = "新增第一条规则",
                            onAction = { showRuleDialog = true }
                        )
                    } else {
                        state.rules.forEachIndexed { index, rule ->
                            RuleRow(
                                rule = rule,
                                categoryName = state.ruleCategoryName(rule),
                                onToggle = { onToggleRule(rule) },
                                onDelete = { onDeleteRule(rule.id) }
                            )
                            if (index != state.rules.lastIndex) {
                                RulesDivider()
                            }
                        }
                    }
                }
            }

            TAB_RECURRING -> item {
                RulesCard(
                    title = "周期账单",
                    subtitle = if (state.recurringTemplates.isEmpty()) {
                        "房租、话费、订阅这类固定支出可以自动记账"
                    } else {
                        "共 ${state.recurringTemplates.size} 个周期账单，" +
                            "已启用 ${state.recurringTemplates.count { it.enabled }} 个"
                    },
                    trailing = {
                        AddPill(label = "新增周期账单", onClick = { showRecurringDialog = true })
                    }
                ) {
                    val templates = state.recurringTemplates
                    if (templates.isEmpty()) {
                        EmptyState(
                            icon = Icons.Rounded.EventRepeat,
                            title = "还没有周期账单",
                            message = "设置后到期自动入账，再也不用记着交房租、续会员。",
                            actionLabel = "新增第一个周期账单",
                            onAction = { showRecurringDialog = true }
                        )
                    } else {
                        templates.forEachIndexed { index, template ->
                            RecurringRow(
                                template = template,
                                categoryName = state.categoryName(template.categoryId),
                                accountName = template.accountId?.let { id ->
                                    state.accounts.firstOrNull { it.id == id }?.name
                                },
                                onToggle = { onToggleRecurring(template) },
                                onRunNow = { onRunRecurringNow(template) },
                                onDelete = { onDeleteRecurring(template.id) }
                            )
                            if (index != templates.lastIndex) {
                                RulesDivider()
                            }
                        }
                    }
                }
            }

            TAB_CATEGORY_BUDGET -> {
                item {
                    RulesCard(
                        title = "分类管理",
                        subtitle = "支出 ${state.expenseCategories.size} 个 · " +
                            "收入 ${state.incomeCategories.size} 个",
                        trailing = {
                            AddPill(
                                label = "新增分类",
                                onClick = { showCategoryDialog = true },
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    ) {
                        CategoryGroup(
                            title = "支出分类",
                            categories = state.expenseCategories,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(rulesHairline())
                        )
                        Spacer(Modifier.height(16.dp))
                        CategoryGroup(
                            title = "收入分类",
                            categories = state.incomeCategories,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                item {
                    RulesCard(
                        title = "分类预算",
                        subtitle = if (state.categoryBudgets.isEmpty()) {
                            "为高频分类设置月度上限"
                        } else {
                            "共 ${state.categoryBudgets.size} 个分类预算"
                        },
                        trailing = {
                            AddPill(
                                label = "设置预算",
                                onClick = {
                                    budgetEditCategoryId = null
                                    showBudgetDialog = true
                                }
                            )
                        }
                    ) {
                        if (state.categoryBudgets.isEmpty()) {
                            EmptyState(
                                icon = Icons.Rounded.Savings,
                                title = "还没有分类预算",
                                message = "设置后，统计页会按分类显示本月已用额度与超支预警。",
                                actionLabel = "设置第一个分类预算",
                                onAction = {
                                    budgetEditCategoryId = null
                                    showBudgetDialog = true
                                }
                            )
                        } else {
                            state.categoryBudgets.forEachIndexed { index, budget ->
                                RulesBudgetRow(
                                    budget = budget,
                                    state = state,
                                    onClick = {
                                        budgetEditCategoryId = budget.categoryId
                                        showBudgetDialog = true
                                    }
                                )
                                if (index != state.categoryBudgets.lastIndex) {
                                    RulesDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRuleDialog) {
        RuleEditorDialog(
            categories = state.categories,
            onDismiss = { showRuleDialog = false },
            onConfirm = { keyword, matchType, categoryId, channel ->
                onAddRule(keyword, matchType, categoryId, channel)
                showRuleDialog = false
            }
        )
    }

    if (showCategoryDialog) {
        CategoryEditorDialog(
            onDismiss = { showCategoryDialog = false },
            onConfirm = { name, type, colorHex ->
                onAddCategory(name, type, colorHex)
                showCategoryDialog = false
            }
        )
    }

    if (showRecurringDialog) {
        RecurringEditorDialog(
            categories = state.categories,
            accounts = state.accounts,
            onDismiss = { showRecurringDialog = false },
            onConfirm = { name, amountCents, type, categoryId, accountId, frequency, dayOfPeriod, note ->
                onAddRecurring(
                    name,
                    amountCents,
                    type,
                    categoryId,
                    accountId,
                    frequency,
                    dayOfPeriod,
                    note
                )
                showRecurringDialog = false
            }
        )
    }

    if (showBudgetDialog) {
        RulesBudgetDialog(
            categories = state.expenseCategories,
            budgets = state.categoryBudgets,
            initialCategoryId = budgetEditCategoryId,
            onDismiss = { showBudgetDialog = false },
            onConfirm = { categoryId, limitCents ->
                onSetCategoryBudget(categoryId, limitCents)
                showBudgetDialog = false
            }
        )
    }
}

// ---------------------------------------------------------------------------
// Header + tab bar
// ---------------------------------------------------------------------------

@Composable
private fun RulesHeader() {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(13.dp)
                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(2.dp))
            )
            Spacer(Modifier.width(8.dp))
            RulesEyebrow(text = "一笔 · 规则中枢")
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "规则",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "自动归类 · 周期账单 · 分类预算，一处配置全局生效",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Clean 3-segment pill tab bar on a quiet track. */
@Composable
private fun RulesTabBar(selectedIndex: Int, onSelect: (Int) -> Unit) {
    val labels = listOf("自动分类", "周期账单", "分类预算")
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f),
        border = BorderStroke(1.dp, rulesHairline())
    ) {
        Row(modifier = Modifier.padding(3.dp)) {
            labels.forEachIndexed { index, label ->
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

// ---------------------------------------------------------------------------
// Shared little pieces
// ---------------------------------------------------------------------------

@Composable
private fun AddPill(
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

/** Hairline divider between two rows of the same list card. */
@Composable
private fun RulesDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .height(1.dp)
            .background(rulesHairline())
    )
}

/** Small tinted badge used by match type / frequency / next run date. */
@Composable
private fun RulesBadge(text: String, tint: Color, monospacedDigits: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = tint.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.30f))
    ) {
        Text(
            text = text,
            style = if (monospacedDigits) {
                MaterialTheme.typography.labelSmall.tnum()
            } else {
                MaterialTheme.typography.labelSmall
            },
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** Crisp action button used for "立即记一笔" and friends. */
@Composable
private fun ActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = tint.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.30f)),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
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
private fun DeleteButton(contentDescription: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = contentDescription,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// Rules
// ---------------------------------------------------------------------------

@Composable
private fun RuleRow(
    rule: ClassificationRule,
    categoryName: String,
    onToggle: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = rule.keyword,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                MatchTypeBadge(rule.matchType)
            }
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "归类至",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(5.dp))
                RulesBadge(
                    text = categoryName,
                    tint = MaterialTheme.colorScheme.primary
                )
                val channelLabel = rule.channelFilter?.displayName
                if (channelLabel != null) {
                    Spacer(Modifier.width(6.dp))
                    RulesBadge(
                        text = "仅 $channelLabel",
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "优先级 " + rule.priority,
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = rule.enabled, onCheckedChange = { onToggle() })
        DeleteButton(contentDescription = "删除规则", onClick = onDelete)
    }
}

@Composable
private fun MatchTypeBadge(matchType: RuleMatchType) {
    val label: String
    val tint: Color
    when (matchType) {
        RuleMatchType.CONTAINS -> {
            label = "包含"
            tint = MaterialTheme.colorScheme.tertiary
        }

        RuleMatchType.REGEX -> {
            label = "正则"
            tint = MaterialTheme.colorScheme.secondary
        }

        RuleMatchType.EXACT -> {
            label = "精确"
            tint = MaterialTheme.colorScheme.primary
        }
    }
    RulesBadge(text = label, tint = tint)
}

// ---------------------------------------------------------------------------
// Recurring fixed bills
// ---------------------------------------------------------------------------

@Composable
private fun RecurringRow(
    template: RecurringTemplate,
    categoryName: String,
    accountName: String?,
    onToggle: () -> Unit,
    onRunNow: () -> Unit,
    onDelete: () -> Unit
) {
    val amountColor = if (template.type == TransactionType.INCOME) IncomeGreen else ExpenseRed
    Column(modifier = Modifier.padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = template.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FrequencyBadge(template.frequency, template.dayOfPeriod)
                    Spacer(Modifier.width(6.dp))
                    NextRunBadge(epochDay = template.nextRunEpochDay)
                }
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = categoryName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!accountName.isNullOrBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "· $accountName",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (template.note.isNotBlank()) {
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = template.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = (if (template.type == TransactionType.INCOME) "+¥" else "-¥") +
                        formatCents(template.amountCents),
                    style = MaterialTheme.typography.bodyLarge.tnum(),
                    fontWeight = FontWeight.Bold,
                    color = amountColor
                )
                Text(
                    text = if (template.enabled) "已启用" else "已暂停",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Switch(checked = template.enabled, onCheckedChange = { onToggle() })
            }
        }

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionPill(
                label = "立即记一笔",
                icon = Icons.Rounded.PlayArrow,
                onClick = onRunNow
            )
            Spacer(Modifier.weight(1f))
            DeleteButton(contentDescription = "删除周期账单", onClick = onDelete)
        }
    }
}

@Composable
private fun FrequencyBadge(frequency: RecurrenceFrequency, dayOfPeriod: Int) {
    val label = when (frequency) {
        RecurrenceFrequency.DAILY -> "每天"
        RecurrenceFrequency.WEEKLY -> "每周"
        RecurrenceFrequency.MONTHLY -> "每月 $dayOfPeriod 日"
        RecurrenceFrequency.YEARLY -> "每年 $dayOfPeriod 日"
    }
    RulesBadge(text = label, tint = MaterialTheme.colorScheme.tertiary, monospacedDigits = true)
}

/** `下次 1月5日 · 还有 3 天` — jade when upcoming, amber once overdue. */
@Composable
private fun NextRunBadge(epochDay: Long) {
    val days = runCatching {
        ChronoUnit.DAYS.between(LocalDate.now(), LocalDate.ofEpochDay(epochDay))
    }.getOrNull()
    val overdue = days != null && days < 0L
    val tint = if (overdue) WarmAccent else MaterialTheme.colorScheme.primary
    RulesBadge(
        text = "下次 " + formatEpochDay(epochDay),
        tint = tint,
        monospacedDigits = true
    )
}

/** `20455` -> `1月5日 · 还有 3 天`. */
private fun formatEpochDay(epochDay: Long): String {
    return runCatching {
        val date = LocalDate.ofEpochDay(epochDay)
        val days = ChronoUnit.DAYS.between(LocalDate.now(), date)
        val suffix = when {
            days < 0L -> "已过期"
            days == 0L -> "今天"
            else -> "还有 $days 天"
        }
        "${date.monthValue}月${date.dayOfMonth}日 · $suffix"
    }.getOrElse { "—" }
}

// ---------------------------------------------------------------------------
// Budget row inside the rules tab
// ---------------------------------------------------------------------------

@Composable
private fun RulesBudgetRow(budget: CategoryBudget, state: MainUiState, onClick: () -> Unit) {
    val category = state.categoryById(budget.categoryId)
    val spent = rulesMonthSpentCents(state, budget)
    val limit = budget.monthlyLimitCents
    val ratio = if (limit > 0L) spent.toFloat() / limit.toFloat() else 0f
    val warn = limit > 0L && ratio >= 0.9f
    val accent = if (warn) {
        ExpenseRed
    } else {
        category?.let { colorFromHex(it.colorHex) } ?: MaterialTheme.colorScheme.primary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CategoryAvatar(
            iconName = category?.iconName?.ifBlank { "category" } ?: "category",
            colorHex = category?.colorHex ?: 0xFF607D8B,
            size = 30.dp
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = category?.name ?: "未分类",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (warn) {
                    Spacer(Modifier.width(6.dp))
                    RulesBadge(text = "接近上限", tint = accent)
                }
            }
            Spacer(Modifier.height(6.dp))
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
            Spacer(Modifier.height(5.dp))
            Text(
                text = "¥${formatCentsGrouped(spent)} / ¥${formatCentsGrouped(limit)}",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = if (warn) accent else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(
            text = "修改",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

private fun rulesMonthSpentCents(state: MainUiState, budget: CategoryBudget): Long {
    val calendar = Calendar.getInstance()
    calendar.set(Calendar.DAY_OF_MONTH, 1)
    calendar.set(Calendar.HOUR_OF_DAY, 0)
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    val start = calendar.timeInMillis
    calendar.add(Calendar.MONTH, 1)
    val end = calendar.timeInMillis
    return state.allTransactions
        .asSequence()
        .filter { it.type == TransactionType.EXPENSE }
        .filter { it.categoryId == budget.categoryId }
        .filter { it.timestamp in start until end }
        .filter { budget.ledgerId <= 0L || it.ledgerId == budget.ledgerId }
        .sumOf { it.amountCents }
}

// ---------------------------------------------------------------------------
// Categories
// ---------------------------------------------------------------------------

@Composable
private fun CategoryGroup(title: String, categories: List<Category>, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = tint
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "${categories.size}",
            style = MaterialTheme.typography.labelSmall.tnum(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Spacer(Modifier.height(10.dp))
    if (categories.isEmpty()) {
        Text(
            text = "暂无分类",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        categories.chunked(3).forEach { rowCategories ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowCategories.forEach { category ->
                    CategoryTile(category = category, modifier = Modifier.weight(1f))
                }
                repeat(3 - rowCategories.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CategoryTile(category: Category, modifier: Modifier = Modifier) {
    val tint = colorFromHex(category.colorHex)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = tint.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.22f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryAvatar(
                iconName = category.iconName.ifBlank { "category" },
                colorHex = category.colorHex,
                size = 26.dp
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = category.name,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Dialogs
// ---------------------------------------------------------------------------

@Composable
private fun RuleEditorDialog(
    categories: List<Category>,
    onDismiss: () -> Unit,
    onConfirm: (String, RuleMatchType, Long, PaymentChannel?) -> Unit
) {
    var keyword by remember { mutableStateOf("") }
    var matchIndex by remember { mutableStateOf(0) }
    var categoryId by remember { mutableStateOf(categories.firstOrNull()?.id ?: 0L) }
    var channel by remember { mutableStateOf<PaymentChannel?>(null) }

    val matchTypes = RuleMatchType.values().toList()
    val canSave = keyword.isNotBlank() && categoryId != 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("新增分类规则", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it.take(30) },
                    label = { Text("关键字") },
                    placeholder = { Text("例如：星巴克 / 美团 / 滴滴") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "匹配方式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                SegmentedChoice(
                    options = matchTypes.map {
                        when (it) {
                            RuleMatchType.CONTAINS -> "包含"
                            RuleMatchType.REGEX -> "正则"
                            RuleMatchType.EXACT -> "精确"
                        }
                    },
                    selectedIndex = matchIndex,
                    onSelect = { matchIndex = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "归入分类",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                if (categories.isEmpty()) {
                    Text(
                        text = "请先创建分类",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column {
                        categories.chunked(3).forEach { rowCategories ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowCategories.forEach { category ->
                                    CategoryPickChip(
                                        category = category,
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
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "限定渠道（可选）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        SelectableChip(
                            text = "全部渠道",
                            selected = channel == null,
                            onClick = { channel = null }
                        )
                    }
                    items(PaymentChannel.values().toList()) { option ->
                        SelectableChip(
                            text = option.displayName,
                            selected = channel == option,
                            onClick = { channel = option }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(keyword, matchTypes[matchIndex], categoryId, channel) },
                enabled = canSave
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun CategoryPickChip(
    category: Category,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint = colorFromHex(category.colorHex)
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            tint.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
        },
        border = BorderStroke(
            1.dp,
            if (selected) tint.copy(alpha = 0.42f) else rulesHairline()
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = categoryIconFor(category.iconName),
                contentDescription = null,
                tint = if (selected) tint else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = category.name,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CategoryEditorDialog(
    onDismiss: () -> Unit,
    onConfirm: (String, TransactionType, Long) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var typeIndex by remember { mutableStateOf(0) }
    var selectedColor by remember { mutableStateOf(CATEGORY_COLORS.first()) }
    val canSave = name.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("新增分类", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(12) },
                    label = { Text("分类名称") },
                    placeholder = { Text("例如：宠物、健身") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))
                SegmentedChoice(
                    options = listOf("支出", "收入"),
                    selectedIndex = typeIndex,
                    onSelect = { typeIndex = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "分类颜色",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                CATEGORY_COLORS.chunked(7).forEach { rowColors ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rowColors.forEach { colorHex ->
                            val tint = colorFromHex(colorHex)
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .background(tint, CircleShape)
                                    .then(
                                        if (selectedColor == colorHex) {
                                            Modifier.border(
                                                2.dp,
                                                MaterialTheme.colorScheme.onSurface,
                                                CircleShape
                                            )
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .clickable { selectedColor = colorHex },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selectedColor == colorHex) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name,
                        if (typeIndex == 0) TransactionType.EXPENSE else TransactionType.INCOME,
                        selectedColor
                    )
                },
                enabled = canSave
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun RecurringEditorDialog(
    categories: List<Category>,
    accounts: List<Account>,
    onDismiss: () -> Unit,
    onConfirm: (
        name: String,
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        accountId: Long?,
        frequency: RecurrenceFrequency,
        dayOfPeriod: Int,
        note: String
    ) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var typeIndex by remember { mutableStateOf(0) }
    var frequencyIndex by remember { mutableStateOf(2) }
    var dayText by remember { mutableStateOf("1") }
    var note by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf<Long?>(null) }

    val type = if (typeIndex == 0) TransactionType.EXPENSE else TransactionType.INCOME
    val visibleCategories = categories.filter { it.type == type }
    var categoryId by remember(typeIndex) {
        mutableStateOf(visibleCategories.firstOrNull()?.id ?: 0L)
    }
    val frequencies = RecurrenceFrequency.values().toList()
    val amountCents = remember(amountText) {
        val cleaned = amountText.replace(",", "").trim()
        val yuan = cleaned.toDoubleOrNull() ?: 0.0
        (yuan * 100.0).roundToLong().coerceAtLeast(0L)
    }
    val dayOfPeriod = dayText.toIntOrNull()?.coerceIn(1, 31) ?: 1
    val canSave = name.isNotBlank() && amountCents > 0L && categoryId != 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        title = { Text("新增周期账单", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    label = { Text("名称") },
                    placeholder = { Text("例如：房租、视频会员") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                SegmentedChoice(
                    options = listOf("支出", "收入"),
                    selectedIndex = typeIndex,
                    onSelect = { typeIndex = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input ->
                        amountText = input.filter { it.isDigit() || it == '.' }.take(10)
                    },
                    label = { Text("金额（元）") },
                    placeholder = { Text("0.00") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "分类",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                if (visibleCategories.isEmpty()) {
                    Text(
                        text = "暂无分类，请先到「分类与预算」新增",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    visibleCategories.chunked(3).forEach { rowCategories ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowCategories.forEach { category ->
                                CategoryPickChip(
                                    category = category,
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
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "周期",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                SegmentedChoice(
                    options = frequencies.map { it.displayName },
                    selectedIndex = frequencyIndex,
                    onSelect = { frequencyIndex = it },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = dayText,
                    onValueChange = { input -> dayText = input.filter { it.isDigit() }.take(2) },
                    label = { Text("每月 / 每年第几日（1-31）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "扣款账户（可选）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        SelectableChip(
                            text = "不指定",
                            selected = accountId == null,
                            onClick = { accountId = null }
                        )
                    }
                    items(accounts) { account ->
                        SelectableChip(
                            text = account.name,
                            selected = accountId == account.id,
                            onClick = { accountId = account.id }
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(80) },
                    label = { Text("备注（可选）") },
                    singleLine = false,
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                if (typeIndex == 1) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "收入类周期账单会在到期时自动记为收入",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name,
                        amountCents,
                        type,
                        categoryId,
                        accountId,
                        frequencies[frequencyIndex],
                        dayOfPeriod,
                        note
                    )
                },
                enabled = canSave
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun RulesBudgetDialog(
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (existing != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "该分类已有预算，保存后覆盖原值",
                        style = MaterialTheme.typography.labelSmall,
                        color = WarmAccent
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "选择分类",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                if (categories.isEmpty()) {
                    Text(
                        text = "暂无支出分类",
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
                                SelectableChip(
                                    text = category.name,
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
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
