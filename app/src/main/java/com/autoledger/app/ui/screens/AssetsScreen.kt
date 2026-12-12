package com.autoledger.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.SwapHoriz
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.app.model.Account
import com.autoledger.app.model.AccountType
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.OwnedItem
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.WishItem
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.EmptyState
import com.autoledger.app.ui.components.colorFromHex
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.components.formatCentsGrouped
import com.autoledger.app.ui.components.formatShortDate
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.LocalYiBiPalette
import com.autoledger.app.ui.theme.WarmAccent
import kotlin.math.roundToLong

/**
 * 资产 tab: two segments behind one title.
 *
 *  - 资金账户: net worth hero, account cards (assets / liabilities) and the reimbursement inbox;
 *  - 归物本: v1.5.0 belongings ledger (see [ItemsScreen]) — 实物估值、日均成本、收纳位置、
 *    保修 / 有效期提醒与心愿单。
 *
 * Balance convention (see `LedgerRepository`): asset accounts hold "money you have", liability
 * accounts hold "money you owe". Both are positive numbers in their own sense, so
 * `净资产 = 总资产 - 总负债` is the only subtraction in the app.
 */
@Composable
fun AssetsScreen(
    state: MainUiState,
    onAddAccount: (name: String, type: AccountType, balanceCents: Long, creditLimitCents: Long, cardLast4: String?) -> Unit,
    onUpdateAccountBalance: (Account, Long) -> Unit,
    onDeleteAccount: (Long) -> Unit,
    onTransfer: (fromAccountId: Long, toAccountId: Long, amountCents: Long, note: String) -> Unit,
    onMarkReimbursed: (Long) -> Unit,
    onSaveOwnedItem: (OwnedItem, Boolean) -> Unit = { _, _ -> },
    onDeleteOwnedItem: (Long) -> Unit = {},
    onCheckInOwnedItem: (Long) -> Unit = {},
    onRetireOrSellOwnedItem: (OwnedItem, ItemStatus, Long, Long, Boolean) -> Unit = { _, _, _, _, _ -> },
    onSaveWishItem: (WishItem) -> Unit = {},
    onDeleteWishItem: (Long) -> Unit = {},
    onConvertWishToOwnedItem: (WishItem, Long, String, Boolean) -> Unit = { _, _, _, _ -> },
    onCopyItemPhoto: (Uri) -> String? = { null }
) {
    var addDialogVisible by remember { mutableStateOf(false) }
    var transferDialogVisible by remember { mutableStateOf(false) }
    var balanceTarget by remember { mutableStateOf<Account?>(null) }
    var segment by rememberSaveable { mutableStateOf(0) }

    val assets = state.assetAccounts
    val liabilities = state.liabilityAccounts
    val accountCount = assets.size + liabilities.size
    val itemCount = state.ownedItems.size

    Column(modifier = Modifier.fillMaxWidth()) {
        AssetsSegmentHeader(
            segment = segment,
            accountCount = accountCount,
            itemCount = itemCount,
            activeLedgerName = state.activeLedgerName,
            onSelect = { segment = it }
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (segment == 1) {
                ItemsScreen(
                    state = state,
                    onSaveOwnedItem = onSaveOwnedItem,
                    onDeleteOwnedItem = onDeleteOwnedItem,
                    onCheckInOwnedItem = onCheckInOwnedItem,
                    onRetireOrSellOwnedItem = onRetireOrSellOwnedItem,
                    onSaveWishItem = onSaveWishItem,
                    onDeleteWishItem = onDeleteWishItem,
                    onConvertWishToOwnedItem = onConvertWishToOwnedItem,
                    onCopyItemPhoto = onCopyItemPhoto
                )
            }

            if (segment == 0) {
                AssetsAccountsTab(
                    state = state,
                    accountCount = accountCount,
                    assets = assets,
                    liabilities = liabilities,
                    onAddAccountClick = { addDialogVisible = true },
                    onTransferClick = { if (accountCount >= 2) transferDialogVisible = true },
                    onAccountClick = { balanceTarget = it },
                    onMarkReimbursed = onMarkReimbursed
                )
            }
        }
    }

    if (addDialogVisible) {
        AddAccountDialog(
            onConfirm = { name, type, balance, limit, last4 ->
                onAddAccount(name, type, balance, limit, last4)
                addDialogVisible = false
            },
            onDismiss = { addDialogVisible = false }
        )
    }

    if (transferDialogVisible) {
        TransferDialog(
            accounts = state.accounts,
            onConfirm = { fromId, toId, amount, note ->
                onTransfer(fromId, toId, amount, note)
                transferDialogVisible = false
            },
            onDismiss = { transferDialogVisible = false }
        )
    }

    val editing = balanceTarget
    if (editing != null) {
        BalanceDialog(
            account = editing,
            onSave = { newBalance ->
                onUpdateAccountBalance(editing, newBalance)
                balanceTarget = null
            },
            onDelete = {
                onDeleteAccount(editing.id)
                balanceTarget = null
            },
            onDismiss = { balanceTarget = null }
        )
    }
}

