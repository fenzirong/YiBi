package com.autoledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType
import com.autoledger.app.ui.QuickRecordPreview
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.WarmAccent
import com.autoledger.app.ui.theme.typeColor

/** 三条示例：覆盖「支出 + 标签」「支出 + 待报销」「收入 + 银行卡」三种最常用说法。 */
private val QUICK_EXAMPLES: List<String> = listOf(
    "瑞幸咖啡 19.9 微信",
    "打车 32.5 支付宝 #出差 待报销",
    "收到工资 15000 银行卡"
)

/** 「待报销」类关键词：命中就在预览卡片上亮出一个暖色徽标。 */
private val REIMBURSEMENT_KEYWORDS: List<String> = listOf("待报销", "报销")

/** `#工作餐 #出差` → 抓出 `工作餐` / `出差`；允许中英文与连字符。 */
private val TAG_REGEX = Regex("#([^\\s#]+)")

/**
 * 一句话速记面板。
 *
 * 设计前提：这是零权限入口。用户不需要给通知使用权、无障碍、短信中的任何一个，只要会打字
 * 就能记一笔；面板里的一切（解析、分类、预览）都在本机完成，没有任何网络请求。
 *
 * 输入框的文本由面板自己持有（[text]），解析结果由外部 [preview] 回灌 —— 两者用
 * `preview.input == text` 判断预览是否已经跟上最新输入，过期时只显示一行温和的提示，而不是
 * 把上一次的金额当成这一句的结果。
 *
 * @param preview ViewModel 解析出的实时预览；`null` 表示还没解析过任何内容
 * @param isOcrProcessing 截图 OCR 是否正在跑（面板内给出细线进度，避免用户以为没反应）
 * @param onInputChanged 每次输入变化回调，用于触发实时解析
 * @param onCommit 点「立即记一笔」时交出最终文本
 * @param onPickReceiptImage 点「识图记账」时请求外部唤起系统图片选择器（零权限）
 * @param onDismiss 关闭面板
 */
@Composable
fun QuickRecordDialog(
    preview: QuickRecordPreview?,
    isOcrProcessing: Boolean,
    onInputChanged: (String) -> Unit,
    onCommit: (String) -> Unit,
    onPickReceiptImage: () -> Unit,
    onDismiss: () -> Unit
) {
    // 面板只在打开期间存在于组合树，preview 的输入作为一次性草稿种子；
    // rememberSaveable 让旋转屏幕不丢掉已经打好的字。
    var text by rememberSaveable { mutableStateOf(preview?.input.orEmpty()) }

    val draft = preview?.draft
    val parsedText = preview?.input?.trim().orEmpty()
    val currentText = text.trim()
    // 预览是否已经追上当前输入：没追上就不展示旧结果，避免误导。
    val previewFresh = currentText.isNotEmpty() && parsedText == currentText

    // 标签与报销状态直接从用户原文推导，不依赖解析器是否理解这两个概念。
    val tags = remember(currentText) { extractTags(currentText) }
    val pendingReimbursement = remember(currentText) {
        prefersReimbursement(currentText) ||
            REIMBURSEMENT_KEYWORDS.any { keyword -> draft?.note.orEmpty().contains(keyword) }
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
                    .heightIn(max = 620.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 20.dp)
            ) {
                // ---- 标题 --------------------------------------------------
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "一句话速记",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    // 玉青徽标 —— 强调零权限
                    Surface(
                        shape = RoundedCornerShape(percent = 50),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
                    ) {
                        Text(
                            text = "免敏感权限",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                        )
                    }
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "输入一句话自动识别金额、商户、渠道与分类",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(16.dp))

                // ---- 输入框 ------------------------------------------------
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        text = value
                        onInputChanged(value)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("例如：瑞幸咖啡 19.9 微信 #工作餐") },
                    singleLine = false,
                    maxLines = 3,
                    shape = RoundedCornerShape(16.dp)
                )

                Spacer(Modifier.height(10.dp))

                // ---- 示例 chips --------------------------------------------
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    QUICK_EXAMPLES.forEach { example ->
                        SelectableChip(
                            text = example,
                            selected = example == currentText,
                            onClick = {
                                text = example
                                onInputChanged(example)
                            }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                // ---- 实时预览卡片 ------------------------------------------
                QuickPreviewCard(
                    preview = preview,
                    previewFresh = previewFresh,
                    tags = tags,
                    pendingReimbursement = pendingReimbursement
                )

                if (isOcrProcessing) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .weight(1f)
                                .height(3.dp),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "正在离线识别…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )

                Spacer(Modifier.height(12.dp))

                // ---- 底部操作 ----------------------------------------------
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onPickReceiptImage,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DocumentScanner,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "识图记账",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Spacer(Modifier.weight(1f))

                    TextButton(onClick = onDismiss) {
                        Text("取消")
                    }

                    Spacer(Modifier.width(4.dp))

                    Button(
                        onClick = { onCommit(currentText) },
                        enabled = currentText.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("立即记一笔")
                    }
                }
            }
        }
    }
}

