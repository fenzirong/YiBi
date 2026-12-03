package com.autoledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AttachMoney
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.ShoppingCart
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.CategoryStat
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TrendPoint
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.channelColor
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------
// Formatting helpers
// ---------------------------------------------------------------------------

/**
 * Money is always stored as `Long` cents. [formatCents] renders it the way a Chinese wallet app
 * does: `3580L -> "35.80"`, `123456L -> "1234.56"`, `-450L -> "-4.50"`.
 */
fun formatCents(cents: Long): String {
    val negative = cents < 0
    val absolute = abs(cents)
    val yuan = absolute / 100
    val fen = absolute % 100
    val body = "$yuan." + (if (fen < 10) "0$fen" else "$fen")
    return if (negative) "-$body" else body
}

/** `3580L` -> `"¥35.80"`. */
fun formatCentsWithSymbol(cents: Long): String = "¥" + formatCents(cents)

/** Thousands-grouped rendering for big headline numbers, e.g. `123456L -> "1,234.56"`. */
fun formatCentsGrouped(cents: Long): String {
    val negative = cents < 0
    val absolute = abs(cents)
    val yuan = absolute / 100
    val fen = absolute % 100
    val grouped = StringBuilder()
    val digits = yuan.toString()
    digits.forEachIndexed { index, char ->
        if (index > 0 && (digits.length - index) % 3 == 0) grouped.append(',')
        grouped.append(char)
    }
    val body = "$grouped." + (if (fen < 10) "0$fen" else "$fen")
    return if (negative) "-$body" else body
}

/** Signed amount for a ledger row: expenses get a leading `-`, income a leading `+`. */
fun formatSignedCents(cents: Long, isIncome: Boolean): String =
    (if (isIncome) "+" else "-") + formatCents(abs(cents))

private val WEEKDAY_LABELS = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")

/** Midnight of the day containing [timestamp]. */
fun startOfDay(timestamp: Long): Long {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timestamp
    calendar.set(Calendar.HOUR_OF_DAY, 0)
    calendar.set(Calendar.MINUTE, 0)
    calendar.set(Calendar.SECOND, 0)
    calendar.set(Calendar.MILLISECOND, 0)
    return calendar.timeInMillis
}

/**
 * Group header for the ledger list: `今天 · 12月2日 周二`, `昨天 · 12月1日 周一`,
 * `12月28日 周日`, `2024年12月28日 周六`.
 */
fun formatDateHeader(timestamp: Long): String {
    val target = Calendar.getInstance().apply { timeInMillis = timestamp }
    val today = Calendar.getInstance()
    val dayDelta = ((startOfDay(today.timeInMillis) - startOfDay(timestamp)) / 86_400_000L).toInt()
    val prefix = when (dayDelta) {
        0 -> "今天"
        1 -> "昨天"
        2 -> "前天"
        else -> ""
    }
    val sameYear = target.get(Calendar.YEAR) == today.get(Calendar.YEAR)
    val month = target.get(Calendar.MONTH) + 1
    val day = target.get(Calendar.DAY_OF_MONTH)
    val dateText = if (sameYear) {
        "${month}月${day}日"
    } else {
        "${target.get(Calendar.YEAR)}年${month}月${day}日"
    }
    val weekday = WEEKDAY_LABELS[target.get(Calendar.DAY_OF_WEEK) - 1]
    return if (prefix.isEmpty()) "$dateText · $weekday" else "$prefix · $dateText $weekday"
}

/** `HH:mm` of the given instant. */
fun formatTime(timestamp: Long): String =
    SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(timestamp))

/** Compact `M/d` label. */
fun formatShortDate(timestamp: Long): String {
    val calendar = Calendar.getInstance().apply { timeInMillis = timestamp }
    return "${calendar.get(Calendar.MONTH) + 1}/${calendar.get(Calendar.DAY_OF_MONTH)}"
}

// ---------------------------------------------------------------------------
// Icons / colours
// ---------------------------------------------------------------------------

/**
 * Maps a persisted category `iconName` (material symbol name, e.g. `restaurant`) to a rounded
 * Material icon. Unknown names fall back to a neutral category glyph.
 */
