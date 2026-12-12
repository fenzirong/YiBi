package com.autoledger.app.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Receipt
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionFilter
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.CategoryAvatar
import com.autoledger.app.ui.components.ChannelPill
import com.autoledger.app.ui.components.EmptyState
import com.autoledger.app.ui.components.SelectableChip
import com.autoledger.app.ui.components.colorFromHex
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import com.autoledger.app.ui.components.formatDateHeader
import com.autoledger.app.ui.components.formatTime
import com.autoledger.app.ui.components.startOfDay
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.LocalYiBiPalette
import com.autoledger.app.ui.theme.WarmAccent
import com.autoledger.app.ui.theme.typeColor
import java.time.LocalDate
import java.time.YearMonth

/**
 * 明细 tab: multi-book pill, search, channel / reimbursement chips, and either the day-grouped
 * ledger or a monthly calendar heatmap.
 *
 * Both modes read the same [MainUiState], so the calendar grid and the list can never disagree:
 * the ViewModel already applied the book, the search text and the chips, and it additionally
 * narrowed the list to [MainUiState.selectedCalendarDay] when a day is picked.
 */
@Composable
fun BillsScreen(
    state: MainUiState,
    onChannelFilterSelected: (PaymentChannel?) -> Unit,
    onFilterChange: ((TransactionFilter) -> TransactionFilter) -> Unit,
    onLedgerSelected: (Long) -> Unit,
    onAddLedger: (name: String, description: String) -> Unit,
    onCalendarMonthChange: (year: Int, month: Int) -> Unit,
    onCalendarDaySelected: (Int?) -> Unit,
    onTransactionClick: (Transaction) -> Unit,
    onQuickSimulate: () -> Unit,
    onOpenQuickRecord: () -> Unit = {},
    onPickReceiptImage: () -> Unit = {}
) {
    var calendarMode by rememberSaveable { mutableStateOf(false) }
    var ledgerPickerVisible by rememberSaveable { mutableStateOf(false) }
    var createLedgerVisible by rememberSaveable { mutableStateOf(false) }
    var queryText by remember { mutableStateOf(state.filter.query) }

    // Keep the text field in sync when the ViewModel clears / rewrites the query.
    LaunchedEffect(state.filter.query) {
        if (queryText != state.filter.query) queryText = state.filter.query
    }

    val grouped = remember(state.transactions) {
        state.transactions
            .groupBy { startOfDay(it.timestamp) }
            .entries
            .sortedByDescending { it.key }
            .map { entry -> entry.key to entry.value }
    }

    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 108.dp)
    ) {
        item {
            BillsTopBar(
                state = state,
                calendarMode = calendarMode,
                onToggleMode = { calendarMode = !calendarMode },
                onLedgerClick = { ledgerPickerVisible = true },
                onOpenQuickRecord = onOpenQuickRecord,
                onPickReceiptImage = onPickReceiptImage
            )
        }

        if (state.isOcrProcessing) {
            item {
                Spacer(Modifier.height(8.dp))
                OcrProgressBanner()
            }
        }

        item { Spacer(Modifier.height(8.dp)) }

        item {
            SearchField(
                query = queryText,
                onQueryChange = { value ->
                    queryText = value
                    onFilterChange { it.copy(query = value) }
                }
            )
        }

        item { Spacer(Modifier.height(10.dp)) }

        item {
            FilterChipRow(
                state = state,
                onChannelFilterSelected = onChannelFilterSelected,
                onFilterChange = onFilterChange
            )
        }

        item { Spacer(Modifier.height(12.dp)) }

        item { MonthStrip(state = state) }

        if (calendarMode) {
            item { Spacer(Modifier.height(12.dp)) }
            item {
                CalendarHeatmap(
                    state = state,
                    onMonthChange = onCalendarMonthChange,
                    onDaySelected = onCalendarDaySelected
                )
            }
        }

        item { Spacer(Modifier.height(8.dp)) }

        if (grouped.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Rounded.Receipt,
                    title = emptyTitle(state),
                    message = if (state.filter.query.isNotBlank() ||
                        state.filter.channel != null ||
                        state.filter.reimbursement != null ||
                        state.selectedCalendarDay != null
                    ) {
                        "换一个关键词、渠道或日期试试。"
                    } else {
                        "开启通知使用权后，微信 / 支付宝 / 银行的每一笔支付都会自动入账；也可以先手动记一笔试试。"
                    },
                    actionLabel = if (state.filter.query.isBlank()) "模拟一笔自动记账" else null,
                    onAction = if (state.filter.query.isBlank()) onQuickSimulate else null
                )
            }
        } else {
            grouped.forEach { pair ->
                val dayStart = pair.first
                val dayTransactions = pair.second
                item(key = "header-$dayStart") {
                    DayHeader(dayStart = dayStart, transactions = dayTransactions)
                }
                items(items = dayTransactions, key = { it.id }) { transaction ->
                    TransactionRow(
                        transaction = transaction,
                        onClick = { onTransactionClick(transaction) }
                    )
                }
            }
        }
    }

    if (ledgerPickerVisible) {
        LedgerPickerDialog(
            ledgers = state.ledgers,
            activeLedgerId = state.activeLedgerId,
            onSelect = { id ->
                onLedgerSelected(id)
                ledgerPickerVisible = false
            },
            onCreate = {
                ledgerPickerVisible = false
                createLedgerVisible = true
            },
            onDismiss = { ledgerPickerVisible = false }
        )
    }

    if (createLedgerVisible) {
        CreateLedgerDialog(
            onConfirm = { name, description ->
                onAddLedger(name, description)
                createLedgerVisible = false
            },
            onDismiss = { createLedgerVisible = false }
        )
    }
}

