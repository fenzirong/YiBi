package com.autoledger.app.ui.components

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.app.model.ItemCategory
import com.autoledger.app.model.ItemCostMode
import com.autoledger.app.model.ItemStatus
import com.autoledger.app.model.OwnedItem
import com.autoledger.app.model.WishItem
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.WarmAccent
import java.time.LocalDate
import kotlin.math.roundToLong

// ---------------------------------------------------------------------------
// 归物本 · 编辑对话框（物品台账 / 心愿单 / 拔草转入）
// ---------------------------------------------------------------------------

/**
 * 「归物本」的三个对话框：物品台账、心愿单、拔草转入。
 *
 * 金额永远以 `Long` 分为单位进模型，输入框只吃元；日期以 `epochDay`
 *（`LocalDate.toEpochDay()`）存库，所以这里所有日期 chip 都按「天」偏移，不碰时区，
 * 跨时区旅行回来也不会把「购入日期」漂一天。
 */

private const val MILLIS_PER_DAY = 86_400_000L

/** `epochDay` -> UTC 零点毫秒，只给 Material3 `DatePicker` 用。 */
fun epochDayToUtcMillis(epochDay: Long): Long = epochDay * MILLIS_PER_DAY

/** Material3 `DatePicker` 给回的 UTC 毫秒 -> `epochDay`。 */
fun utcMillisToEpochDay(millis: Long): Long = Math.floorDiv(millis, MILLIS_PER_DAY)

/** `2025年8月12日`；`null` 显示「未设置」。 */
fun formatEpochDayText(epochDay: Long?): String {
    if (epochDay == null) return "未设置"
    val date = LocalDate.ofEpochDay(epochDay)
    return "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
}

/** `2025-08-12`，给紧凑的 chip 用。 */
fun formatEpochDayCompact(epochDay: Long?): String {
    if (epochDay == null) return "未设置"
    val date = LocalDate.ofEpochDay(epochDay)
    val month = if (date.monthValue < 10) "0${date.monthValue}" else "${date.monthValue}"
    val day = if (date.dayOfMonth < 10) "0${date.dayOfMonth}" else "${date.dayOfMonth}"
    return "${date.year}-$month-$day"
}

/**
 * Decodes an item photo as a small thumbnail.
 *
 * 相册原图动辄 4000px，直接 `decodeFile` 一张就能顶掉几十 MB；这里先读一遍尺寸算出
 * `inSampleSize`，永远解出 240px 上下的缩略图。文件被清理过就返回 `null`，
 * 调用方回落到分类图标。
 */
fun decodeItemPhotoThumb(path: String?): ImageBitmap? {
    val safePath = path?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(safePath, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 240 && sample < 16) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            safePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }.getOrNull()?.asImageBitmap()
}

/** 元 -> 分；非法输入一律 0。 */
private fun parseYuanToCentsSafe(text: String): Long {
    val cleaned = text
        .replace(",", "")
        .replace("¥", "")
        .replace("￥", "")
        .trim()
    val parsed = cleaned.toDoubleOrNull() ?: 0.0
    return (parsed * 100.0).roundToLong().coerceAtLeast(0L)
}

/** 分 -> 输入框文本（不带符号；0 显示空串，方便用户直接敲数字）。 */
private fun centsToInput(cents: Long): String = if (cents <= 0L) "" else formatCents(cents)

/** 标签输入：支持空格 / 逗号 / 顿号 / 分号 / # 分隔。 */
private fun parseTagInput(text: String): List<String> = text
    .split(" ", ",", "，", "、", "#", "；", ";")
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()

/** Tight capsule chip for dense dialog grids — the shared SelectableChip is too wide here. */
@Composable
private fun MiniChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(percent = 50),
        color = if (selected) {
            accent.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        border = BorderStroke(
            1.dp,
            if (selected) accent.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
        )
    }
}

/** 小节标题（对话框内部）。 */
@Composable
private fun FieldLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}

