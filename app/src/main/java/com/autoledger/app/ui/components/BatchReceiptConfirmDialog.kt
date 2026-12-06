package com.autoledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.typeColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 长截图批量入账确认弹窗。
 *
 * 一张微信 / 支付宝长截图会被离线 OCR 拆成多笔账单草稿，这里把它们一次性摊开：
 * 每笔都带着识别出的订单日期与时间、分类、渠道与金额，用户勾选后一次入库，
 * 而不是逐条点开编辑器。默认全选，因为「一张截图 = 一次消费流水」通常全都要。
 *
 * @param drafts OCR 拆出来的草稿行（`id = 0L`，尚未入库）
 * @param onConfirm 回调：用户点「批量入账」，参数是当前勾选的那些草稿
 * @param onDismiss 用户点「取消」或点遮罩关闭
 */
@Composable
fun BatchReceiptConfirmDialog(
    drafts: List<Transaction>,
    onConfirm: (List<Transaction>) -> Unit,
    onDismiss: () -> Unit
) {
    if (drafts.isEmpty()) return

    // 草稿全部是 id = 0L，只能用列表下标区分「第几笔」。
    var selectedIndices by remember(drafts) { mutableStateOf(drafts.indices.toSet()) }
    val allSelected = selectedIndices.size == drafts.size
    val selectedDrafts = drafts.filterIndexed { index, _ -> index in selectedIndices }
    val expenseCents = selectedDrafts
        .filter { it.type == TransactionType.EXPENSE }
        .sumOf { it.amountCents }
    val incomeCents = selectedDrafts
        .filter { it.type == TransactionType.INCOME }
        .sumOf { it.amountCents }

    fun toggle(index: Int) {
        selectedIndices = if (index in selectedIndices) {
            selectedIndices - index
        } else {
            selectedIndices + index
        }
    }

    fun toggleAll() {
        selectedIndices = if (allSelected) emptySet() else drafts.indices.toSet()
    }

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
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                // ---- 标题 ----------------------------------------------------
                Text(
                    text = "长截图识别结果",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "共识别到 ${drafts.size} 笔账单，已自动提取订单日期与分类",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(12.dp))

                // ---- 全选 + 汇总 ---------------------------------------------
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = allSelected,
                        onCheckedChange = { toggleAll() }
                    )
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable { toggleAll() }
                    )
                    Spacer(Modifier.weight(1f))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "已选 ${selectedDrafts.size} / ${drafts.size} 笔",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "支 ¥" + formatCents(expenseCents),
                                style = MaterialTheme.typography.labelMedium
                                    .copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = ExpenseRed
                            )
                            Text(
                                text = "收 ¥" + formatCents(incomeCents),
                                style = MaterialTheme.typography.labelMedium
                                    .copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold,
                                color = IncomeGreen
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                Spacer(Modifier.height(4.dp))

                // ---- 草稿列表 -------------------------------------------------
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    itemsIndexed(drafts) { index, draft ->
                        BatchDraftRow(
                            draft = draft,
                            selected = index in selectedIndices,
                            onToggle = { toggle(index) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                Spacer(Modifier.height(10.dp))

                // ---- 底部操作 -------------------------------------------------
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { onConfirm(selectedDrafts) },
                        enabled = selectedDrafts.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("批量入账 (${selectedDrafts.size} 笔)")
                    }
                }
            }
        }
    }
}

/** 一行草稿：勾选框 + 分类印章 + 商户 + 订单时间 + 渠道胶囊 + 金额。 */
@Composable
private fun BatchDraftRow(
    draft: Transaction,
    selected: Boolean,
    onToggle: () -> Unit
) {
    val prefix = when (draft.type) {
        TransactionType.EXPENSE -> "-"
        TransactionType.INCOME -> "+"
        TransactionType.TRANSFER -> ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = selected, onCheckedChange = { onToggle() })
        CategoryAvatar(
            iconName = draft.categoryIcon.ifBlank { "category" },
            colorHex = draft.categoryColorHex,
            size = 38.dp
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = draft.merchant.ifBlank { "未命名商户" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChannelPill(channel = draft.channel)
                Text(
                    text = formatBatchStamp(draft.timestamp),
                    style = MaterialTheme.typography.labelSmall
                        .copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = "$prefix¥" + formatCents(draft.amountCents),
            style = MaterialTheme.typography.titleSmall
                .copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = typeColor(draft.type),
            maxLines = 1
        )
    }
}

/** 订单日期与时间：`12-05 14:23`。 */
private fun formatBatchStamp(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(timestamp))