// ---------------------------------------------------------------------------
// 顶部 / 搜索 / 筛选
// ---------------------------------------------------------------------------

@Composable
private fun BillsTopBar(
    state: MainUiState,
    calendarMode: Boolean,
    onToggleMode: () -> Unit,
    onLedgerClick: () -> Unit,
    onOpenQuickRecord: () -> Unit,
    onPickReceiptImage: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "一笔",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "自动记账 · ${state.calendarMonth} 月已记 ${state.monthTransactionCount} 笔",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(Modifier.width(8.dp))

            LedgerPill(
                name = state.activeLedgerName,
                color = state.ledgers.firstOrNull { it.id == state.activeLedgerId }
                    ?.let { colorFromHex(it.colorHex) }
                    ?: MaterialTheme.colorScheme.primary,
                onClick = onLedgerClick
            )
        }

        Spacer(Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            // 两条零权限入口：速记（一句话解析）与识图（离线 OCR），全程不碰敏感权限。
            QuickActionPill(
                icon = Icons.Rounded.Bolt,
                label = "速记",
                contentDescription = "打开一句话速记",
                onClick = onOpenQuickRecord
            )

            Spacer(Modifier.width(8.dp))

            QuickActionPill(
                icon = Icons.Rounded.DocumentScanner,
                label = "识图",
                contentDescription = "选择支付截图离线识别",
                onClick = onPickReceiptImage
            )

            Spacer(Modifier.weight(1f))

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(modifier = Modifier.padding(2.dp)) {
                    ViewModeIcon(
                        icon = Icons.Rounded.ReceiptLong,
                        selected = !calendarMode,
                        contentDescription = "列表视图",
                        onClick = { if (calendarMode) onToggleMode() }
                    )
                    ViewModeIcon(
                        icon = Icons.Rounded.CalendarMonth,
                        selected = calendarMode,
                        contentDescription = "日历视图",
                        onClick = { if (!calendarMode) onToggleMode() }
                    )
                }
            }
        }
    }
}

/** 紧凑的「胶囊按钮」：图标 + 文字，用 tonal 底色承载零权限入口。 */
@Composable
private fun QuickActionPill(
    icon: ImageVector,
    label: String,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/** OCR 进行中的细线进度条 + 说明，只在 `state.isOcrProcessing` 为真时出现。 */
@Composable
private fun OcrProgressBanner() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                text = "正在离线识别支付截图...",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            )
        }
    }
}

@Composable
private fun LedgerPill(name: String, color: Color, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = color.copy(alpha = 0.14f),
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.MenuBook,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 84.dp)
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = "切换账本",
                tint = color,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun ViewModeIcon(
    icon: ImageVector,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                } else {
                    Color.Transparent
                }
            )
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(17.dp)
        )
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQueryChange(it.take(40)) },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        placeholder = { Text("搜索商家、备注或 #标签") },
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

