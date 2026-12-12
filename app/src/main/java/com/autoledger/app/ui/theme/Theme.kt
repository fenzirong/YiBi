package com.autoledger.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.autoledger.app.model.AppThemeStyle
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.ThemeMode
import com.autoledger.app.model.TransactionType

/**
 * YiBi (一笔) design tokens — 6 curated Oriental Minimalist Finance themes × Light / Dark / System.
 *
 * Semantic money colours (ExpenseRed / IncomeGreen) stay consistent across themes so the ledger
 * stays readable at a glance regardless of which palette the user chooses.
 */

// --- Primary jade family (default tokens preserved for full backward compatibility) ---
val EmeraldPrimary = Color(0xFF0F6B60)
val EmeraldDark = Color(0xFF0A4A42)
val EmeraldLight = Color(0xFF4FD1BE)

// --- Warm champagne accent ---
val WarmAccent = Color(0xFFC98A2E)
val WarmAccentSoft = Color(0xFFDFAF6A)

/** Money semantics — never themed. */
val ExpenseRed = Color(0xFFD64545)
val ExpenseRedSoft = Color(0xFFFBE9E9)
val IncomeGreen = Color(0xFF168A5B)
val IncomeGreenSoft = Color(0xFFE5F3ED)
val TransferSlate = Color(0xFF5F6E6B)
val TransferSlateSoft = Color(0xFFECEEEA)

/** Channel brand colours. */
val WeChatGreen = Color(0xFF07C160)
val AlipayBlue = Color(0xFF1677FF)
val BankAmber = Color(0xFFD97706)
val UnionPayRed = Color(0xFFE53935)
val OtherChannelViolet = Color(0xFF7E57C2)
val ManualSlate = Color(0xFF607D8B)

// --- Editorial paper / obsidian neutrals ---
val PaperBackground = Color(0xFFF6F5F0)
val PaperSurface = Color(0xFFFFFFFF)
val PaperVariant = Color(0xFFEFEDE6)
val PaperHairline = Color(0xFFE8E6DF)
val PaperInk = Color(0xFF1A1F1E)

val ObsidianBackground = Color(0xFF0E1111)
val ObsidianSurface = Color(0xFF171C1C)
val ObsidianVariant = Color(0xFF202727)
val ObsidianHairline = Color(0xFF283232)
val ObsidianInk = Color(0xFFE8EDEA)

val JadeContainer = Color(0xFFD7F0EC)
val ChampagneAmber = Color(0xFFC98A2E)

const val TabularFigures = "tnum"

fun TextStyle.withTabularFigures(): TextStyle = copy(fontFeatureSettings = TabularFigures)

/**
 * Per-theme hero gradient palette so Bills, Assets, Items, and Settings hero cards transform
 * harmoniously whenever the user switches themes.
 */
@Immutable
data class YiBiHeroPalette(
    val heroStart: Color,
    val heroEnd: Color,
    val wealthStart: Color,
    val wealthEnd: Color,
    val accentGold: Color,
    val previewPrimary: Color,
    val previewAccent: Color
)

private val JadeHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFF0D4F47),
    heroEnd = Color(0xFF147A6E),
    wealthStart = Color(0xFF132624),
    wealthEnd = Color(0xFF1D423E),
    accentGold = Color(0xFFF5C26B),
    previewPrimary = Color(0xFF0F6B60),
    previewAccent = Color(0xFFC98A2E)
)

private val InkGoldHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFF1B1F24),
    heroEnd = Color(0xFF313942),
    wealthStart = Color(0xFF121417),
    wealthEnd = Color(0xFF262B32),
    accentGold = Color(0xFFE7B866),
    previewPrimary = Color(0xFF232830),
    previewAccent = Color(0xFFC8963E)
)

private val SakuraHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFFA63756),
    heroEnd = Color(0xFFD65E7D),
    wealthStart = Color(0xFF3E1B28),
    wealthEnd = Color(0xFF6B2D44),
    accentGold = Color(0xFFF9D7B9),
    previewPrimary = Color(0xFFC84B6A),
    previewAccent = Color(0xFFE59876)
)

private val IndigoHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFF1B3F7A),
    heroEnd = Color(0xFF2B62B8),
    wealthStart = Color(0xFF12233E),
    wealthEnd = Color(0xFF1E3B6B),
    accentGold = Color(0xFFF0C475),
    previewPrimary = Color(0xFF2558A8),
    previewAccent = Color(0xFFC28B37)
)

private val AmberHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFF9E441A),
    heroEnd = Color(0xFFD16630),
    wealthStart = Color(0xFF361D11),
    wealthEnd = Color(0xFF5D321D),
    accentGold = Color(0xFFF7D59C),
    previewPrimary = Color(0xFFC45B28),
    previewAccent = Color(0xFFD99B3D)
)