fun categoryIconFor(iconName: String): ImageVector = when (iconName.lowercase(Locale.ROOT)) {
    "restaurant", "restaurant_menu", "fastfood", "lunch_dining", "coffee", "local_cafe" ->
        Icons.Rounded.Restaurant

    "directions_car", "local_taxi", "commute", "directions_bus", "train" ->
        Icons.Rounded.DirectionsCar

    "flight", "airplanemode_active" -> Icons.Rounded.Flight
    "shopping_bag", "shopping_basket" -> Icons.Rounded.ShoppingBag
    "shopping_cart", "local_grocery_store" -> Icons.Rounded.ShoppingCart
    "sports_esports", "gamepad", "videogame_asset" -> Icons.Rounded.SportsEsports
    "home", "house", "weekend" -> Icons.Rounded.Home
    "local_hospital", "medical_services", "healing", "medication" -> Icons.Rounded.LocalHospital
    "wifi", "cell_tower", "network_check" -> Icons.Rounded.Wifi
    "school", "menu_book", "book" -> Icons.Rounded.School
    "account_balance", "account_balance_wallet", "savings" -> Icons.Rounded.AccountBalance
    "card_giftcard", "redeem", "celebration" -> Icons.Rounded.CardGiftcard
    "payments", "paid", "wallet" -> Icons.Rounded.Payments
    "trending_up", "show_chart" -> Icons.Rounded.TrendingUp
    "replay", "refresh", "autorenew" -> Icons.Rounded.Replay
    "attach_money", "currency_yuan", "currency_exchange" -> Icons.Rounded.AttachMoney
    "swap_horiz", "compare_arrows", "transfer" -> Icons.Rounded.SwapHoriz
    "more_horiz", "more" -> Icons.Rounded.MoreHoriz
    "pets", "cruelty_free" -> Icons.Rounded.Pets
    "work", "business_center" -> Icons.Rounded.Work
    else -> Icons.Rounded.Category
}

/** Brand colour for the channel pill / indicator. */
fun channelBadgeColor(channel: PaymentChannel): Color = channelColor(channel)

/** Never trust stored floats: accept both `0.42` and `42.0` and normalise to `0f..1f`. */
fun normalizeFraction(value: Float): Float {
    if (value.isNaN() || value <= 0f) return 0f
    val fraction = if (value > 1.5f) value / 100f else value
    return fraction.coerceIn(0f, 1f)
}

/** `0.42f` / `42f` -> `"42%"`. */
fun formatPercent(value: Float): String =
    "${(normalizeFraction(value) * 100f).roundToInt()}%"

/** ARGB long from the model layer -> Compose [Color]. */
fun colorFromHex(colorHex: Long): Color = Color(colorHex)

// ---------------------------------------------------------------------------
// Small building blocks
// ---------------------------------------------------------------------------

/** Rounded surface card used by every section on every screen. */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 0.dp,
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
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

/** Label + big number, used in the KPI rows. */
@Composable
fun StatTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    caption: String? = null
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (caption != null) {
            Text(
                text = caption,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Tiny brand-tinted pill: `微信` with the green badge. */
@Composable
fun ChannelPill(channel: PaymentChannel, modifier: Modifier = Modifier) {
    val tint = channelBadgeColor(channel)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = 0.12f)
    ) {
        Text(
            text = channel.displayName,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** Coloured circle holding the category glyph. */
@Composable
fun CategoryAvatar(
    iconName: String,
    colorHex: Long,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp
) {
    val tint = colorFromHex(colorHex)
    Box(
        modifier = modifier
            .size(size)
            .background(tint.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = categoryIconFor(iconName),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

/** Pill shaped segmented selector (period / type / filter). */
@Composable
fun SegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            options.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelect(index) },
                    shape = RoundedCornerShape(11.dp),
                    color = if (selected) MaterialTheme.colorScheme.surface else Color.Transparent,
                    shadowElevation = if (selected) 1.dp else 0.dp
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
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
                    }
                }
            }
        }
    }
}

/** Friendly zero-state with an optional primary action. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(18.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                modifier = Modifier.clickable { onAction() }
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }
    }
}

/** Legend row for the breakdown lists. */
@Composable
fun LegendRow(
    colorHex: Long,
    label: String,
    amountText: String,
    percentText: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .background(colorFromHex(colorHex), CircleShape)
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = amountText,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = percentText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 34.dp),
            textAlign = TextAlign.End
        )
    }
}

// ---------------------------------------------------------------------------
// Charts
// ---------------------------------------------------------------------------

/**
 * Donut chart drawn on a raw [Canvas]: one arc per category with a small gap, a faint track behind
 * the ring, and the period total text-centred inside the hole.
 */
