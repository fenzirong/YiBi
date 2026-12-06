package com.autoledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.Category
import com.autoledger.app.model.LedgerBook
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ReimbursementStatus
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.WarmAccent
import com.autoledger.app.ui.theme.channelColor
import com.autoledger.app.ui.theme.typeColor
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToLong

/**
 * Add / edit sheet for one ledger row.
 *
 * Everything that can change a stored row is here: direction, amount, merchant, category, channel,
 * account (and the destination account for a transfer), the book the row belongs to, free-form
 * tags and the reimbursement flag.
 *
 * @param initial `null` when creating a new transaction, otherwise the row being edited
 * @param categories every category; the picker only shows those matching the current direction
 * @param accounts every account; used for the "从哪个账户" / "转到哪个账户" pickers
 * @param ledgers every book; the picker is hidden unless the user keeps more than one
 * @param activeLedgerId book pre-selected when [initial] is null
 * @param onSave 保存回调；末尾的 `timestamp` 就是「订单日期与时间」里选中的入账时刻，
 *   编辑已有账单时默认沿用原时间，新建时默认「现在」
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionEditorDialog(
    initial: Transaction?,
    categories: List<Category>,
    accounts: List<Account>,
    ledgers: List<LedgerBook>,
    activeLedgerId: Long,
    onDismiss: () -> Unit,
    onSave: (
        existingId: Long?,
        amountCents: Long,
        type: TransactionType,
        categoryId: Long,
        merchant: String,
        channel: PaymentChannel,
        note: String,
        ledgerId: Long,
        accountId: Long?,
        toAccountId: Long?,
        tags: List<String>,
        reimbursementStatus: ReimbursementStatus,
        timestamp: Long
    ) -> Unit,
    onDelete: (Long) -> Unit
) {
    val isEditing = initial != null
    val fallbackType = initial?.type ?: TransactionType.EXPENSE

    var type by remember(initial?.id) { mutableStateOf(fallbackType) }
    var amountText by remember(initial?.id) {
        mutableStateOf(initial?.let { formatCents(it.amountCents) } ?: "")
    }
    var merchant by remember(initial?.id) { mutableStateOf(initial?.merchant ?: "") }
    var note by remember(initial?.id) { mutableStateOf(initial?.note ?: "") }
    var channel by remember(initial?.id) {
        mutableStateOf(initial?.channel ?: PaymentChannel.MANUAL)
    }
    var selectedCategoryId by remember(initial?.id) {
        mutableStateOf(
            initial?.categoryId
                ?: categories.firstOrNull { it.type == fallbackType }?.id
                ?: 0L
        )
    }
    var ledgerId by remember(initial?.id) {
        mutableStateOf(initial?.ledgerId?.takeIf { it > 0L } ?: activeLedgerId)
    }
    var accountId by remember(initial?.id) {
        mutableStateOf(initial?.accountId ?: accountForChannel(accounts, channel))
    }
    var toAccountId by remember(initial?.id) { mutableStateOf(initial?.toAccountId) }
    var tagsText by remember(initial?.id) {
        mutableStateOf(initial?.tags?.joinToString(", ") ?: "")
    }
    var reimbursement by remember(initial?.id) {
        mutableStateOf(initial?.reimbursementStatus ?: ReimbursementStatus.NONE)
    }
    // 订单日期与时间：编辑时沿用原时间，新建时用「现在」。
    var selectedTimestamp by remember(initial?.id) {
        mutableStateOf(initial?.timestamp ?: System.currentTimeMillis())
    }
    var showDatePicker by remember { mutableStateOf(false) }

    val directionLabels = listOf("支出", "收入", "转账")
    val directionIndex = when (type) {
        TransactionType.EXPENSE -> 0
        TransactionType.INCOME -> 1
        TransactionType.TRANSFER -> 2
    }

    val visibleCategories = categories.filter { it.type == type }
    val amountCents = remember(amountText) { parseAmountCents(amountText) }
    val tags = remember(tagsText) { parseTags(tagsText) }
    val isTransfer = type == TransactionType.TRANSFER
    val canSave = amountCents > 0L &&
        (selectedCategoryId != 0L || isTransfer) &&
        (!isTransfer || (accountId != null && toAccountId != null && accountId != toAccountId))

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 3.dp,
            shadowElevation = 10.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 20.dp)
            ) {
                // ---- 标题 --------------------------------------------------
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (isEditing) "编辑账单" else "记一笔",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    if (isEditing && initial != null) {
                        TextButton(
                            onClick = {
                                onDelete(initial.id)
                                onDismiss()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "删除",
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // ---- 方向选择 ----------------------------------------------
                SegmentedChoice(
                    options = directionLabels,
                    selectedIndex = directionIndex,
                    onSelect = { index ->
                        val next = when (index) {
                            1 -> TransactionType.INCOME
                            2 -> TransactionType.TRANSFER
                            else -> TransactionType.EXPENSE
                        }
                        if (next != type) {
                            type = next
                            val stillValid = categories.any {
                                it.id == selectedCategoryId && it.type == next
                            }
                            if (!stillValid) {
                                selectedCategoryId =
                                    categories.firstOrNull { it.type == next }?.id ?: 0L
                            }
                            if (next == TransactionType.TRANSFER) {
                                if (accountId == null) accountId = accounts.firstOrNull()?.id
                                if (toAccountId == null) {
                                    toAccountId = accounts.firstOrNull { it.id != accountId }?.id
                                }
                            } else {
                                toAccountId = null
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(18.dp))

                // ---- 金额 --------------------------------------------------
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "¥",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = typeColor(type),
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        OutlinedTextField(
                            value = amountText,
                            onValueChange = { input ->
                                amountText = input.filter { it.isDigit() || it == '.' }.take(12)
                            },
                            placeholder = { Text("0.00") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))

                // ---- 订单日期与时间 ----------------------------------------
                // 「今天 / 昨天」只改日期，时分保持不变 —— 补记昨晚的账时不用重新挑时间。
                val dayOffset = dayOffsetOf(selectedTimestamp)
                val pendingMoment = Calendar.getInstance().apply { timeInMillis = selectedTimestamp }
                val pendingHour = pendingMoment.get(Calendar.HOUR_OF_DAY)
                val pendingMinute = pendingMoment.get(Calendar.MINUTE)

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "订单日期与时间",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = formatOrderDateTime(selectedTimestamp),
                                    style = MaterialTheme.typography.titleSmall
                                        .copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            if (dayOffset > 0) {
                                Text(
                                    text = "${dayOffset} 天前",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = WarmAccent
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SelectableChip(
                                text = "今天",
                                selected = dayOffset == 0,
                                onClick = {
                                    selectedTimestamp = dayWithTime(0, pendingHour, pendingMinute)
                                }
                            )
                            SelectableChip(
                                text = "昨天",
                                selected = dayOffset == 1,
                                onClick = {
                                    selectedTimestamp = dayWithTime(-1, pendingHour, pendingMinute)
                                }
                            )
                            SelectableChip(
                                text = "选择日期",
                                selected = false,
                                onClick = { showDatePicker = true }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // ---- 商户 / 来源 -------------------------------------------
                OutlinedTextField(
                    value = merchant,
                    onValueChange = { merchant = it.take(40) },
                    label = {
                        Text(
                            when (type) {
                                TransactionType.INCOME -> "来源"
                                TransactionType.TRANSFER -> "转账说明"
                                TransactionType.EXPENSE -> "商家 / 对方"
                            }
                        )
                    },
                    placeholder = { Text("例如：星巴克、工资") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                // ---- 分类 --------------------------------------------------
                Spacer(Modifier.height(16.dp))
                SectionLabel("分类")
                Spacer(Modifier.height(8.dp))

                if (visibleCategories.isEmpty()) {
                    Text(
                        text = if (isTransfer) {
                            "暂无转账分类，可直接保存，分类会自动留空"
                        } else {
                            "暂无分类，请先到「规则」页新增"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    visibleCategories.chunked(4).forEach { rowCategories ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            rowCategories.forEach { category ->
                                CategoryPickerTile(
                                    category = category,
                                    selected = category.id == selectedCategoryId,
                                    onClick = { selectedCategoryId = category.id },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            repeat(4 - rowCategories.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }

                // ---- 支付渠道 ----------------------------------------------
                if (!isTransfer) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("支付渠道")
                    Spacer(Modifier.height(8.dp))
                    Column {
                        PaymentChannel.values().toList().chunked(3).forEach { rowChannels ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowChannels.forEach { option ->
                                    OptionTile(
                                        label = option.displayName,
                                        selected = option == channel,
                                        accent = channelColor(option),
                                        onClick = {
                                            channel = option
                                            // Follow the channel with a sensible account.
                                            accountForChannel(accounts, option)?.let { match ->
                                                accountId = match
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowChannels.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // ---- 账户 --------------------------------------------------
                if (accounts.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel(if (isTransfer) "转出账户" else "账户")
                    Spacer(Modifier.height(8.dp))
                    Column {
                        accounts.chunked(3).forEach { rowAccounts ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowAccounts.forEach { account ->
                                    OptionTile(
                                        label = account.name,
                                        selected = account.id == accountId,
                                        accent = colorFromHex(account.colorHex),
                                        onClick = {
                                            accountId = account.id
                                            if (toAccountId == account.id) {
                                                toAccountId = accounts.firstOrNull {
                                                    it.id != account.id
                                                }?.id
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowAccounts.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                if (isTransfer && accounts.size > 1) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("转入账户")
                    Spacer(Modifier.height(8.dp))
                    Column {
                        accounts.filter { it.id != accountId }.chunked(3).forEach { rowAccounts ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowAccounts.forEach { account ->
                                    OptionTile(
                                        label = account.name,
                                        selected = account.id == toAccountId,
                                        accent = IncomeGreen,
                                        onClick = { toAccountId = account.id },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                repeat(3 - rowAccounts.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }

                // ---- 账本 --------------------------------------------------
                if (ledgers.size > 1) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("记账到")
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ledgers.take(3).forEach { ledger ->
                            OptionTile(
                                label = ledger.name,
                                selected = ledger.id == ledgerId,
                                accent = colorFromHex(ledger.colorHex),
                                onClick = { ledgerId = ledger.id },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat((3 - ledgers.size).coerceAtLeast(0)) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }

                // ---- 报销 --------------------------------------------------
                if (!isTransfer) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("报销状态")
                    Spacer(Modifier.height(8.dp))
                    SegmentedChoice(
                        options = listOf("无需", "待报销", "已报销"),
                        selectedIndex = when (reimbursement) {
                            ReimbursementStatus.NONE -> 0
                            ReimbursementStatus.PENDING -> 1
                            ReimbursementStatus.REIMBURSED -> 2
                        },
                        onSelect = { index ->
                            reimbursement = when (index) {
                                1 -> ReimbursementStatus.PENDING
                                2 -> ReimbursementStatus.REIMBURSED
                                else -> ReimbursementStatus.NONE
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // ---- 标签 --------------------------------------------------
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it.take(80) },
                    label = { Text("标签（用逗号分隔）") },
                    placeholder = { Text("出差, 报销, 聚会") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                if (tags.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.take(4).forEach { tag ->
                            TagPill(tag = tag)
                        }
                    }
                }

                // ---- 备注 --------------------------------------------------
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(120) },
                    label = { Text("备注（可选）") },
                    singleLine = false,
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                if (isEditing && initial != null) {
                    Spacer(Modifier.height(10.dp))
                    val stamp = buildString {
                        append("原始渠道：")
                        append(initial.channel.displayName)
                        initial.cardLast4?.let { append(" · 尾号 $it") }
                        if (initial.accountName.isNotBlank()) append(" · ${initial.accountName}")
                    }
                    Text(
                        text = stamp,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // ---- 底部操作 ----------------------------------------------
                Spacer(Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onSave(
                                initial?.id,
                                amountCents,
                                type,
                                selectedCategoryId,
                                merchant,
                                channel,
                                note,
                                ledgerId,
                                accountId,
                                if (isTransfer) toAccountId else null,
                                tags,
                                reimbursement,
                                selectedTimestamp
                            )
                        },
                        enabled = canSave,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (isEditing) "保存修改" else "保存")
                    }
                }
            }
        }
    }

    // ---- 选择日期：只换日历日，时分沿用当前值 --------------------------
    if (showDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = datePickerMillisOf(selectedTimestamp)
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val picked = pickerState.selectedDateMillis
                        if (picked != null) {
                            selectedTimestamp = mergePickedDate(picked, selectedTimestamp)
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("取消")
                }
            }
        ) {
            DatePicker(state = pickerState, showModeToggle = false)
        }
    }
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

/** `"1,234.5"` / `"¥35.80"` -> cents, never negative. */
private fun parseAmountCents(text: String): Long {
    val cleaned = text
        .replace(",", "")
        .replace("¥", "")
        .replace("￥", "")
        .trim()
    val parsed = cleaned.toDoubleOrNull() ?: 0.0
    return (parsed * 100.0).roundToLong().coerceAtLeast(0L)
}

