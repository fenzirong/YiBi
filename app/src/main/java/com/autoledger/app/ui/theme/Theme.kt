package com.autoledger.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType

/**
 * YiBi (一笔) design tokens — "Modern Oriental Minimalist Finance".
 *
 * Two identities drive the whole product surface:
 *  - light: 宣纸玉青 — warm rice-paper (#F6F5F0) with deep jade teal ink (#0F6B60);
 *  - dark:  曜石翠墨 — obsidian (#0E1111) with soft jade (#4FD1BE).
 *
 * Semantic money colours live outside the Material colour scheme on purpose: expense red must
 * stay red in both light and dark themes or the ledger becomes unreadable at a glance.
 */

// --- Primary jade family -----------------------------------------------------
val EmeraldPrimary = Color(0xFF0F6B60)
val EmeraldDark = Color(0xFF0A4A42)
val EmeraldLight = Color(0xFF4FD1BE)

// --- Warm champagne accent ---------------------------------------------------
val WarmAccent = Color(0xFFC98A2E)
val WarmAccentSoft = Color(0xFFDFAF6A)

/** Money semantics — never themed. */
val ExpenseRed = Color(0xFFD64545)
val ExpenseRedSoft = Color(0xFFFBE9E9)
val IncomeGreen = Color(0xFF168A5B)
val IncomeGreenSoft = Color(0xFFE5F3ED)
val TransferSlate = Color(0xFF5F6E6B)
val TransferSlateSoft = Color(0xFFECEEEA)

/** Channel brand colours, used for the small "微信 / 支付宝 / 银行卡" pill badges. */
val WeChatGreen = Color(0xFF07C160)
val AlipayBlue = Color(0xFF1677FF)
val BankAmber = Color(0xFFD97706)
val UnionPayRed = Color(0xFFE53935)
val OtherChannelViolet = Color(0xFF7E57C2)
val ManualSlate = Color(0xFF607D8B)

// ---------------------------------------------------------------------------
// Editorial paper / obsidian neutrals
// ---------------------------------------------------------------------------

/** Light "宣纸" neutrals. */
val PaperBackground = Color(0xFFF6F5F0)
val PaperSurface = Color(0xFFFFFFFF)
val PaperVariant = Color(0xFFEFEDE6)
val PaperHairline = Color(0xFFE8E6DF)
val PaperInk = Color(0xFF1A1F1E)

/** Dark "曜石" neutrals. */
val ObsidianBackground = Color(0xFF0E1111)
val ObsidianSurface = Color(0xFF171C1C)
val ObsidianVariant = Color(0xFF202727)
val ObsidianHairline = Color(0xFF283232)
val ObsidianInk = Color(0xFFE8EDEA)

/** Deep jade container (the "seal" tint behind the active navigation tab). */
val JadeContainer = Color(0xFFD7F0EC)
val ChampagneAmber = Color(0xFFC98A2E)

/**
 * OpenType feature tag for tabular (monospaced) digits. Every monetary style carries it so
 * columns of amounts line up like a printed ledger and counters never jitter while animating.
 */
const val TabularFigures = "tnum"

/** Returns [this] style with tabular figures enabled — handy for hand-rolled money text. */
fun TextStyle.withTabularFigures(): TextStyle = copy(fontFeatureSettings = TabularFigures)

private val LightColors = lightColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = JadeContainer,
    onPrimaryContainer = Color(0xFF0A3B36),
    secondary = WarmAccent,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6E7CC),
    onSecondaryContainer = Color(0xFF4A3208),
    tertiary = TransferSlate,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE4EAE8),
    onTertiaryContainer = Color(0xFF16201F),
    error = ExpenseRed,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE7E7),
    onErrorContainer = Color(0xFF4A0F0F),
    background = PaperBackground,
    onBackground = PaperInk,
    surface = PaperSurface,
    onSurface = PaperInk,
    surfaceVariant = PaperVariant,
    onSurfaceVariant = Color(0xFF5D6561),
    outline = Color(0xFFC9C4B6),
    outlineVariant = PaperHairline,
    scrim = Color(0x99000000),
    surfaceDim = Color(0xFFE4E1D8),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF9F4),
    surfaceContainer = Color(0xFFF3F1EA),
    surfaceContainerHigh = Color(0xFFEDEAE1),
    surfaceContainerHighest = Color(0xFFE7E3D9),
    inverseSurface = Color(0xFF23282A),
    inverseOnSurface = Color(0xFFF2F4F1),
    inversePrimary = EmeraldLight
)