// ---------------------------------------------------------------------------
// 资金账户（原有净资产 / 账户 / 待报销列表）
// ---------------------------------------------------------------------------

/** 「资金账户」这一段的全部内容：净资产 hero、资产与负债账户卡片、待报销收件箱。 */
@Composable
private fun AssetsAccountsTab(
    state: MainUiState,
    accountCount: Int,
    assets: List<Account>,
    liabilities: List<Account>,
    onAddAccountClick: () -> Unit,
    onTransferClick: () -> Unit,
    onAccountClick: (Account) -> Unit,
    onMarkReimbursed: (Long) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 108.dp)
    ) {
        item {
            NetWorthHero(
                state = state,
                onAddAccount = onAddAccountClick,
                onTransfer = onTransferClick
            )
        }

        item { Spacer(Modifier.height(16.dp)) }

        if (accountCount == 0) {
            item {
                EmptyState(
                    icon = Icons.Rounded.AccountBalanceWallet,
                    title = "还没有账户",
                    message = "添加微信零钱、储蓄卡或信用卡，净资产就能自动算出来。",
                    actionLabel = "新增账户",
                    onAction = onAddAccountClick
                )
            }
        } else {
            if (assets.isNotEmpty()) {
                item { GroupHeader("资产账户", assets.size) }
                assets.forEach { account ->
                    item(key = "asset-${account.id}") {
                        AccountCard(
                            account = account,
                            onClick = { onAccountClick(account) }
                        )
                    }
                }
            }

            if (liabilities.isNotEmpty()) {
                item { Spacer(Modifier.height(10.dp)) }
                item { GroupHeader("负债账户", liabilities.size) }
                liabilities.forEach { account ->
                    item(key = "liability-${account.id}") {
                        AccountCard(
                            account = account,
                            onClick = { onAccountClick(account) }
                        )
                    }
                }
            }
        }

        if (state.pendingReimbursementTransactions.isNotEmpty()) {
            item { Spacer(Modifier.height(12.dp)) }
            item {
                ReimbursementCard(
                    transactions = state.pendingReimbursementTransactions,
                    totalCents = state.pendingReimbursementCents,
                    onMarkReimbursed = onMarkReimbursed
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 资金账户 / 归物本 分段切换
// ---------------------------------------------------------------------------

/**
 * 资产 tab 的顶部标题与两段切换器。
 *
 * 资产从前只有「净资产 + 账户」一件事，v1.5.0 把归物本并进同一页：同一笔钱的两种视角 ——
 * 账户里躺着多少，家里这些物件又值多少、每天花掉多少。两段切换共享一个标题区，
 * 换段时只有下方内容换，标题不跳。
 */
@Composable
private fun AssetsSegmentHeader(
    segment: Int,
    accountCount: Int,
    itemCount: Int,
    activeLedgerName: String,
    onSelect: (Int) -> Unit
) {
    val title = if (segment == 0) "资产" else "归物本"
    val subtitle = if (segment == 0) {
        "$accountCount 个账户 · $activeLedgerName"
    } else {
        "$itemCount 件物品 · 闲置、折旧、保修都在这"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 14.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        AssetSegmentPill(segment = segment, itemCount = itemCount, onSelect = onSelect)
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun AssetSegmentPill(segment: Int, itemCount: Int, onSelect: (Int) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            SegmentHalf(
                label = "资金账户",
                selected = segment == 0,
                badgeCount = null,
                onClick = { onSelect(0) },
                modifier = Modifier.weight(1f)
            )
            SegmentHalf(
                label = "归物本",
                selected = segment == 1,
                badgeCount = itemCount,
                onClick = { onSelect(1) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SegmentHalf(
    label: String,
    selected: Boolean,
    badgeCount: Int?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(11.dp),
        color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
        shadowElevation = if (selected) 1.dp else 0.dp,
        border = if (selected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        } else {
            null
        }
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            if (badgeCount != null && badgeCount > 0) {
                Spacer(Modifier.width(5.dp))
                Surface(
                    shape = RoundedCornerShape(percent = 50),
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
                    }
                ) {
                    Text(
                        text = badgeCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 净资产 hero
// ---------------------------------------------------------------------------

/** Tabular figures: every numeral on this screen is a ledger figure and must line up. */
private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

@Composable
private fun NetWorthHero(
    state: MainUiState,
    onAddAccount: () -> Unit,
    onTransfer: () -> Unit
) {
    val palette = LocalYiBiPalette.current
    val gradient = Brush.linearGradient(listOf(palette.wealthStart, palette.wealthEnd))
    val onCard = Color.White
    val gold = palette.accentGold
    val net = state.netWorthCents

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(gradient)
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Text(
            text = "净资产 (CNY)",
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
                text = formatCentsGrouped(net),
                style = MaterialTheme.typography.displaySmall.tnum(),
                fontWeight = FontWeight.Bold,
                color = onCard,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (net < 0L) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "负债超过资产，注意还款节奏",
                style = MaterialTheme.typography.labelSmall,
                color = gold.copy(alpha = 0.85f)
            )
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HeroSubPanel(
                label = "总资产",
                value = "¥" + formatCentsGrouped(state.totalAssetsCents),
                modifier = Modifier.weight(1f)
            )
            HeroSubPanel(
                label = "总负债",
                value = "¥" + formatCentsGrouped(state.totalLiabilitiesCents),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HeroAction(
                icon = Icons.Rounded.Add,
                label = "新增账户",
                onClick = onAddAccount,
                modifier = Modifier.weight(1f)
            )
            HeroAction(
                icon = Icons.Rounded.SwapHoriz,
                label = "账户间转账",
                onClick = onTransfer,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Translucent sub-panel inside the hero for 总资产 / 总负债. */
@Composable
private fun HeroSubPanel(label: String, value: String, modifier: Modifier = Modifier) {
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

@Composable
private fun HeroAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.14f)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 11.dp, horizontal = 14.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .background(Color(0xFFF5C26B).copy(alpha = 0.22f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color(0xFFF5C26B),
                    modifier = Modifier.size(15.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 账户卡片
// ---------------------------------------------------------------------------

@Composable
private fun GroupHeader(title: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$count 个",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AccountCard(account: Account, onClick: () -> Unit) {
    val tint = colorFromHex(account.colorHex)
    val isLiability = account.type.isLiability
    val limit = account.creditLimitCents
    val usedRatio = if (isLiability && limit > 0L) {
        (account.balanceCents.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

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
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .background(tint.copy(alpha = 0.14f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = accountIcon(account.type),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(19.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = account.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 130.dp)
                        )
                        if (!account.cardLast4.isNullOrBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "尾号 ${account.cardLast4}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = account.type.displayName +
                            if (isLiability) " · 待还" else " · 可用余额",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "¥" + formatCentsGrouped(account.balanceCents),
                    style = MaterialTheme.typography.titleMedium.tnum(),
                    fontWeight = FontWeight.Bold,
                    color = if (isLiability) WarmAccent else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }

            if (isLiability && limit > 0L) {
                Spacer(Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(usedRatio)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (usedRatio >= 0.9f) MaterialTheme.colorScheme.error else WarmAccent
                            )
                    )
                }
                Spacer(Modifier.height(5.dp))
                val remaining = (limit - account.balanceCents).coerceAtLeast(0L)
                Text(
                    text = "已用 ¥${formatCentsGrouped(account.balanceCents)} / 额度 " +
                        "¥${formatCentsGrouped(limit)} · 剩余 ¥${formatCentsGrouped(remaining)}",
                    style = MaterialTheme.typography.labelSmall.tnum(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 待报销
// ---------------------------------------------------------------------------

@Composable
private fun ReimbursementCard(
    transactions: List<Transaction>,
    totalCents: Long,
    onMarkReimbursed: (Long) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, WarmAccent.copy(alpha = 0.28f))
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Text(
                text = "待报销",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${transactions.size} 笔 · 合计 ¥${formatCentsGrouped(totalCents)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            transactions.take(6).forEach { transaction ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = transaction.merchant.ifBlank { "未知商户" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatShortDate(transaction.timestamp) +
                                " · ${transaction.categoryName.ifBlank { "未分类" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "¥" + formatCents(transaction.amountCents),
                        style = MaterialTheme.typography.bodyMedium.tnum(),
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = IncomeGreen.copy(alpha = 0.12f),
                        modifier = Modifier.clickable { onMarkReimbursed(transaction.id) }
                    ) {
                        Text(
                            text = "核销已报销",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = IncomeGreen,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            if (transactions.size > 6) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "还有 ${transactions.size - 6} 笔待报销，去明细里逐笔处理",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 对话框
// ---------------------------------------------------------------------------

@Composable
private fun AddAccountDialog(
    onConfirm: (String, AccountType, Long, Long, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(AccountType.WECHAT) }
    var balanceText by remember { mutableStateOf("") }
    var limitText by remember { mutableStateOf("") }
    var last4 by remember { mutableStateOf("") }

    val balanceCents = remember(balanceText) { parseYuanToCents(balanceText) }
    val limitCents = remember(limitText) { parseYuanToCents(limitText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("新增账户", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(18) },
                    label = { Text("账户名称") },
                    placeholder = { Text("例如：招商储蓄卡") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(12.dp))
                Text(
                    text = "账户类型",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                AccountType.values().toList().chunked(3).forEach { rowTypes ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowTypes.forEach { option ->
                            TypeTile(
                                label = option.displayName,
                                selected = option == type,
                                onClick = { type = option },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(3 - rowTypes.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { input ->
                        balanceText = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text(if (type.isLiability) "当前欠款（元）" else "当前余额（元）") },
                    placeholder = { Text("0.00") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                if (type.isLiability) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = limitText,
                        onValueChange = { input ->
                            limitText = input.filter { it.isDigit() || it == '.' }.take(12)
                        },
                        label = { Text("信用额度（元，可选）") },
                        placeholder = { Text("0.00") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = last4,
                    onValueChange = { input ->
                        last4 = input.filter { it.isDigit() }.take(4)
                    },
                    label = { Text("卡号后四位（可选）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name,
                        type,
                        balanceCents,
                        if (type.isLiability) limitCents else 0L,
                        last4.ifBlank { null }
                    )
                },
                enabled = name.isNotBlank()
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
private fun BalanceDialog(
    account: Account,
    onSave: (Long) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(account.id) { mutableStateOf(formatCents(account.balanceCents)) }
    val cents = remember(text) { parseYuanToCents(text) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = account.name,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = account.type.displayName +
                        if (account.type.isLiability) " · 欠款金额" else " · 余额",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { input ->
                        text = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text("金额（元）") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.headlineSmall,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                if (account.type.isLiability && account.creditLimitCents > 0L) {
                    Spacer(Modifier.height(8.dp))
                    val remaining = (account.creditLimitCents - cents).coerceAtLeast(0L)
                    Text(
                        text = "额度 ¥${formatCentsGrouped(account.creditLimitCents)}，" +
                            "改完后剩余 ¥${formatCentsGrouped(remaining)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "手工改余额不会生成账单，只校正当前数字。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(cents) }) { Text("保存") }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "删除",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun TransferDialog(
    accounts: List<Account>,
    onConfirm: (Long, Long, Long, String) -> Unit,
    onDismiss: () -> Unit
) {
    var fromId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
    var toId by remember { mutableStateOf(accounts.firstOrNull { it.id != fromId }?.id) }
    var amountText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }

    val amountCents = remember(amountText) { parseYuanToCents(amountText) }
    val canSave = amountCents > 0L && fromId != null && toId != null && fromId != toId
    val sources = accounts.take(4)
    val destinations = accounts.filter { it.id != fromId }.take(4)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("账户转账", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "转出账户",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                sources.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pair.forEach { account ->
                            TypeTile(
                                label = account.name,
                                selected = account.id == fromId,
                                onClick = {
                                    fromId = account.id
                                    if (toId == account.id) {
                                        toId = accounts.firstOrNull { it.id != account.id }?.id
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(2 - pair.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = "转入账户",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                destinations.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pair.forEach { account ->
                            TypeTile(
                                label = account.name,
                                selected = account.id == toId,
                                onClick = { toId = account.id },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(2 - pair.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { input ->
                        amountText = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text("金额（元）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(40) },
                    label = { Text("备注（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val from = fromId
                    val to = toId
                    if (from != null && to != null) {
                        onConfirm(from, to, amountCents, note)
                    }
                },
                enabled = canSave
            ) {
                Text("转账")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun TypeTile(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 9.dp, horizontal = 2.dp)
        )
    }
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------

private fun parseYuanToCents(text: String): Long {
    val cleaned = text
        .replace(",", "")
        .replace("¥", "")
        .replace("￥", "")
        .trim()
    val parsed = cleaned.toDoubleOrNull() ?: 0.0
    return (parsed * 100.0).roundToLong().coerceAtLeast(0L)
}

private fun accountIcon(type: AccountType): ImageVector = when (type) {
    AccountType.WECHAT, AccountType.ALIPAY -> Icons.Rounded.Payments
    AccountType.DEBIT_CARD, AccountType.CREDIT_CARD -> Icons.Rounded.CreditCard
    AccountType.CASH -> Icons.Rounded.AccountBalanceWallet
    AccountType.HUABEI -> Icons.Rounded.CreditCard
    AccountType.INVESTMENT -> Icons.Rounded.Savings
    AccountType.OTHER -> Icons.Rounded.AccountBalanceWallet
}