@Composable
private fun FilterChipRow(
    state: MainUiState,
    onChannelFilterSelected: (PaymentChannel?) -> Unit,
    onFilterChange: ((TransactionFilter) -> TransactionFilter) -> Unit
) {
    val filter = state.filter
    val noneSelected = filter.channel == null && filter.reimbursement == null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SelectableChip(
            text = "全部",
            selected = noneSelected,
            onClick = {
                onFilterChange { it.copy(channel = null, reimbursement = null) }
            }
        )
        listOf(
            PaymentChannel.WECHAT,
            PaymentChannel.ALIPAY,
            PaymentChannel.BANK_CARD
        ).forEach { channel ->
            SelectableChip(
                text = channel.displayName,
                selected = filter.channel == channel && filter.reimbursement == null,
                onClick = {
                    onChannelFilterSelected(channel)
                    onFilterChange { it.copy(reimbursement = null) }
                }
            )
        }
        SelectableChip(
            text = "待报销",
            selected = filter.reimbursement == ReimbursementStatus.PENDING,
            accent = WarmAccent,
            onClick = {
                onChannelFilterSelected(null)
                onFilterChange { it.copy(reimbursement = ReimbursementStatus.PENDING) }
            }
        )
    }
}

/**
 * 月度概览 hero：深翠墨斜向渐变 + 白色高对比文本 + 半透明预算进度条。
 *
 * 预算只统计当前账本下的分类预算；一个预算都没设时整条进度区不出现，避免出现 0/0 的空条。
 */
@Composable
private fun MonthStrip(state: MainUiState) {
    val budgetCents = state.categoryBudgets
        .filter { it.ledgerId == state.activeLedgerId }
        .sumOf { it.monthlyLimitCents }
    val budgetRatio = if (budgetCents > 0L) {
        (state.monthExpenseCents.toFloat() / budgetCents.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val onCard = Color.White

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    listOf(LocalYiBiPalette.current.heroStart, LocalYiBiPalette.current.heroEnd)
                )
            )
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${state.calendarMonth} 月支出",
                style = MaterialTheme.typography.labelLarge,
                color = onCard.copy(alpha = 0.82f),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "已记 ${state.monthTransactionCount} 笔",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = onCard.copy(alpha = 0.70f)
            )
        }

        Spacer(Modifier.height(5.dp))

        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = "¥",
                style = MaterialTheme.typography.titleMedium.tnum(),
                color = onCard.copy(alpha = 0.90f),
                modifier = Modifier.padding(bottom = 3.dp)
            )
            Spacer(Modifier.width(2.dp))
            Text(
                text = formatCentsGrouped(state.monthExpenseCents),
                style = MaterialTheme.typography.displaySmall.tnum(),
                fontWeight = FontWeight.Bold,
                color = onCard,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.height(14.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            HeroFigure(
                label = "收入",
                value = "¥" + formatCentsGrouped(state.monthIncomeCents),
                modifier = Modifier.weight(1f)
            )
            HeroFigure(
                label = "结余",
                value = "¥" + formatCentsGrouped(state.monthBalanceCents),
                modifier = Modifier.weight(1f)
            )
        }

        if (budgetCents > 0L) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "本月预算",
                    style = MaterialTheme.typography.labelSmall,
                    color = onCard.copy(alpha = 0.72f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "¥" + formatCentsGrouped(budgetCents),
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = onCard.copy(alpha = 0.90f),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${(budgetRatio * 100f).toInt()}%",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    fontWeight = FontWeight.SemiBold,
                    color = onCard
                )
            }
            Spacer(Modifier.height(7.dp))
            BudgetProgressBar(progress = budgetRatio)
        }
    }
}

/** hero 里的次级指标：小标签 + 半粗等宽金额，白字承载在渐变上。 */
@Composable
private fun HeroFigure(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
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

/** 半透明轨道 + 白色填充：不抢 hero 的视觉重心，又能一眼看出预算余量。 */
@Composable
private fun BudgetProgressBar(progress: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(Color.White.copy(alpha = 0.20f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(3.dp))
                .background(Color.White.copy(alpha = 0.88f))
        )
    }
}

/** 等宽数字：金额列左右对齐，滚动或动画时不会抖动。 */
private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

// ---------------------------------------------------------------------------
// 日历热力图
// ---------------------------------------------------------------------------