private val LavenderHeroPalette = YiBiHeroPalette(
    heroStart = Color(0xFF4F3772),
    heroEnd = Color(0xFF7755A8),
    wealthStart = Color(0xFF231835),
    wealthEnd = Color(0xFF3D2A5C),
    accentGold = Color(0xFFF3C6A8),
    previewPrimary = Color(0xFF6A4C93),
    previewAccent = Color(0xFFC47B63)
)

fun previewPaletteFor(style: AppThemeStyle): YiBiHeroPalette = when (style) {
    AppThemeStyle.JADE -> JadeHeroPalette
    AppThemeStyle.INK_GOLD -> InkGoldHeroPalette
    AppThemeStyle.SAKURA -> SakuraHeroPalette
    AppThemeStyle.INDIGO -> IndigoHeroPalette
    AppThemeStyle.AMBER -> AmberHeroPalette
    AppThemeStyle.LAVENDER -> LavenderHeroPalette
}

val LocalYiBiPalette = staticCompositionLocalOf { JadeHeroPalette }

// ---------------------------------------------------------------------------
// 6 Curated ColorSchemes (Light & Dark)
// ---------------------------------------------------------------------------

private fun buildLightScheme(
    primary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    background: Color,
    surfaceVariant: Color,
    outlineVariant: Color,
    inversePrimary: Color
): ColorScheme = lightColorScheme(
    primary = primary,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = secondary,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = secondaryContainer,
    onSecondaryContainer = onSecondaryContainer,
    tertiary = TransferSlate,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE4EAE8),
    onTertiaryContainer = Color(0xFF16201F),
    error = ExpenseRed,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFBE7E7),
    onErrorContainer = Color(0xFF4A0F0F),
    background = background,
    onBackground = PaperInk,
    surface = PaperSurface,
    onSurface = PaperInk,
    surfaceVariant = surfaceVariant,
    onSurfaceVariant = Color(0xFF5D6561),
    outline = Color(0xFFC9C4B6),
    outlineVariant = outlineVariant,
    scrim = Color(0x99000000),
    surfaceDim = Color(0xFFE4E1D8),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF9F4),
    surfaceContainer = surfaceVariant,
    surfaceContainerHigh = Color(0xFFEDEAE1),
    surfaceContainerHighest = Color(0xFFE7E3D9),
    inverseSurface = Color(0xFF23282A),
    inverseOnSurface = Color(0xFFF2F4F1),
    inversePrimary = inversePrimary
)

private fun buildDarkScheme(
    primary: Color,
    onPrimary: Color,
    primaryContainer: Color,
    onPrimaryContainer: Color,
    secondary: Color,
    secondaryContainer: Color,
    onSecondaryContainer: Color,
    background: Color,
    surface: Color,
    surfaceVariant: Color,
    outlineVariant: Color,
    inversePrimary: Color
): ColorScheme = darkColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = primaryContainer,
    onPrimaryContainer = onPrimaryContainer,
    secondary = secondary,
    onSecondary = Color(0xFF2A1D04),
    secondaryContainer = secondaryContainer,
    onSecondaryContainer = onSecondaryContainer,
    tertiary = Color(0xFF9FB3AE),
    onTertiary = Color(0xFF16201F),
    tertiaryContainer = Color(0xFF23302D),
    onTertiaryContainer = Color(0xFFD3E2DE),
    error = Color(0xFFF28C8C),
    onError = Color(0xFF2A0A0A),
    errorContainer = Color(0xFF4A1717),
    onErrorContainer = Color(0xFFFFD9D9),
    background = background,
    onBackground = ObsidianInk,
    surface = surface,
    onSurface = ObsidianInk,
    surfaceVariant = surfaceVariant,
    onSurfaceVariant = Color(0xFF9FAAA5),
    outline = Color(0xFF3C4A47),
    outlineVariant = outlineVariant,
    scrim = Color(0xCC000000),
    surfaceDim = background,
    surfaceBright = Color(0xFF252B2D),
    surfaceContainerLowest = Color(0xFF0A0D0D),
    surfaceContainerLow = surface,
    surfaceContainer = surfaceVariant,
    surfaceContainerHigh = Color(0xFF23292B),
    surfaceContainerHighest = Color(0xFF2B3235),
    inverseSurface = Color(0xFFE8EDEA),
    inverseOnSurface = Color(0xFF171C1C),
    inversePrimary = inversePrimary
)

