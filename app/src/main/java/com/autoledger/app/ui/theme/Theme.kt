package com.autoledger.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.autoledger.app.model.PaymentChannel
import com.autoledger.app.model.TransactionType

/**
 * YiBi (一笔) design tokens.
 *
 * Semantic money colours live outside the Material colour scheme on purpose: expense red must
 * stay red in both light and dark themes or the ledger becomes unreadable at a glance.
 */
val EmeraldPrimary = Color(0xFF00897B)
val EmeraldDark = Color(0xFF00695C)
val EmeraldLight = Color(0xFF4DB6AC)
val WarmAccent = Color(0xFFF57C00)
val WarmAccentSoft = Color(0xFFFFB74D)

/** Money semantics — never themed. */
val ExpenseRed = Color(0xFFE53935)
val ExpenseRedSoft = Color(0xFFFFEBEE)
val IncomeGreen = Color(0xFF2E7D32)
val IncomeGreenSoft = Color(0xFFE8F5E9)
val TransferSlate = Color(0xFF546E7A)
val TransferSlateSoft = Color(0xFFECEFF1)

/** Channel brand colours, used for the small "微信 / 支付宝 / 银行卡" pill badges. */
val WeChatGreen = Color(0xFF07C160)
val AlipayBlue = Color(0xFF1677FF)
val BankAmber = Color(0xFFD97706)
val UnionPayRed = Color(0xFFE53935)
val OtherChannelViolet = Color(0xFF7E57C2)
val ManualSlate = Color(0xFF607D8B)

private val LightColors = lightColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFB2DFDB),
    onPrimaryContainer = Color(0xFF00251F),
    secondary = WarmAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0B2),
    onSecondaryContainer = Color(0xFF3D2100),
    tertiary = TransferSlate,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7E0E4),
    onTertiaryContainer = Color(0xFF15242B),
    error = ExpenseRed,
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFF6F9F8),
    onBackground = Color(0xFF141C1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF141C1B),
    surfaceVariant = Color(0xFFE3EEEC),
    onSurfaceVariant = Color(0xFF44524F),
    outline = Color(0xFF9FB3AF),
    outlineVariant = Color(0xFFD3E0DD),
    scrim = Color(0x99000000)
)

private val DarkColors = darkColorScheme(
    primary = EmeraldLight,
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF005045),
    onPrimaryContainer = Color(0xFFB2DFDB),
    secondary = WarmAccentSoft,
    onSecondary = Color(0xFF412D00),
    secondaryContainer = Color(0xFF5C4200),
    onSecondaryContainer = Color(0xFFFFE0B2),
    tertiary = Color(0xFFB0BEC5),
    onTertiary = Color(0xFF1E2A30),
    tertiaryContainer = Color(0xFF37474F),
    onTertiaryContainer = Color(0xFFCFD8DC),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0E1413),
    onBackground = Color(0xFFE0E7E5),
    surface = Color(0xFF141B1A),
    onSurface = Color(0xFFE0E7E5),
    surfaceVariant = Color(0xFF26332F),
    onSurfaceVariant = Color(0xFFB6C6C1),
    outline = Color(0xFF6B7D79),
    outlineVariant = Color(0xFF33423F),
    scrim = Color(0xCC000000)
)

/**
 * Root theme for the whole app.
 *
 * Dynamic colour is deliberately not enabled: the emerald identity plus the fixed money colours
 * (red = spend, green = income) are part of the product, not the device wallpaper.
 */
@Composable
fun AutoLedgerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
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