@Composable
private fun CalendarHeatmap(
    state: MainUiState,
    onMonthChange: (Int, Int) -> Unit,
    onDaySelected: (Int?) -> Unit
) {
    val yearMonth = YearMonth.of(state.calendarYear, state.calendarMonth)
    val daysInMonth = yearMonth.lengthOfMonth()
    // Monday-first grid: `DayOfWeek.value` is 1 (Mon) .. 7 (Sun).
    val leadingBlanks = yearMonth.atDay(1).dayOfWeek.value - 1
    val maxExpense = state.calendarDaySummaries.values.maxOfOrNull { it.expenseCents } ?: 0L
    val today = LocalDate.now()
    val isCurrentMonth = today.year == state.calendarYear && today.monthValue == state.calendarMonth

    val cells = remember(state.calendarYear, state.calendarMonth) {
        val list = mutableListOf<Int?>()
        repeat(leadingBlanks) { list.add(null) }
        for (day in 1..daysInMonth) list.add(day)
        while (list.size % 7 != 0) list.add(null)
        list.toList()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        val previous = yearMonth.minusMonths(1)
                        onMonthChange(previous.year, previous.monthValue)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronLeft,
                        contentDescription = "上个月",
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = "${state.calendarYear} 年 ${state.calendarMonth} 月",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (!isCurrentMonth) {
                    TextButton(onClick = { onMonthChange(today.year, today.monthValue) }) {
                        Text("回本月", style = MaterialTheme.typography.labelMedium)
                    }
                }
                IconButton(
                    onClick = {
                        val next = yearMonth.plusMonths(1)
                        onMonthChange(next.year, next.monthValue)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "下个月",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth()) {
                listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            cells.chunked(7).forEach { week ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    week.forEach { day ->
                        Box(modifier = Modifier.weight(1f)) {
                            if (day == null) {
                                Spacer(Modifier.height(46.dp))
                            } else {
                                CalendarDayCell(
                                    day = day,
                                    summaryExpense = state.calendarDaySummaries[day]?.expenseCents
                                        ?: 0L,
                                    summaryIncome = state.calendarDaySummaries[day]?.incomeCents
                                        ?: 0L,
                                    maxExpense = maxExpense,
                                    selected = state.selectedCalendarDay == day,
                                    isToday = isCurrentMonth && today.dayOfMonth == day,
                                    onClick = {
                                        onDaySelected(
                                            if (state.selectedCalendarDay == day) null else day
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "颜色越深 = 当天支出越高",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                if (state.selectedCalendarDay != null) {
                    TextButton(onClick = { onDaySelected(null) }) {
                        Text("清除日期筛选", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarDayCell(
    day: Int,
    summaryExpense: Long,
    summaryIncome: Long,
    maxExpense: Long,
    selected: Boolean,
    isToday: Boolean,
    onClick: () -> Unit
) {
    val ratio = if (maxExpense > 0L) {
        (summaryExpense.toFloat() / maxExpense.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    // Empty days keep a faint track so the grid still reads as a calendar.
    val alpha = if (summaryExpense > 0L) 0.16f + 0.62f * ratio else 0.04f
    val fill = MaterialTheme.colorScheme.primary.copy(alpha = alpha)
    val ringColor = when {
        selected -> MaterialTheme.colorScheme.primary
        isToday -> MaterialTheme.colorScheme.secondary
        else -> Color.Transparent
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(fill)
            .then(
                if (ringColor == Color.Transparent) {
                    Modifier
                } else {
                    Modifier.border(1.5.dp, ringColor, RoundedCornerShape(10.dp))
                }
            )
            .clickable { onClick() }
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = day.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
            color = if (isToday) {
                MaterialTheme.colorScheme.secondary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
        if (summaryExpense > 0L) {
            Text(
                text = formatCents(summaryExpense),
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        } else if (summaryIncome > 0L) {
            Text(
                text = "+" + formatCents(summaryIncome),
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = IncomeGreen,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 列表
// ---------------------------------------------------------------------------

private fun emptyTitle(state: MainUiState): String = when {
    state.filter.query.isNotBlank() -> "没有匹配「${state.filter.query}」的账单"
    state.selectedCalendarDay != null ->
        "${state.calendarMonth} 月 ${state.selectedCalendarDay} 日没有账单"
    state.filter.reimbursement == ReimbursementStatus.PENDING -> "没有待报销的账单"
    state.filter.channel != null -> "该渠道暂无账单"
    else -> "还没有任何账单"
}

@Composable
private fun DayHeader(dayStart: Long, transactions: List<Transaction>) {
    val expense = transactions
        .filter { it.type == TransactionType.EXPENSE }
        .sumOf { it.amountCents }
    val income = transactions
        .filter { it.type == TransactionType.INCOME }
        .sumOf { it.amountCents }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatDateHeader(dayStart),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        if (expense > 0L) {
            Text(
                text = "支 ${formatCents(expense)}",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (income > 0L) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = "收 ${formatCents(income)}",
                style = MaterialTheme.typography.labelSmall.tnum(),
                color = IncomeGreen
            )
        }
    }
}

@Composable
private fun TransactionRow(transaction: Transaction, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 3.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onClick() }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryAvatar(
                iconName = transaction.categoryIcon.ifBlank { "category" },
                colorHex = transaction.categoryColorHex
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = transaction.merchant.ifBlank { "未知商户" },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (transaction.reimbursementStatus != ReimbursementStatus.NONE) {
                        Spacer(Modifier.width(6.dp))
                        ReimbursementBadge(transaction.reimbursementStatus)
                    }
                }
                Spacer(Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChannelPill(channel = transaction.channel)
                    Text(
                        text = formatTime(transaction.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "· ${transaction.categoryName.ifBlank { "未分类" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 88.dp)
                    )
                }
                if (transaction.tags.isNotEmpty()) {
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        transaction.tags.take(3).forEach { tag ->
                            TagChip(tag = tag)
                        }
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = signedAmount(transaction),
                    style = MaterialTheme.typography.titleMedium.tnum(),
                    fontWeight = FontWeight.Bold,
                    color = typeColor(transaction.type),
                    maxLines = 1
                )
                if (!transaction.isConfirmed) {
                    Text(
                        text = "待确认",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (transaction.note.isNotBlank()) {
                    Text(
                        text = transaction.note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 104.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ReimbursementBadge(status: ReimbursementStatus) {
    val tint = when (status) {
        ReimbursementStatus.PENDING -> WarmAccent
        ReimbursementStatus.REIMBURSED -> IncomeGreen
        ReimbursementStatus.NONE -> return
    }
    Surface(shape = RoundedCornerShape(6.dp), color = tint.copy(alpha = 0.14f)) {
        Text(
            text = status.displayName,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = tint,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun TagChip(tag: String) {
    Surface(
        shape = RoundedCornerShape(7.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
    ) {
        Text(
            text = "#$tag",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
        )
    }
}

private fun signedAmount(transaction: Transaction): String {
    val body = formatCents(transaction.amountCents)
    return when (transaction.type) {
        TransactionType.EXPENSE -> "-¥$body"
        TransactionType.INCOME -> "+¥$body"
        TransactionType.TRANSFER -> "¥$body"
    }
}

// ---------------------------------------------------------------------------
// 账本选择 / 新建
// ---------------------------------------------------------------------------

@Composable
private fun LedgerPickerDialog(
    ledgers: List<LedgerBook>,
    activeLedgerId: Long,
    onSelect: (Long) -> Unit,
    onCreate: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        title = { Text("选择账本", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (ledgers.isEmpty()) {
                    Text(
                        text = "还没有账本，先新建一个吧",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                ledgers.forEach { ledger ->
                    val selected = ledger.id == activeLedgerId
                    val tint = colorFromHex(ledger.colorHex)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) {
                                    tint.copy(alpha = 0.12f)
                                } else {
                                    Color.Transparent
                                }
                            )
                            .clickable { onSelect(ledger.id) }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .background(tint.copy(alpha = 0.18f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MenuBook,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ledger.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) {
                                    FontWeight.SemiBold
                                } else {
                                    FontWeight.Normal
                                },
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (ledger.description.isNotBlank()) {
                                Text(
                                    text = ledger.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (selected) {
                            Text(
                                text = "当前",
                                style = MaterialTheme.typography.labelSmall,
                                color = tint
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onCreate() }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "新建账本",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun CreateLedgerDialog(
    onConfirm: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        title = { Text("新建账本", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(18) },
                    label = { Text("账本名称") },
                    placeholder = { Text("例如：装修专项") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(40) },
                    label = { Text("说明（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, description) },
                enabled = name.isNotBlank()
            ) {
                Text("创建")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