private fun lightSchemeFor(style: AppThemeStyle): ColorScheme = when (style) {
    AppThemeStyle.JADE -> buildLightScheme(
        primary = EmeraldPrimary,
        primaryContainer = JadeContainer,
        onPrimaryContainer = Color(0xFF0A3B36),
        secondary = WarmAccent,
        secondaryContainer = Color(0xFFF6E7CC),
        onSecondaryContainer = Color(0xFF4A3208),
        background = PaperBackground,
        surfaceVariant = PaperVariant,
        outlineVariant = PaperHairline,
        inversePrimary = EmeraldLight
    )

    AppThemeStyle.INK_GOLD -> buildLightScheme(
        primary = Color(0xFF232830),
        primaryContainer = Color(0xFFE5E8EC),
        onPrimaryContainer = Color(0xFF14181D),
        secondary = Color(0xFFB8862D),
        secondaryContainer = Color(0xFFF5E9D0),
        onSecondaryContainer = Color(0xFF473007),
        background = Color(0xFFF6F6F4),
        surfaceVariant = Color(0xFFECECE8),
        outlineVariant = Color(0xFFE3E2DC),
        inversePrimary = Color(0xFFD4DCE6)
    )

    AppThemeStyle.SAKURA -> buildLightScheme(
        primary = Color(0xFFC84B6A),
        primaryContainer = Color(0xFFFCE2E8),
        onPrimaryContainer = Color(0xFF5D1328),
        secondary = Color(0xFFD98C5F),
        secondaryContainer = Color(0xFFFAEADF),
        onSecondaryContainer = Color(0xFF4F2811),
        background = Color(0xFFFDF7F8),
        surfaceVariant = Color(0xFFF5EBEE),
        outlineVariant = Color(0xFFEDE0E4),
        inversePrimary = Color(0xFFF6A5B9)
    )

    AppThemeStyle.INDIGO -> buildLightScheme(
        primary = Color(0xFF2558A8),
        primaryContainer = Color(0xFFDCE8FA),
        onPrimaryContainer = Color(0xFF0E2B5C),
        secondary = Color(0xFFC28B37),
        secondaryContainer = Color(0xFFF7EBD5),
        onSecondaryContainer = Color(0xFF4A320A),
        background = Color(0xFFF4F7FA),
        surfaceVariant = Color(0xFFE9EFF6),
        outlineVariant = Color(0xFFDFE7F0),
        inversePrimary = Color(0xFF9BC0F8)
    )

    AppThemeStyle.AMBER -> buildLightScheme(
        primary = Color(0xFFC45B28),
        primaryContainer = Color(0xFFFCE5D8),
        onPrimaryContainer = Color(0xFF582107),
        secondary = Color(0xFF9A6B2F),
        secondaryContainer = Color(0xFFF4E7D2),
        onSecondaryContainer = Color(0xFF402A09),
        background = Color(0xFFFAF6F0),
        surfaceVariant = Color(0xFFF2EAE0),
        outlineVariant = Color(0xFFE9DFD3),
        inversePrimary = Color(0xFFF4B08A)
    )

    AppThemeStyle.LAVENDER -> buildLightScheme(
        primary = Color(0xFF6A4C93),
        primaryContainer = Color(0xFFEBE2F7),
        onPrimaryContainer = Color(0xFF2E1A4A),
        secondary = Color(0xFFC47B63),
        secondaryContainer = Color(0xFFF8E6DF),
        onSecondaryContainer = Color(0xFF4E261A),
        background = Color(0xFFF7F5FA),
        surfaceVariant = Color(0xFFEEEAF4),
        outlineVariant = Color(0xFFE5DFEE),
        inversePrimary = Color(0xFFCBB5EA)
    )
}