/**
 * 预览卡片：金额 / 方向 / 商户 / 渠道 / 分类 / 标签 / 报销徽标。
 *
 * 三种状态分开渲染，绝不用「上一次的解析结果」冒充本次输入：
 *  - 解析成功 → 明细；
 *  - 解析失败（[QuickRecordPreview.errorMessage] 非空）→ 失败原因 + 一句写法提示；
 *  - 还没解析 → 友好提示。
 */
@Composable
private fun QuickPreviewCard(
    preview: QuickRecordPreview?,
    previewFresh: Boolean,
    tags: List<String>,
    pendingReimbursement: Boolean
) {
    val draft = preview?.draft
    val amountCents = draft?.amountCents
    val recognised = previewFresh && amountCents != null && amountCents > 0L
    val failed = previewFresh && amountCents == null && !preview?.errorMessage.isNullOrBlank()

    val containerColor: Color = when {
        recognised -> IncomeGreen.copy(alpha = 0.08f)
        failed -> WarmAccent.copy(alpha = 0.10f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            when {
                recognised && amountCents != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "¥" + formatCents(amountCents),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFeatureSettings = "tnum"
                            ),
                            fontWeight = FontWeight.Bold,
                            color = typeColor(draft?.type ?: TransactionType.EXPENSE)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = typeLabel(draft?.type),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.weight(1f))
                        if (pendingReimbursement) {
                            Surface(
                                shape = RoundedCornerShape(7.dp),
                                color = WarmAccent.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "待报销",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = WarmAccent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    Spacer(Modifier.height(4.dp))

                    DetailRow(
                        label = "商户",
                        value = draft?.merchant.orEmpty().ifBlank { "未识别（按「支出」记）" }
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "渠道",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        val channel: PaymentChannel? = draft?.channel
                        if (channel == null) {
                            Text(
                                text = "未识别",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            ChannelPill(channel = channel)
                        }
                    }

                    DetailRow(
                        label = "分类",
                        value = preview.matchedCategoryName?.takeIf { it.isNotBlank() }
                            ?: "未匹配（用默认分类）"
                    )

                    if (tags.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "标签",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            tags.forEach { tag ->
                                Surface(
                                    shape = RoundedCornerShape(7.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.09f)
                                ) {
                                    Text(
                                        text = "#$tag",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        modifier = Modifier.padding(
                                            horizontal = 6.dp,
                                            vertical = 1.dp
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                failed -> {
                    Text(
                        text = preview?.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "试试「商户 + 金额 + 渠道」：瑞幸咖啡 19.9 微信",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                else -> {
                    Text(
                        text = if (preview != null) "输入已变更，正在重新识别…" else "写完一句话，这里会实时显示识别结果",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "金额、支出/收入、商户、渠道与分类都会自动填好，你只需要确认。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun typeLabel(type: TransactionType?): String = when (type) {
    TransactionType.EXPENSE -> "支出"
    TransactionType.INCOME -> "收入"
    TransactionType.TRANSFER -> "转账"
    null -> "支出"
}

/** 从原文里抓 `#标签`，去重且保持出现顺序。 */
private fun extractTags(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val result = LinkedHashSet<String>()
    TAG_REGEX.findAll(text).forEach { match ->
        val tag = match.groupValues.getOrNull(1).orEmpty().trim()
        if (tag.isNotEmpty()) result.add(tag)
    }
    return result.toList()
}

/** 「待报销 / 报销」关键词命中即视为需要报销标记。 */
private fun prefersReimbursement(text: String): Boolean =
    text.isNotBlank() && REIMBURSEMENT_KEYWORDS.any { text.contains(it) }