/** `"出差, 报销 聚会"` -> `["出差", "报销", "聚会"]` (deduplicated, leading `#` stripped). */
private fun parseTags(text: String): List<String> {
    val result = LinkedHashSet<String>()
    text.split(',', '，', '、', ' ', '\n', '\t').forEach { raw ->
        val tag = raw.trim().removePrefix("#").take(16)
        if (tag.isNotEmpty()) result.add(tag)
    }
    return result.toList()
}

/** Default account for a payment channel: 微信 -> 微信零钱, 支付宝 -> 支付宝余额, … */
private fun accountForChannel(accounts: List<Account>, channel: PaymentChannel): Long? {
    val wanted = when (channel) {
        PaymentChannel.WECHAT -> AccountType.WECHAT
        PaymentChannel.ALIPAY -> AccountType.ALIPAY
        PaymentChannel.BANK_CARD, PaymentChannel.UNIONPAY -> AccountType.DEBIT_CARD
        PaymentChannel.MANUAL, PaymentChannel.OTHER_APP -> null
    }
    if (wanted == null) return accounts.firstOrNull()?.id
    return accounts.firstOrNull { it.type == wanted }?.id ?: accounts.firstOrNull()?.id
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun CategoryPickerTile(
    category: Category,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint = colorFromHex(category.colorHex)
    Column(
        modifier = modifier
            .clickable { onClick() }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(
                    color = if (selected) tint.copy(alpha = 0.22f) else tint.copy(alpha = 0.10f),
                    shape = CircleShape
                )
                .then(
                    if (selected) Modifier.border(1.5.dp, tint, CircleShape) else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = categoryIconFor(category.iconName),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(21.dp)
            )
        }
        Spacer(Modifier.height(4.dp))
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
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun OptionTile(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            accent.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        border = if (selected) {
            BorderStroke(1.dp, accent.copy(alpha = 0.5f))
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 2.dp)
        )
    }
}