private fun darkSchemeFor(style: AppThemeStyle): ColorScheme = when (style) {
    AppThemeStyle.JADE -> buildDarkScheme(
        primary = EmeraldLight,
        onPrimary = Color(0xFF04201C),
        primaryContainer = Color(0xFF123E38),
        onPrimaryContainer = Color(0xFFB7EDE3),
        secondary = WarmAccentSoft,
        secondaryContainer = Color(0xFF3A2E14),
        onSecondaryContainer = Color(0xFFF2DFBC),
        background = ObsidianBackground,
        surface = ObsidianSurface,
        surfaceVariant = ObsidianVariant,
        outlineVariant = ObsidianHairline,
        inversePrimary = EmeraldPrimary
    )

    AppThemeStyle.INK_GOLD -> buildDarkScheme(
        primary = Color(0xFFE7B866),
        onPrimary = Color(0xFF2A1D04),
        primaryContainer = Color(0xFF332B1D),
        onPrimaryContainer = Color(0xFFF6DFB0),
        secondary = Color(0xFFC5CFD9),
        secondaryContainer = Color(0xFF282E36),
        onSecondaryContainer = Color(0xFFE2E8EF),
        background = Color(0xFF0D0F12),
        surface = Color(0xFF16191E),
        surfaceVariant = Color(0xFF1F242B),
        outlineVariant = Color(0xFF2B313A),
        inversePrimary = Color(0xFF232830)
    )

    AppThemeStyle.SAKURA -> buildDarkScheme(
        primary = Color(0xFFF49AB1),
        onPrimary = Color(0xFF3B0C1B),
        primaryContainer = Color(0xFF4D1D2D),
        onPrimaryContainer = Color(0xFFFFD9E2),
        secondary = Color(0xFFF0B490),
        secondaryContainer = Color(0xFF432719),
        onSecondaryContainer = Color(0xFFFFDFCC),
        background = Color(0xFF140E11),
        surface = Color(0xFF1E161A),
        surfaceVariant = Color(0xFF291F24),
        outlineVariant = Color(0xFF382A31),
        inversePrimary = Color(0xFFC84B6A)
    )

    AppThemeStyle.INDIGO -> buildDarkScheme(
        primary = Color(0xFF8AB8FA),
        onPrimary = Color(0xFF08224A),
        primaryContainer = Color(0xFF183666),
        onPrimaryContainer = Color(0xFFD6E6FF),
        secondary = Color(0xFFE5BA72),
        secondaryContainer = Color(0xFF3B2E16),
        onSecondaryContainer = Color(0xFFF7E4BE),
        background = Color(0xFF0C1017),
        surface = Color(0xFF141B25),
        surfaceVariant = Color(0xFF1C2533),
        outlineVariant = Color(0xFF273447),
        inversePrimary = Color(0xFF2558A8)
    )

    AppThemeStyle.AMBER -> buildDarkScheme(
        primary = Color(0xFFF2A072),
        onPrimary = Color(0xFF3B1503),
        primaryContainer = Color(0xFF52230D),
        onPrimaryContainer = Color(0xFFFFDCC8),
        secondary = Color(0xFFE5BD79),
        secondaryContainer = Color(0xFF3B2E14),
        onSecondaryContainer = Color(0xFFF7E4BE),
        background = Color(0xFF14100D),
        surface = Color(0xFF1E1814),
        surfaceVariant = Color(0xFF2A221C),
        outlineVariant = Color(0xFF382E26),
        inversePrimary = Color(0xFFC45B28)
    )

    AppThemeStyle.LAVENDER -> buildDarkScheme(
        primary = Color(0xFFC5A8F0),
        onPrimary = Color(0xFF251142),
        primaryContainer = Color(0xFF3B255E),
        onPrimaryContainer = Color(0xFFEADCF9),
        secondary = Color(0xFFE8A690),
        secondaryContainer = Color(0xFF42231B),
        onSecondaryContainer = Color(0xFFFFDDD2),
        background = Color(0xFF110E16),
        surface = Color(0xFF1A1622),
        surfaceVariant = Color(0xFF241E2F),
        outlineVariant = Color(0xFF332B42),
        inversePrimary = Color(0xFF6A4C93)
    )
}

// ---------------------------------------------------------------------------
// Typography — editorial hierarchy, tabular numerals
// ---------------------------------------------------------------------------

private val EditorialFamily = FontFamily.Default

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
 */
@Composable
fun AutoLedgerTheme(
    themeStyle: AppThemeStyle = AppThemeStyle.JADE,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    darkTheme: Boolean = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    },
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) darkSchemeFor(themeStyle) else lightSchemeFor(themeStyle)
    val heroPalette = previewPaletteFor(themeStyle)
    CompositionLocalProvider(LocalYiBiPalette provides heroPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AutoLedgerTypography,
            content = content
        )
    }
}

fun typeColor(type: TransactionType): Color = when (type) {
    TransactionType.EXPENSE -> ExpenseRed
    TransactionType.INCOME -> IncomeGreen
    TransactionType.TRANSFER -> TransferSlate
}

fun typeContainerColor(type: TransactionType): Color = when (type) {
    TransactionType.EXPENSE -> ExpenseRedSoft
    TransactionType.INCOME -> IncomeGreenSoft
    TransactionType.TRANSFER -> TransferSlateSoft
}

fun typeLabel(type: TransactionType): String = when (type) {
    TransactionType.EXPENSE -> "支出"
    TransactionType.INCOME -> "收入"
    TransactionType.TRANSFER -> "转账"
}

fun typePrefix(type: TransactionType): String = when (type) {
    TransactionType.EXPENSE -> "-"
    TransactionType.INCOME -> "+"
    TransactionType.TRANSFER -> ""
}

fun channelColor(channel: PaymentChannel): Color = when (channel) {
    PaymentChannel.WECHAT -> WeChatGreen
    PaymentChannel.ALIPAY -> AlipayBlue
    PaymentChannel.BANK_CARD -> BankAmber
    PaymentChannel.UNIONPAY -> UnionPayRed
    PaymentChannel.OTHER_APP -> OtherChannelViolet
    PaymentChannel.MANUAL -> ManualSlate
}