@Composable
fun DonutChart(
    stats: List<CategoryStat>,
    totalCents: Long,
    modifier: Modifier = Modifier,
    centerLabel: String = "合计"
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokeWidth = size.minDimension * 0.19f
            val diameter = size.minDimension - strokeWidth
            val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
            val arcSize = Size(diameter, diameter)

            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
            )

            if (totalCents > 0L && stats.isNotEmpty()) {
                // Distribute the sweep from the stored fractions; fall back to amount share when
                // the stats layer left percentages at zero.
                val fractions = stats.map { stat ->
                    val byPercent = normalizeFraction(stat.percentage)
                    if (byPercent > 0f) {
                        byPercent
                    } else if (totalCents > 0L) {
                        (stat.amountCents.toFloat() / totalCents.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                }
                val sum = fractions.sum()
                val normalised = if (sum > 1f) fractions.map { it / sum } else fractions
                val gap = if (normalised.size > 1) 2.0f else 0f
                var startAngle = -90f
                normalised.forEachIndexed { index, fraction ->
                    val sweep = fraction * 360f
                    if (sweep > 0.4f) {
                        drawArc(
                            color = colorFromHex(stats[index].colorHex),
                            startAngle = startAngle + gap / 2f,
                            sweepAngle = (sweep - gap).coerceAtLeast(0.8f),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                        )
                    }
                    startAngle += sweep
                }
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "¥" + formatCents(totalCents),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

/**
 * Rounded-bar trend chart drawn on a [Canvas]. Expenses render red, income green. Labels are
 * thinned out by a stride once there are more buckets than fit comfortably.
 */
@Composable
fun TrendBarChart(
    points: List<TrendPoint>,
    showExpense: Boolean,
    modifier: Modifier = Modifier
) {
    val barColor = if (showExpense) ExpenseRed else IncomeGreen
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant

    Canvas(modifier = modifier) {
        if (points.isEmpty()) return@Canvas

        val labelBand = 17.dp.toPx()
        val topPadding = 6.dp.toPx()
        val chartHeight = (size.height - labelBand - topPadding).coerceAtLeast(1f)
        val baseline = topPadding + chartHeight

        val values = points.map { if (showExpense) it.expenseCents else it.incomeCents }
        val maxValue = (values.maxOrNull() ?: 0L).coerceAtLeast(1L)

        val slot = size.width / points.size
        val barWidth = (slot * 0.46f).coerceAtMost(26.dp.toPx()).coerceAtLeast(2.dp.toPx())
        val radius = CornerRadius(barWidth / 2f)

        val labelStride = if (points.size <= 8) 1 else ceil(points.size / 7f).toInt().coerceAtLeast(1)
        val textPaint = android.graphics.Paint().apply {
            isAntiAlias = true
            color = labelColor.toArgb()
            textSize = 9.sp.toPx()
            textAlign = android.graphics.Paint.Align.CENTER
        }

        points.forEachIndexed { index, point ->
            val value = if (showExpense) point.expenseCents else point.incomeCents
            val ratio = (value.toFloat() / maxValue.toFloat()).coerceIn(0f, 1f)
            val left = index * slot + (slot - barWidth) / 2f
            val barHeight = if (value > 0L) {
                (chartHeight * ratio).coerceAtLeast(3.dp.toPx())
            } else {
                0f
            }

            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, topPadding),
                size = Size(barWidth, chartHeight),
                cornerRadius = radius
            )
            if (barHeight > 0f) {
                drawRoundRect(
                    color = barColor,
                    topLeft = Offset(left, baseline - barHeight),
                    size = Size(barWidth, barHeight),
                    cornerRadius = radius
                )
            }

            if (index % labelStride == 0) {
                drawContext.canvas.nativeCanvas.drawText(
                    point.label,
                    index * slot + slot / 2f,
                    size.height - 4.dp.toPx(),
                    textPaint
                )
            }
        }

        drawLine(
            color = labelColor.copy(alpha = 0.18f),
            start = Offset(0f, baseline),
            end = Offset(size.width, baseline),
            strokeWidth = 1.dp.toPx()
        )
    }
}

/** Horizontal share bar for the channel distribution card. */
@Composable
fun ShareBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val safe = normalizeFraction(fraction)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(7.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(4.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(safe.coerceAtLeast(if (safe > 0f) 0.02f else 0f))
                .height(7.dp)
                .background(color, RoundedCornerShape(4.dp))
        )
    }
}

/** Label / value row used in detail cards. */
@Composable
fun DetailRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.6f),
            textAlign = TextAlign.End
        )
    }
}

/** Borderless pill button used by chip rows and selectors. */
@Composable
fun SelectableChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        color = if (selected) accent.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface,
        border = if (selected) {
            BorderStroke(1.dp, accent.copy(alpha = 0.5f))
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        }
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accent else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

/** Horizontal scrolling row of [SelectableChip]s with a leading "all" option. */
@Composable
fun <T> ChipScroller(
    options: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T?) -> Unit,
    modifier: Modifier = Modifier,
    allLabel: String = "全部"
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 16.dp)
    ) {
        item {
            SelectableChip(
                text = allLabel,
                selected = selected == null,
                onClick = { onSelect(null) }
            )
        }
        items(options) { option ->
            SelectableChip(
                text = label(option),
                selected = selected == option,
                onClick = { onSelect(option) }
            )
        }
    }
}