@Composable
private fun TagPill(tag: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Text(
            text = "#$tag",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

/** Non-composable helper so callers can tint an amount consistently. */
fun amountToneColor(type: TransactionType): Color =
    if (type == TransactionType.INCOME) IncomeGreen else typeColor(type)

// ---------------------------------------------------------------------------
// 订单日期与时间
// ---------------------------------------------------------------------------

/** `2026-12-05 14:23` —— 编辑器里显示订单时刻的统一格式。 */
private fun formatOrderDateTime(timestamp: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(timestamp))

/** 距今差几天：0 = 今天，1 = 昨天，2 = 前天……（按自然日算，不看时分）。 */
private fun dayOffsetOf(timestamp: Long): Int {
    val targetStart = Calendar.getInstance().apply {
        timeInMillis = timestamp
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val todayStart = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    return ((todayStart - targetStart) / 86_400_000L).toInt()
}

/** 把「今天 / 昨天」套到 [hourOfDay]:[minute] 上，返回新的时间戳。 */
private fun dayWithTime(dayOffset: Int, hourOfDay: Int, minute: Int): Long =
    Calendar.getInstance().apply {
        add(Calendar.DAY_OF_MONTH, dayOffset)
        set(Calendar.HOUR_OF_DAY, hourOfDay)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

/** Material DatePicker 用「UTC 零点毫秒数」表示选中的是哪一天。 */
private fun datePickerMillisOf(timestamp: Long): Long {
    val local = Calendar.getInstance().apply { timeInMillis = timestamp }
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(
            local.get(Calendar.YEAR),
            local.get(Calendar.MONTH),
            local.get(Calendar.DAY_OF_MONTH)
        )
    }.timeInMillis
}

/** 取 DatePicker 选中的日期，但保留原时间戳的时分。 */
private fun mergePickedDate(datePickerMillis: Long, baseTimestamp: Long): Long {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = datePickerMillis
    }
    return Calendar.getInstance().apply {
        timeInMillis = baseTimestamp
        // 先归到 1 号再改年月：否则 31 号切到 30 天的月份会被 Calendar 自动进位到下个月。
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.YEAR, utc.get(Calendar.YEAR))
        set(Calendar.MONTH, utc.get(Calendar.MONTH))
        set(Calendar.DAY_OF_MONTH, utc.get(Calendar.DAY_OF_MONTH))
    }.timeInMillis
}