/** 单行开关行：左侧标题 + 副标题，右侧 Switch。 */
@Composable
private fun SwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 分类 chip 网格：8 个分类三列排，宽度刚好不折行。 */
@Composable
private fun CategoryChipGrid(
    selected: ItemCategory,
    onSelect: (ItemCategory) -> Unit
) {
    ItemCategory.values().toList().chunked(3).forEach { rowOptions ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            rowOptions.forEach { option ->
                MiniChip(
                    text = option.displayName,
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    modifier = Modifier.weight(1f),
                    accent = colorFromHex(option.colorHex)
                )
            }
            repeat(3 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

// ---------------------------------------------------------------------------
// 物品台账编辑器
// ---------------------------------------------------------------------------

/**
 * 新增 / 编辑一件「归物」。
 *
 * @param initial `null` 表示新增；非空表示编辑已有台账。
 * @param onCopyPhoto 把相册 `content://` 复制进应用私有目录并返回本地路径。走系统 Photo
 *   Picker，全程零存储权限，读到的 Uri 只在复制那一刻有效。
 * @param onSave 第二参数是「同步记一笔支出账单」，只有新增时才可能为 `true`。
 * @param onRetireOrSell 退役 / 二手回血：新状态、回血金额（分）、退役 epochDay、是否记收入。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemEditorDialog(
    initial: OwnedItem?,
    onCopyPhoto: (Uri) -> String?,
    onSave: (OwnedItem, Boolean) -> Unit,
    onRetireOrSell: (OwnedItem, ItemStatus, Long, Long, Boolean) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val today = remember { LocalDate.now().toEpochDay() }
    val key = initial?.id

    var name by remember(key) { mutableStateOf(initial?.name.orEmpty()) }
    var brand by remember(key) { mutableStateOf(initial?.brand.orEmpty()) }
    var category by remember(key) { mutableStateOf(initial?.category ?: ItemCategory.DIGITAL) }
    var status by remember(key) { mutableStateOf(initial?.status ?: ItemStatus.IN_USE) }
    var costMode by remember(key) { mutableStateOf(initial?.costMode ?: ItemCostMode.BY_DAY) }
    var priceText by remember(key) { mutableStateOf(centsToInput(initial?.purchasePriceCents ?: 0L)) }
    var extraText by remember(key) { mutableStateOf(centsToInput(initial?.extraCostCents ?: 0L)) }
    var purchaseEpochDay by remember(key) {
        mutableStateOf(initial?.purchaseEpochDay ?: today)
    }
    var storageLocation by remember(key) { mutableStateOf(initial?.storageLocation.orEmpty()) }
    var warrantyEpochDay by remember(key) { mutableStateOf(initial?.warrantyEndEpochDay) }
    var expiryEpochDay by remember(key) { mutableStateOf(initial?.expiryEpochDay) }
    var tagsText by remember(key) {
        mutableStateOf(initial?.tags?.joinToString(" ").orEmpty())
    }
    var note by remember(key) { mutableStateOf(initial?.note.orEmpty()) }
    var photoPath by remember(key) { mutableStateOf(initial?.photoPath) }
    var syncExpense by remember(key) { mutableStateOf(initial == null) }
    var retireVisible by remember(key) { mutableStateOf(false) }

    // 0 = 购入日期, 1 = 保修到期日, 2 = 有效期
    var pickerTarget by remember(key) { mutableStateOf<Int?>(null) }

    val priceCents = parseYuanToCentsSafe(priceText)
    val extraCents = parseYuanToCentsSafe(extraText)
    val isNew = initial == null
    val isActive = initial != null &&
        initial.status != ItemStatus.RETIRED &&
        initial.status != ItemStatus.SOLD

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            val copied = onCopyPhoto(uri)
            if (!copied.isNullOrBlank()) {
                photoPath = copied
            }
        }
    }
    val launchPhotoPicker: () -> Unit = {
        photoPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = if (isNew) "新增归物" else "编辑归物",
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // ---- 照片 ----------------------------------------------------
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val thumb = remember(photoPath) { decodeItemPhotoThumb(photoPath) }
                    Box(
                        modifier = Modifier
                            .size(66.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .clickable { launchPhotoPicker() },
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = "物品照片",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(66.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                contentDescription = "选择照片",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (thumb != null) "已存一张物品照" else "给物品留张证件照",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "相册直选 · 不申请存储权限",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MiniChip(
                                text = if (thumb != null) "换一张" else "选照片",
                                selected = false,
                                onClick = launchPhotoPicker
                            )
                            if (thumb != null) {
                                MiniChip(
                                    text = "移除",
                                    selected = false,
                                    onClick = { photoPath = null },
                                    accent = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    label = { Text("物品名称") },
                    placeholder = { Text("例如：索尼 WH-1000XM5") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = brand,
                        onValueChange = { brand = it.take(18) },
                        label = { Text("品牌") },
                        placeholder = { Text("索尼") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = storageLocation,
                        onValueChange = { storageLocation = it.take(24) },
                        label = { Text("收纳位置") },
                        placeholder = { Text("书房桌面 / 主卧衣柜") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "位置写清「房间 / 抽屉」，按位置找物时一眼就翻出来。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )

                // ---- 分类 ----------------------------------------------------
                Spacer(Modifier.height(14.dp))
                FieldLabel("物品分类")
                Spacer(Modifier.height(6.dp))
                CategoryChipGrid(selected = category, onSelect = { category = it })

                // ---- 状态 ----------------------------------------------------
                Spacer(Modifier.height(12.dp))
                FieldLabel("状态")
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ItemStatus.values().forEach { option ->
                        MiniChip(
                            text = option.displayName,
                            selected = option == status,
                            onClick = { status = option },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // ---- 核算方式 ------------------------------------------------
                Spacer(Modifier.height(12.dp))
                FieldLabel("核算方式")
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ItemCostMode.values().forEach { option ->
                        MiniChip(
                            text = option.displayName,
                            selected = option == costMode,
                            onClick = { costMode = option },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // ---- 金额 ----------------------------------------------------
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = priceText,
                        onValueChange = { input ->
                            priceText = input.filter { it.isDigit() || it == '.' }.take(12)
                        },
                        label = { Text("购入价格（元）") },
                        placeholder = { Text("0.00") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = extraText,
                        onValueChange = { input ->
                            extraText = input.filter { it.isDigit() || it == '.' }.take(12)
                        },
                        label = { Text("配件费用（元）") },
                        placeholder = { Text("0.00") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }

                // ---- 购入日期 ------------------------------------------------
                Spacer(Modifier.height(12.dp))
                FieldLabel("购入日期 · ${formatEpochDayCompact(purchaseEpochDay)}")
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniChip(
                        text = "今天",
                        selected = purchaseEpochDay == today,
                        onClick = { purchaseEpochDay = today },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "昨天",
                        selected = purchaseEpochDay == today - 1L,
                        onClick = { purchaseEpochDay = today - 1L },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "上月今日",
                        selected = false,
                        onClick = {
                            purchaseEpochDay = LocalDate.now().minusMonths(1).toEpochDay()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "选日期",
                        selected = false,
                        onClick = { pickerTarget = 0 },
                        modifier = Modifier.weight(1f)
                    )
                }

                // ---- 保修 / 有效期 -------------------------------------------
                Spacer(Modifier.height(12.dp))
                FieldLabel("保修到期日 · ${formatEpochDayCompact(warrantyEpochDay)}")
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniChip(
                        text = "1年保修",
                        selected = warrantyEpochDay == purchaseEpochDay + 365L,
                        onClick = { warrantyEpochDay = purchaseEpochDay + 365L },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "2年保修",
                        selected = warrantyEpochDay == purchaseEpochDay + 730L,
                        onClick = { warrantyEpochDay = purchaseEpochDay + 730L },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "选日期",
                        selected = false,
                        onClick = { pickerTarget = 1 },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "清除",
                        selected = warrantyEpochDay == null,
                        onClick = { warrantyEpochDay = null },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(12.dp))
                FieldLabel("有效期 / 保质期 · ${formatEpochDayCompact(expiryEpochDay)}")
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniChip(
                        text = "6个月",
                        selected = expiryEpochDay == purchaseEpochDay + 182L,
                        onClick = { expiryEpochDay = purchaseEpochDay + 182L },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "1年",
                        selected = expiryEpochDay == purchaseEpochDay + 365L,
                        onClick = { expiryEpochDay = purchaseEpochDay + 365L },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "选日期",
                        selected = false,
                        onClick = { pickerTarget = 2 },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = "清除",
                        selected = expiryEpochDay == null,
                        onClick = { expiryEpochDay = null },
                        modifier = Modifier.weight(1f)
                    )
                }

                // ---- 标签 / 备注 ---------------------------------------------
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it.take(60) },
                    label = { Text("标签（空格分隔）") },
                    placeholder = { Text("耳机 通勤 降噪") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(120) },
                    label = { Text("备注（可选）") },
                    placeholder = { Text("双十一买的，配了收纳盒") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                // ---- 新物品：同步支出 -----------------------------------------
                if (isNew) {
                    Spacer(Modifier.height(8.dp))
                    SwitchRow(
                        title = "同步记一笔支出账单",
                        checked = syncExpense,
                        onCheckedChange = { syncExpense = it },
                        subtitle = "按购入日期记入「${category.displayName}」"
                    )
                }

                // ---- 已有且在场：退役 / 回血 ---------------------------------
                if (isActive) {
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { retireVisible = true },
                        shape = RoundedCornerShape(14.dp),
                        color = WarmAccent.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, WarmAccent.copy(alpha = 0.34f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "退役 / 记二手回血",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = WarmAccent,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "不卖了也留个句号",
                                style = MaterialTheme.typography.labelSmall,
                                color = WarmAccent.copy(alpha = 0.8f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val base = initial ?: OwnedItem(
                        name = "",
                        purchasePriceCents = 0L,
                        purchaseEpochDay = today
                    )
                    val edited = base.copy(
                        name = name.trim(),
                        brand = brand.trim(),
                        category = category,
                        status = status,
                        costMode = costMode,
                        purchasePriceCents = priceCents,
                        extraCostCents = extraCents,
                        purchaseEpochDay = purchaseEpochDay,
                        warrantyEndEpochDay = warrantyEpochDay,
                        expiryEpochDay = expiryEpochDay,
                        storageLocation = storageLocation.trim(),
                        tags = parseTagInput(tagsText),
                        photoPath = photoPath?.takeIf { it.isNotBlank() },
                        note = note.trim()
                    )
                    onSave(edited, isNew && syncExpense)
                },
                enabled = name.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val existingId = initial?.id
                if (existingId != null) {
                    TextButton(onClick = { if (existingId > 0L) onDelete(existingId) }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = ExpenseRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "删除",
                            color = ExpenseRed,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )

    val target = pickerTarget
    if (target != null) {
        val initialMillis = when (target) {
            0 -> epochDayToUtcMillis(purchaseEpochDay)
            1 -> epochDayToUtcMillis(warrantyEpochDay ?: today)
            else -> epochDayToUtcMillis(expiryEpochDay ?: today)
        }
        val pickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { pickerTarget = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        val millis = pickerState.selectedDateMillis
                        if (millis != null) {
                            val day = utcMillisToEpochDay(millis)
                            when (target) {
                                0 -> purchaseEpochDay = day
                                1 -> warrantyEpochDay = day
                                else -> expiryEpochDay = day
                            }
                        }
                        pickerTarget = null
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { pickerTarget = null }) { Text("取消") }
            }
        ) {
            DatePicker(state = pickerState, showModeToggle = false)
        }
    }

    val retireTarget = initial
    if (retireVisible && retireTarget != null) {
        RetireOrSellDialog(
            item = retireTarget,
            onConfirm = { newStatus, resaleCents, retireEpochDay, recordIncome ->
                retireVisible = false
                onRetireOrSell(retireTarget, newStatus, resaleCents, retireEpochDay, recordIncome)
            },
            onDismiss = { retireVisible = false }
        )
    }
}

/**
 * 退役 / 二手回血：给一件还在场的物品写结局。
 *
 * 回血金额只影响「净成本」和「二手回血总额」，不改购入价 —— 原价是历史事实，
 * 用户需要随时能看见「当年花了多少、最后捞回多少」。
 */
@Composable
private fun RetireOrSellDialog(
    item: OwnedItem,
    onConfirm: (ItemStatus, Long, Long, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val today = remember { LocalDate.now().toEpochDay() }
    var targetStatus by remember(item.id) { mutableStateOf(ItemStatus.SOLD) }
    var resaleText by remember(item.id) { mutableStateOf("") }
    var recordIncome by remember(item.id) { mutableStateOf(true) }

    val resaleCents = parseYuanToCentsSafe(resaleText)
    val inputCents = item.purchasePriceCents + item.extraCostCents

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("退役 / 记二手回血", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "购入投入 ¥${formatCents(inputCents)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MiniChip(
                        text = ItemStatus.RETIRED.displayName,
                        selected = targetStatus == ItemStatus.RETIRED,
                        onClick = { targetStatus = ItemStatus.RETIRED },
                        modifier = Modifier.weight(1f)
                    )
                    MiniChip(
                        text = ItemStatus.SOLD.displayName,
                        selected = targetStatus == ItemStatus.SOLD,
                        onClick = { targetStatus = ItemStatus.SOLD },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = resaleText,
                    onValueChange = { input ->
                        resaleText = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text("回血金额（元）") },
                    placeholder = { Text("0.00") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(8.dp))
                val sold = targetStatus == ItemStatus.SOLD
                SwitchRow(
                    title = "同步记一笔二手回血收入",
                    checked = recordIncome && sold,
                    onCheckedChange = { recordIncome = it },
                    subtitle = if (sold) {
                        "按今天记入收入，账户余额同步增加"
                    } else {
                        "整件退役不产生收入，开关自动关闭"
                    }
                )

                Spacer(Modifier.height(10.dp))
                val netCost = (inputCents - if (sold) resaleCents else 0L).coerceAtLeast(0L)
                Text(
                    text = "退役后净成本 ¥${formatCents(netCost)}，日均按今天封顶。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val sold = targetStatus == ItemStatus.SOLD
                    onConfirm(
                        targetStatus,
                        if (sold) resaleCents else 0L,
                        today,
                        recordIncome && sold
                    )
                }
            ) {
                val sold = targetStatus == ItemStatus.SOLD
                Text(
                    text = if (sold) "确认出手" else "确认退役",
                    color = if (sold) IncomeGreen else WarmAccent
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

// ---------------------------------------------------------------------------
// 心愿单编辑器
// ---------------------------------------------------------------------------

/**
 * 心愿单编辑：名称、分类、预估价格、心动指数（1~5 星）、冷静期天数、备注。
 *
 * 冷静期是这套「拔草」机制的核心 —— 看中一样东西先写进来，等冷静期过去再决定，
 * 卡片上的倒计时就是「冲动」和「理性」之间那道闸门。
 */
@Composable
fun WishEditorDialog(
    initial: WishItem?,
    onSave: (WishItem) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val today = remember { LocalDate.now().toEpochDay() }
    val key = initial?.id

    var name by remember(key) { mutableStateOf(initial?.name.orEmpty()) }
    var category by remember(key) { mutableStateOf(initial?.category ?: ItemCategory.DIGITAL) }
    var priceText by remember(key) {
        mutableStateOf(centsToInput(initial?.estimatedPriceCents ?: 0L))
    }
    var desireLevel by remember(key) { mutableStateOf(initial?.desireLevel ?: 3) }
    var coolingDays by remember(key) { mutableStateOf(initial?.coolingDays ?: 7) }
    var note by remember(key) { mutableStateOf(initial?.note.orEmpty()) }

    val priceCents = parseYuanToCentsSafe(priceText)
    val isNew = initial == null

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = if (isNew) "添个心愿" else "编辑心愿",
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(24) },
                    label = { Text("心愿物品名") },
                    placeholder = { Text("例如：富士 X100VI") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(12.dp))
                FieldLabel("分类")
                Spacer(Modifier.height(6.dp))
                CategoryChipGrid(selected = category, onSelect = { category = it })

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { input ->
                        priceText = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text("预估价格（元）") },
                    placeholder = { Text("0.00") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(12.dp))
                FieldLabel("心动指数 · $desireLevel 星")
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    (1..5).forEach { level ->
                        Icon(
                            imageVector = if (level <= desireLevel) {
                                Icons.Rounded.Star
                            } else {
                                Icons.Rounded.StarBorder
                            },
                            contentDescription = "$level 星",
                            tint = if (level <= desireLevel) {
                                WarmAccent
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            },
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable { desireLevel = level }
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                }

                Spacer(Modifier.height(8.dp))
                FieldLabel("冷静期")
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(3, 7, 14, 30).forEach { days ->
                        MiniChip(
                            text = "${days}天",
                            selected = coolingDays == days,
                            onClick = { coolingDays = days },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                Text(
                    text = "到期日 ${formatEpochDayCompact(today + coolingDays)}，在那之前它只是心愿。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(120) },
                    label = { Text("备注（可选）") },
                    placeholder = { Text("为什么想要它？") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val base = initial ?: WishItem(
                        name = "",
                        estimatedPriceCents = 0L,
                        createdEpochDay = today
                    )
                    onSave(
                        base.copy(
                            name = name.trim(),
                            category = category,
                            estimatedPriceCents = priceCents,
                            desireLevel = desireLevel.coerceIn(1, 5),
                            coolingDays = coolingDays,
                            note = note.trim()
                        )
                    )
                },
                enabled = name.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val existingId = initial?.id
                if (existingId != null) {
                    TextButton(onClick = { if (existingId > 0L) onDelete(existingId) }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = ExpenseRed,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "删除",
                            color = ExpenseRed,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

// ---------------------------------------------------------------------------
// 拔草转入
// ---------------------------------------------------------------------------

/**
 * 一键「拔草转入归物本」：把心愿变成一件真实物品。
 *
 * 价格默认带出心愿里的预估价，但允许改成实际成交价 —— 打折拔草和加价拔草都得记真账。
 */
@Composable
fun ConvertWishDialog(
    wish: WishItem,
    onConfirm: (actualPriceCents: Long, storageLocation: String, syncExpense: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var priceText by remember(wish.id) {
        mutableStateOf(centsToInput(wish.estimatedPriceCents))
    }
    var storageLocation by remember(wish.id) { mutableStateOf("") }
    var syncExpense by remember(wish.id) { mutableStateOf(true) }

    val priceCents = parseYuanToCentsSafe(priceText)

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        title = { Text("拔草转入归物本", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = wish.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "预估 ¥${formatCents(wish.estimatedPriceCents)} · " +
                        "心动 ${wish.desireLevel} 星 · 冷静期 ${wish.coolingDays} 天",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = priceText,
                    onValueChange = { input ->
                        priceText = input.filter { it.isDigit() || it == '.' }.take(12)
                    },
                    label = { Text("实际成交价（元）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = storageLocation,
                    onValueChange = { storageLocation = it.take(24) },
                    label = { Text("收纳位置") },
                    placeholder = { Text("书房桌面 / 主卧衣柜") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(6.dp))
                SwitchRow(
                    title = "同步记一笔支出账单",
                    checked = syncExpense,
                    onCheckedChange = { syncExpense = it },
                    subtitle = "拔草当天入账，归物本和账本同时更新"
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(priceCents, storageLocation.trim(), syncExpense) }) {
                Text("拔草入库", color = IncomeGreen)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("再等等") }
        }
    )
}