private val DarkColors = darkColorScheme(
    primary = EmeraldLight,
    onPrimary = Color(0xFF04201C),
    primaryContainer = Color(0xFF123E38),
    onPrimaryContainer = Color(0xFFB7EDE3),
    secondary = WarmAccentSoft,
    onSecondary = Color(0xFF2A1D04),
    secondaryContainer = Color(0xFF3A2E14),
    onSecondaryContainer = Color(0xFFF2DFBC),
    tertiary = Color(0xFF9FB3AE),
    onTertiary = Color(0xFF16201F),
    tertiaryContainer = Color(0xFF23302D),
    onTertiaryContainer = Color(0xFFD3E2DE),
    error = Color(0xFFF28C8C),
    onError = Color(0xFF2A0A0A),
    errorContainer = Color(0xFF4A1717),
    onErrorContainer = Color(0xFFFFD9D9),
    background = ObsidianBackground,
    onBackground = ObsidianInk,
    surface = ObsidianSurface,
    onSurface = ObsidianInk,
    surfaceVariant = ObsidianVariant,
    onSurfaceVariant = Color(0xFF9FAAA5),
    outline = Color(0xFF3C4A47),
    outlineVariant = ObsidianHairline,
    scrim = Color(0xCC000000),
    surfaceDim = Color(0xFF0B0E0E),
    surfaceBright = Color(0xFF232A29),
    surfaceContainerLowest = Color(0xFF0A0D0D),
    surfaceContainerLow = Color(0xFF141919),
    surfaceContainer = Color(0xFF1A2020),
    surfaceContainerHigh = Color(0xFF212828),
    surfaceContainerHighest = Color(0xFF283030),
    inverseSurface = Color(0xFFE8EDEA),
    inverseOnSurface = Color(0xFF171C1C),
    inversePrimary = EmeraldPrimary
)

// ---------------------------------------------------------------------------
// Typography — editorial hierarchy, tabular numerals
// ---------------------------------------------------------------------------

private val EditorialFamily = FontFamily.Default

/** Builds one tabular-figure style so no money column ever shifts while it animates. */
private fun editorialStyle(
    size: Int,
    lineHeight: Int,
    weight: FontWeight,
    letterSpacing: Double = 0.0
): TextStyle = TextStyle(
    fontFamily = EditorialFamily,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = lineHeight.sp,
    letterSpacing = letterSpacing.sp,
    fontFeatureSettings = TabularFigures
)

/**
 * Display → headline → title → body → label. The weight contrast is deliberately narrow
 * (Bold / SemiBold / Medium / Normal) so the layout reads like a printed ledger, not a poster.
 */
val AutoLedgerTypography = Typography(
    displayLarge = editorialStyle(46, 54, FontWeight.Bold, -1.0),
    displayMedium = editorialStyle(38, 46, FontWeight.Bold, -0.8),
    displaySmall = editorialStyle(31, 38, FontWeight.SemiBold, -0.5),
    headlineLarge = editorialStyle(28, 36, FontWeight.Bold, -0.4),
    headlineMedium = editorialStyle(24, 32, FontWeight.SemiBold, -0.3),
    headlineSmall = editorialStyle(21, 28, FontWeight.SemiBold, -0.2),
    titleLarge = editorialStyle(19, 26, FontWeight.SemiBold, -0.1),
    titleMedium = editorialStyle(16, 23, FontWeight.SemiBold),
    titleSmall = editorialStyle(14, 20, FontWeight.Medium, 0.1),
    bodyLarge = editorialStyle(15, 23, FontWeight.Normal, 0.1),
    bodyMedium = editorialStyle(14, 21, FontWeight.Normal, 0.1),
    bodySmall = editorialStyle(12, 18, FontWeight.Normal, 0.15),
    labelLarge = editorialStyle(13, 18, FontWeight.Medium, 0.2),
    labelMedium = editorialStyle(12, 16, FontWeight.Medium, 0.25),
    labelSmall = editorialStyle(11, 15, FontWeight.Medium, 0.3)
)

/**
 * Root theme for the whole app.
 *
 * Dynamic colour is deliberately not enabled: the jade-and-paper identity plus the fixed money
 * colours (red = spend, green = income) are part of the product, not the device wallpaper.
 */
@Composable
fun AutoLedgerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = AutoLedgerTypography,
        content = content
    )
}

/** Colour used for an amount of the given direction. */
fun typeColor(type: TransactionType): Color = when (type) {
    TransactionType.EXPENSE -> ExpenseRed
    TransactionType.INCOME -> IncomeGreen
    TransactionType.TRANSFER -> TransferSlate
}

/** Faint container tint matching [typeColor]. */
fun typeContainerColor(type: TransactionType): Color = when (type) {
    TransactionType.EXPENSE -> ExpenseRedSoft
    TransactionType.INCOME -> IncomeGreenSoft
    TransactionType.TRANSFER -> TransferSlateSoft
}

/** Human label for a direction. */
fun typeLabel(type: TransactionType): String = when (type) {
    TransactionType.EXPENSE -> "支出"
    TransactionType.INCOME -> "收入"
    TransactionType.TRANSFER -> "转账"
}

/** Signed amount prefix: spend is negative, income positive. */
fun typePrefix(type: TransactionType): String = when (type) {
    TransactionType.EXPENSE -> "-"
    TransactionType.INCOME -> "+"
    TransactionType.TRANSFER -> ""
}

/** Brand colour of a payment channel. */
fun channelColor(channel: PaymentChannel): Color = when (channel) {
    PaymentChannel.WECHAT -> WeChatGreen
    PaymentChannel.ALIPAY -> AlipayBlue
    PaymentChannel.BANK_CARD -> BankAmber
    PaymentChannel.UNIONPAY -> UnionPayRed
    PaymentChannel.OTHER_APP -> OtherChannelViolet
    PaymentChannel.MANUAL -> ManualSlate
}
