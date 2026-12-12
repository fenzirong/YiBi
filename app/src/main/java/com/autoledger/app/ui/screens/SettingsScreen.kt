package com.autoledger.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.autoledger.app.BuildConfig
import com.autoledger.app.capture.PermissionHelper
import com.autoledger.app.capture.SampleNotifications
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.AppThemeStyle
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.ParseSimulationResult
import com.autoledger.app.model.RawPaymentEvent
import com.autoledger.app.model.ThemeMode
import com.autoledger.app.ui.MainUiState
import com.autoledger.app.ui.components.DetailRow
import com.autoledger.app.ui.components.SelectableChip
import com.autoledger.app.ui.components.formatCents
import com.autoledger.app.ui.theme.ExpenseRed
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.LocalYiBiPalette
import com.autoledger.app.ui.theme.WarmAccent
import com.autoledger.app.ui.theme.previewPaletteFor
import java.nio.charset.Charset
import kotlin.math.roundToLong

/** MIME filter for the "import official bill" document picker. */
private val CSV_MIME_TYPES = arrayOf(
    "text/csv",
    "text/comma-separated-values",
    "text/plain",
    "application/csv",
    "application/vnd.ms-excel",
    "application/octet-stream"
)

/** MIME filter for the "restore JSON backup" document picker. */
private val JSON_MIME_TYPES = arrayOf(
    "application/json",
    "text/plain",
    "application/octet-stream"
)

// ---------------------------------------------------------------------------
// Editorial scaffolding
// ---------------------------------------------------------------------------

/** Tabular figures: every numeral on this screen is a ledger figure and must line up. */
private fun TextStyle.tnum(): TextStyle = copy(fontFeatureSettings = "tnum")

/** 1.dp hairline used instead of shadows to separate content. */
@Composable
private fun settingsHairline(): Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

/** The screen's only container shape: crisp 20.dp rice-paper card with a 1.dp hairline. */
@Composable
private fun SettingsCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, settingsHairline()),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (subtitle != null) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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

/**
 * 设置 tab: brand header, permission centre (incl. the floating confirm overlay), the
 * 后台防杀保活中心 (listener liveness / keep-alive notification / vendor auto-start),
 * capture switches, dedup / budget, the built-in notification & SMS simulator, and the
 * import / export / backup-restore card.
 */
@Composable
fun SettingsScreen(
    state: MainUiState,
    onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
    onSimulateParse: (RawPaymentEvent) -> Unit,
    onCommitEvent: (RawPaymentEvent) -> Unit,
    onClearSimulation: () -> Unit,
    onBuildCsv: () -> String,
    onImportOfficialCsv: (String) -> Unit,
    onExportBackupJson: ((String) -> Unit) -> Unit,
    onRestoreBackupJson: (String) -> Unit,
    onPreviewFloatingOverlay: () -> Unit,
    onOpenQuickRecord: () -> Unit = {},
    onPickReceiptImage: () -> Unit = {},
    onTestDeepLink: (String) -> Unit = {},
    onToggleKeepAlive: (Boolean) -> Unit = {},
    onRebindListener: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }

    // Re-read the OS permission states whenever the screen returns to the foreground, so the
    // "前往开启" hint is honest the moment the user comes back from system settings.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val smsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshTick += 1
    }

    var importStatus by remember { mutableStateOf<String?>(null) }
    var importFailed by remember { mutableStateOf(false) }

    // 官方账单 CSV: bytes -> UTF-8, falling back to GBK when the UTF-8 decode left replacement
    // characters behind (WeChat / Alipay exports are frequently GBK on mainland machines).
    val csvImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = readDocumentBytes(context, uri)?.let { decodeWithGbkFallback(it) }
            if (text.isNullOrBlank()) {
                importFailed = true
                importStatus = "读取失败：无法解析所选文件"
            } else {
                importFailed = false
                importStatus = "已读取 ${text.length} 个字符，正在解析…"
                onImportOfficialCsv(text)
            }
        }
    }

    // JSON 全量备份恢复: always UTF-8.
    val jsonRestoreLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = readDocumentBytes(context, uri)?.let { String(it, Charsets.UTF_8) }
            if (text.isNullOrBlank()) {
                importFailed = true
                importStatus = "恢复失败：备份文件为空或不可读"
            } else {
                importFailed = false
                importStatus = "已读取备份，正在恢复…"
                onRestoreBackupJson(text)
            }
        }
    }

    val notificationEnabled = remember(refreshTick) {
        PermissionHelper.isNotificationListenerEnabled(context)
    }
    val smsGranted = remember(refreshTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) ==
            PackageManager.PERMISSION_GRANTED
    }
    val accessibilityEnabled = remember(refreshTick) {
        PermissionHelper.isAccessibilityEnabled(context)
    }
    val batteryWhitelisted = remember(refreshTick) {
        PermissionHelper.isIgnoringBatteryOptimizations(context)
    }
    val overlayGranted = remember(refreshTick) {
        PermissionHelper.canDrawOverlays(context)
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { BrandHeader(transactionCount = state.allTransactions.size) }

        item {
            ThemePickerCard(
                currentStyle = state.settings.themeStyle,
                currentMode = state.settings.themeMode,
                onStyleSelected = { style ->
                    onSettingsChange { it.copy(themeStyle = style) }
                },
                onModeSelected = { mode ->
                    onSettingsChange { it.copy(themeMode = mode) }
                }
            )
        }

        item {
            ZeroPermissionCard(
                isOcrProcessing = state.isOcrProcessing,
                onOpenQuickRecord = onOpenQuickRecord,
                onPickReceiptImage = onPickReceiptImage,
                onTestDeepLink = onTestDeepLink
            )
        }

        item {
            SettingsCard(
                title = "权限状态中心",
                subtitle = "五项权限全部就绪后，自动记账才会稳定运行"
            ) {
                PermissionRow(
                    icon = Icons.Rounded.Notifications,
                    title = "通知使用权",
                    subtitle = "监听微信 / 支付宝 / 银行 App 的支付通知",
                    granted = notificationEnabled,
                    onAction = { PermissionHelper.openNotificationListenerSettings(context) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    icon = Icons.Rounded.Sms,
                    title = "银行短信读取权限",
                    subtitle = "扣款短信需要 RECEIVE_SMS / READ_SMS 运行时授权",
                    granted = smsGranted,
                    actionLabel = if (smsGranted) "已授权" else "立即授权",
                    onAction = {
                        smsLauncher.launch(
                            arrayOf(
                                Manifest.permission.RECEIVE_SMS,
                                Manifest.permission.READ_SMS
                            )
                        )
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    icon = Icons.Rounded.Accessibility,
                    title = "无障碍兜底服务",
                    subtitle = "通知被折叠时，用无障碍抓取支付页面文本",
                    granted = accessibilityEnabled,
                    actionLabel = if (accessibilityEnabled) "已开启" else "去开启",
                    onAction = { PermissionHelper.openAccessibilitySettings(context) }
                )
                if (accessibilityEnabled != state.settings.accessibilityFallbackEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = WarmAccent.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = if (accessibilityEnabled) {
                                "系统无障碍已开启，建议同时打开下方开关以启用兜底解析"
                            } else {
                                "系统无障碍未开启，兜底解析不会生效"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = WarmAccent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    icon = Icons.Rounded.BatterySaver,
                    title = "电池优化白名单",
                    subtitle = "避免系统休眠时杀掉通知监听服务",
                    granted = batteryWhitelisted,
                    actionLabel = if (batteryWhitelisted) "已加入白名单" else "一键加入",
                    onAction = { PermissionHelper.requestIgnoreBatteryOptimizations(context) }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 10.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                PermissionRow(
                    icon = Icons.Rounded.PictureInPictureAlt,
                    title = "悬浮记账确认窗",
                    subtitle = "识别到支付后先弹小窗，一次点击确认入账",
                    granted = overlayGranted,
                    actionLabel = if (overlayGranted) "已授权" else "去授权",
                    onAction = { PermissionHelper.openOverlaySettings(context) }
                )
            }
        }

        item {
            KeepAliveCenterCard(
                notificationEnabled = notificationEnabled,
                listenerConnected = state.isNotificationListenerConnected,
                keepAliveEnabled = state.settings.keepAliveForegroundEnabled,
                onToggleKeepAlive = onToggleKeepAlive,
                onRebindListener = onRebindListener,
                onOpenAutoStart = { PermissionHelper.openAutoStartSettings(context) }
            )
        }

        item {
            FloatingConfirmCard(
                overlayGranted = overlayGranted,
                enabled = state.settings.floatingConfirmEnabled,
                onEnabledChange = { value ->
                    onSettingsChange { it.copy(floatingConfirmEnabled = value) }
                },
                onRequestPermission = { PermissionHelper.openOverlaySettings(context) },
                onPreview = onPreviewFloatingOverlay
            )
        }

        item {
            SettingsCard(title = "渠道开关", subtitle = "关掉的渠道不会写入任何账单") {
                ToggleRow(
                    title = "总开关",
                    subtitle = "关闭后所有渠道停止自动记账",
                    checked = state.settings.autoRecordEnabled,
                    onCheckedChange = { value ->
                        onSettingsChange { it.copy(autoRecordEnabled = value) }
                    }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                ToggleRow(
                    title = "微信",
                    subtitle = "微信支付通知",
                    checked = state.settings.listenWeChat,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(listenWeChat = value) } }
                )
                ToggleRow(
                    title = "支付宝",
                    subtitle = "支付宝支付通知",
                    checked = state.settings.listenAlipay,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(listenAlipay = value) } }
                )
                ToggleRow(
                    title = "银行短信",
                    subtitle = "储蓄卡 / 信用卡扣款短信",
                    checked = state.settings.listenBankSms,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(listenBankSms = value) } }
                )
                ToggleRow(
                    title = "银行 App 通知",
                    subtitle = "招商 / 工行等 App 的动账提醒",
                    checked = state.settings.listenBankApp,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(listenBankApp = value) } }
                )
                ToggleRow(
                    title = "云闪付",
                    subtitle = "云闪付消费通知",
                    checked = state.settings.listenUnionPay,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(listenUnionPay = value) } }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                ToggleRow(
                    title = "入账通知提醒",
                    subtitle = "自动记账成功后弹一条确认通知",
                    checked = state.settings.notifyOnRecord,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value -> onSettingsChange { it.copy(notifyOnRecord = value) } }
                )
                ToggleRow(
                    title = "无障碍兜底解析",
                    subtitle = "通知被折叠或缺少金额时启用（实验特性）",
                    checked = state.settings.accessibilityFallbackEnabled,
                    enabled = state.settings.autoRecordEnabled,
                    onCheckedChange = { value ->
                        onSettingsChange { it.copy(accessibilityFallbackEnabled = value) }
                    }
                )
            }
        }

        item {
            DedupAndBudgetCard(settings = state.settings, onSettingsChange = onSettingsChange)
        }

        item {
            SimulatorCard(
                simulation = state.simulation,
                isSimulating = state.isSimulating,
                onSimulateParse = onSimulateParse,
                onCommitEvent = onCommitEvent,
                onClearSimulation = onClearSimulation
            )
        }

        item {
            DataTransferCard(
                transactionCount = state.allTransactions.size,
                importStatus = importStatus,
                importFailed = importFailed,
                onBuildCsv = onBuildCsv,
                onPickCsv = { csvImportLauncher.launch(CSV_MIME_TYPES) },
                onExportBackupJson = onExportBackupJson,
                onPickJsonRestore = { jsonRestoreLauncher.launch(JSON_MIME_TYPES) }
            )
        }

        item {
            Text(
                text = "一笔一划 · 纯本地零网络零广告自动记账 · 所有账单仅保存在本机数据库",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Brand header
// ---------------------------------------------------------------------------

@Composable
private fun BrandHeader(transactionCount: Int) {
    val heroPalette = LocalYiBiPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(listOf(heroPalette.heroStart, heroPalette.heroEnd))
            )
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(Color.White.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "一笔",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "「一笔」",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "一笔一划 · 纯本地零网络零广告自动记账",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.86f)
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color.White.copy(alpha = 0.18f)
                ) {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "$transactionCount 笔已记录",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 外观与主题选择器
// ---------------------------------------------------------------------------

@Composable
private fun ThemePickerCard(
    currentStyle: AppThemeStyle,
    currentMode: ThemeMode,
    onStyleSelected: (AppThemeStyle) -> Unit,
    onModeSelected: (ThemeMode) -> Unit
) {
    SettingsCard(
        title = "外观与主题",
        subtitle = "6 套东方美学配色 · 支持浅色 / 深色 / 跟随系统"
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThemeMode.entries.forEach { mode ->
                SelectableChip(
                    text = mode.displayName,
                    selected = currentMode == mode,
                    onClick = { onModeSelected(mode) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        val rows = remember { AppThemeStyle.entries.chunked(2) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { style ->
                        val selected = style == currentStyle
                        val preview = previewPaletteFor(style)
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onStyleSelected(style) },
                            shape = RoundedCornerShape(16.dp),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    settingsHairline()
                                }
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(
                                            Brush.linearGradient(
                                                listOf(preview.previewPrimary, preview.previewAccent)
                                            )
                                        )
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = style.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = style.subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (selected) {
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "已选主题",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 零权限快捷记账中心
// ---------------------------------------------------------------------------

/** DeepLink 示例串：文档、剪贴板与「一键测试」共用同一份，避免三处各写一遍写错。 */
private const val DEEP_LINK_SAMPLE: String =
    "yibi://record?amount=19.9&merchant=瑞幸咖啡&channel=wechat&auto=true"

/**
 * 零权限快捷记账中心。
 *
 * 三条入口都不申请通知读取 / 无障碍 / 短信这类敏感权限：
 *  1. 支付截图离线 OCR —— 系统分享进「一笔」，或在应用内直接选图；
 *  2. 一句话速记 + 通知栏磁贴 —— 下拉通知栏编辑磁贴，一键拉起速记；
 *  3. `yibi://` DeepLink —— 让快捷指令 / 脚本 / 其他 App 直接把账记进来。
 */
@Composable
private fun ZeroPermissionCard(
    isOcrProcessing: Boolean,
    onOpenQuickRecord: () -> Unit,
    onPickReceiptImage: () -> Unit,
    onTestDeepLink: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    SettingsCard(
        title = "零权限快捷记账中心",
        subtitle = "一个敏感权限都不给，也能把账记上 —— 三条离线入口随时可用"
    ) {
        // ---- 1. 支付截图离线 OCR ------------------------------------------
        QuickEntryHeader(
            index = "1",
            icon = Icons.Rounded.DocumentScanner,
            title = "支付截图离线 OCR",
            subtitle = "截图不出手机，识别完全在本机完成"
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "微信 / 支付宝 / 银行 App 里截一张支付详情图，在系统分享面板选「一笔」即可；" +
                "也可以直接点下面的按钮挑一张截图。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onPickReceiptImage) {
                Icon(
                    imageVector = Icons.Rounded.DocumentScanner,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("选择支付截图")
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (isOcrProcessing) "正在离线识别…" else "支持 PNG / JPG / 网页长截图",
                style = MaterialTheme.typography.labelSmall,
                color = if (isOcrProcessing) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }

        CardDivider()

        // ---- 2. 一句话速记 & 状态栏磁贴 -----------------------------------
        QuickEntryHeader(
            index = "2",
            icon = Icons.Rounded.Bolt,
            title = "一句话速记 & 状态栏磁贴",
            subtitle = "「瑞幸咖啡 19.9 微信 #工作餐」一句话就是一笔账"
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "下拉通知栏 → 点右上角铅笔编辑 → 把「一笔速记」磁贴拖进快捷面板。" +
                "以后点一下磁贴就能直接输入，不必先打开 App。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(onClick = onOpenQuickRecord) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("打开一句话速记")
        }

        CardDivider()

        // ---- 3. DeepLink 自动化接口 ---------------------------------------
        QuickEntryHeader(
            index = "3",
            icon = Icons.Rounded.Link,
            title = "DeepLink 自动化接口",
            subtitle = "交给快捷指令 / 自动化脚本，一句话把账推给「一笔」"
        )
        Spacer(Modifier.height(8.dp))
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = DEEP_LINK_SAMPLE,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "参数：amount 金额 · merchant 商户 · channel 渠道(wechat/alipay/bank) · " +
                "text 一句话原文 · auto=true 免确认直接入账",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    clipboard.setText(AnnotatedString(DEEP_LINK_SAMPLE))
                    copied = true
                }
            ) {
                Icon(
                    imageVector = if (copied) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.ContentCopy
                    },
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (copied) "已复制" else "复制示例链接")
            }
            Spacer(Modifier.width(10.dp))
            Button(onClick = { onTestDeepLink(DEEP_LINK_SAMPLE) }) {
                Text("一键测试 DeepLink")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "示例链接里的金额与商户只是演示值，测试后可在明细里直接删除。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 序号 + 图标 + 标题的小标题行，让三步入口读起来像一条流程。 */
@Composable
private fun QuickEntryHeader(
    index: String,
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = index,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
        Spacer(Modifier.width(9.dp))
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(7.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 卡片内部的分段线，比 HorizontalDivider 更轻。 */
@Composable
private fun CardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 14.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}

// ---------------------------------------------------------------------------
// Floating confirm overlay
// ---------------------------------------------------------------------------

@Composable
private fun FloatingConfirmCard(
    overlayGranted: Boolean,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRequestPermission: () -> Unit,
    onPreview: () -> Unit
) {
    SettingsCard(
        title = "悬浮记账确认窗",
        subtitle = if (overlayGranted) {
            "权限已就绪，识别到支付时可在任意界面一键确认"
        } else {
            "需要「显示在其他应用上层」权限才能弹出确认窗"
        }
    ) {
        ToggleRow(
            title = "启用悬浮确认",
            subtitle = if (overlayGranted) {
                "支付通知被识别后先提示，不直接入账"
            } else {
                "未授权时该开关不会生效"
            },
            checked = enabled,
            enabled = overlayGranted,
            onCheckedChange = onEnabledChange
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onPreview, enabled = overlayGranted) {
                Icon(
                    imageVector = Icons.Rounded.PictureInPictureAlt,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("预览悬浮窗")
            }
            Spacer(Modifier.width(10.dp))
            if (!overlayGranted) {
                Button(onClick = onRequestPermission) { Text("去授权") }
            } else {
                Text(
                    text = "预览不会写入任何账单",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Permission row / toggle row
// ---------------------------------------------------------------------------

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    onAction: () -> Unit,
    actionLabel: String? = null
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (granted) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.ErrorOutline
                    },
                    contentDescription = null,
                    tint = if (granted) IncomeGreen else ExpenseRed,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(Modifier.width(3.dp))
                Text(
                    text = if (granted) "已开启" else "未开启",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (granted) IncomeGreen else ExpenseRed
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (granted) {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            },
            modifier = Modifier.clickable { onAction() }
        ) {
            Text(
                text = actionLabel ?: if (granted) "去设置" else "一键前往开启",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (granted) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

// ---------------------------------------------------------------------------
// 后台防杀保活中心（v1.4.4）
// ---------------------------------------------------------------------------

/**
 * 后台防杀保活中心。
 *
 * 三件事合起来解决「自动记账被系统静默杀死」：
 *  1. 实时看住通知监听服务在不在线 —— 最隐蔽的故障不是没授权，而是「授权还在、服务已被回收」；
 *  2. 立起一条静默常驻通知，把进程优先级抬到不容易被回收的档位；
 *  3. 把厂商自启动入口和三条 ROM 操作贴士摆在同一个卡片里，用户不用再自己猜。
 */
@Composable
private fun KeepAliveCenterCard(
    notificationEnabled: Boolean,
    listenerConnected: Boolean,
    keepAliveEnabled: Boolean,
    onToggleKeepAlive: (Boolean) -> Unit,
    onRebindListener: () -> Unit,
    onOpenAutoStart: () -> Unit
) {
    val statusText = when {
        !notificationEnabled -> "未授权"
        listenerConnected -> "在线守护中"
        else -> "已授权但被系统断开"
    }
    val statusTint = when {
        !notificationEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
        listenerConnected -> IncomeGreen
        else -> WarmAccent
    }
    val statusHint = when {
        !notificationEnabled -> "先在「权限状态中心」授予通知使用权，自动记账才收得到支付通知"
        listenerConnected -> "服务在线，支付通知会被实时解析入账"
        else -> "权限还在但服务已被系统回收，点下方「一键重连」把它拉回来"
    }

    SettingsCard(
        title = "后台防杀保活中心",
        subtitle = "两把锁一起上：常驻通知抬优先级 + 厂商自启动放行"
    ) {
        // ---- 1. 通知监听实时连接状态 --------------------------------------
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Notifications,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "通知监听连接状态",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = statusHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(8.dp))
            StatusBadge(text = statusText, tint = statusTint)
        }

        if (notificationEnabled && !listenerConnected) {
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(onClick = onRebindListener) {
                Icon(
                    imageVector = Icons.Rounded.Restore,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("一键重连")
            }
        }

        CardDivider()

        // ---- 2. 前台保活通知开关 ------------------------------------------
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "前台保活通知",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "在通知栏常驻静默守护通知，显著降低小米/华为/OPPO/vivo 杀后台概率",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = keepAliveEnabled,
                onCheckedChange = onToggleKeepAlive
            )
        }

        Spacer(Modifier.height(10.dp))

        // ---- 3. 厂商自启动 ------------------------------------------------
        FilledTonalButton(onClick = onOpenAutoStart) {
            Icon(
                imageVector = Icons.Rounded.BatterySaver,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text("开启厂商自启动")
        }

        CardDivider()

        // ---- 4. 三步防杀贴士 ----------------------------------------------
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(
                    text = "3 步国产手机防杀贴士",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                KeepAliveTip(text = "① 开启上方「前台保活通知」")
                KeepAliveTip(text = "② 电池优化设为「无限制」+ 允许「自启动」")
                KeepAliveTip(text = "③ 在多任务界面下拉/长按锁定「一笔」")
            }
        }
    }
}

/** 状态徽标：底色是状态色的 12% 淡染，文字用状态色本身，避免大面积高饱和。 */
@Composable
private fun StatusBadge(text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

/** 贴士行：紧凑一行，行距靠 vertical padding 拉开，不额外加图标。 */
@Composable
private fun KeepAliveTip(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 2.dp)
    )
}

// ---------------------------------------------------------------------------
// Dedup + monthly budget
// ---------------------------------------------------------------------------

@Composable
private fun DedupAndBudgetCard(
    settings: AppSettings,
    onSettingsChange: ((AppSettings) -> AppSettings) -> Unit
) {
    val dedupOptions = listOf(30, 60, 90, 120, 180)
    var budgetText by remember(settings.monthlyBudgetCents) {
        mutableStateOf(formatCents(settings.monthlyBudgetCents))
    }

    SettingsCard(
        title = "去重与预算",
        subtitle = "同一笔支付在窗口内只入账一次"
    ) {
        Text(
            text = "去重时间窗口",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dedupOptions.forEach { seconds ->
                SelectableChip(
                    text = "${seconds}s",
                    selected = settings.dedupWindowSeconds == seconds,
                    onClick = { onSettingsChange { it.copy(dedupWindowSeconds = seconds) } }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "当前：${settings.dedupWindowSeconds} 秒内的相同金额 + 相同商户事件会被丢弃",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))

        Text(
            text = "月度预算（元）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = budgetText,
                onValueChange = { input ->
                    budgetText = input.filter { it.isDigit() || it == '.' }.take(10)
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = {
                    val yuan = budgetText.replace(",", "").toDoubleOrNull() ?: 0.0
                    val cents = (yuan * 100.0).roundToLong().coerceAtLeast(0L)
                    onSettingsChange { it.copy(monthlyBudgetCents = cents) }
                }
            ) {
                Text("保存")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Notification / SMS simulator
// ---------------------------------------------------------------------------

@Composable
private fun SimulatorCard(
    simulation: ParseSimulationResult?,
    isSimulating: Boolean,
    onSimulateParse: (RawPaymentEvent) -> Unit,
    onCommitEvent: (RawPaymentEvent) -> Unit,
    onClearSimulation: () -> Unit
) {
    val samples = remember { SampleNotifications.samples }
    var selectedIndex by remember { mutableIntStateOf(-1) }
    var customText by remember { mutableStateOf("") }
    var useCustom by remember { mutableStateOf(false) }

    val activeEvent: RawPaymentEvent? = when {
        useCustom && customText.isNotBlank() -> RawPaymentEvent(
            source = CaptureSource.SIMULATOR,
            packageName = null,
            sender = null,
            title = "模拟通知",
            content = customText,
            timestamp = System.currentTimeMillis()
        )

        !useCustom && selectedIndex in samples.indices -> samples[selectedIndex].event
        else -> null
    }

    SettingsCard(
        title = "通知 / 短信模拟器",
        subtitle = "不装微信也能验证完整解析链路"
    ) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(samples) { sample ->
                val index = samples.indexOf(sample)
                SelectableChip(
                    text = sample.label,
                    selected = !useCustom && index == selectedIndex,
                    onClick = {
                        useCustom = false
                        selectedIndex = index
                        customText = sample.event.content
                    }
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        OutlinedTextField(
            value = customText,
            onValueChange = {
                customText = it
                useCustom = true
            },
            label = { Text("自定义通知 / 短信文本") },
            placeholder = { Text("粘贴一条支付通知或银行短信原文") },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(10.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { activeEvent?.let(onSimulateParse) },
                enabled = activeEvent != null && !isSimulating
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text("预览解析")
            }
            Spacer(Modifier.width(10.dp))
            Button(
                onClick = { activeEvent?.let(onCommitEvent) },
                enabled = activeEvent != null && !isSimulating
            ) {
                Text("模拟自动入账")
            }
        }

        if (simulation != null) {
            Spacer(Modifier.height(12.dp))
            SimulationResultCard(result = simulation, onClear = onClearSimulation)
        }
    }
}

@Composable
private fun SimulationResultCard(result: ParseSimulationResult, onClear: () -> Unit) {
    val bill = result.parsedBill
    val matched = result.matched && bill != null
    val tint = if (matched) IncomeGreen else ExpenseRed

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = tint.copy(alpha = 0.08f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (matched) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (matched) "解析成功，可入账" else "已被过滤",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = tint,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onClear) {
                    Text("清除", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (!matched) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = result.filteredReason ?: "未匹配到任何解析器",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (bill != null) {
                Spacer(Modifier.height(6.dp))
                DetailRow(label = "金额", value = "¥" + formatCents(bill.amountCents))
                DetailRow(
                    label = "方向",
                    value = when (bill.type) {
                        com.autoledger.app.model.TransactionType.EXPENSE -> "支出"
                        com.autoledger.app.model.TransactionType.INCOME -> "收入"
                        com.autoledger.app.model.TransactionType.TRANSFER -> "转账"
                    }
                )
                DetailRow(label = "商户 / 对方", value = bill.merchant)
                DetailRow(label = "渠道", value = bill.channel.displayName)
                DetailRow(label = "账户", value = bill.accountName)
                if (bill.cardLast4 != null) {
                    DetailRow(label = "卡号后四位", value = bill.cardLast4)
                }
                if (bill.balanceCents != null) {
                    DetailRow(label = "余额", value = "¥" + formatCents(bill.balanceCents))
                }
                DetailRow(label = "置信度", value = "${(bill.confidence * 100f).roundToLong()}%")
                DetailRow(
                    label = "匹配分类",
                    value = result.matchedCategoryName ?: "未匹配（可新增规则）"
                )
                DetailRow(
                    label = "命中规则",
                    value = result.matchedRuleDescription ?: "无（使用默认分类）"
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Import / export / backup
// ---------------------------------------------------------------------------

@Composable
private fun DataTransferCard(
    transactionCount: Int,
    importStatus: String?,
    importFailed: Boolean,
    onBuildCsv: () -> String,
    onPickCsv: () -> Unit,
    onExportBackupJson: ((String) -> Unit) -> Unit,
    onPickJsonRestore: () -> Unit
) {
    val context = LocalContext.current

    SettingsCard(
        title = "数据导入与备份恢复",
        subtitle = "当前共 $transactionCount 笔账单 · 全部离线处理"
    ) {
        ActionRow(
            icon = Icons.Rounded.UploadFile,
            title = "导入微信 / 支付宝官方账单 (CSV)",
            subtitle = "自动识别 UTF-8 与 GBK 编码，重复账单会被跳过",
            actionLabel = "选择文件",
            onAction = onPickCsv
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 10.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        ActionRow(
            icon = Icons.Rounded.Download,
            title = "导出 CSV 账单",
            subtitle = "可直接在 Excel / 表格 App 里打开",
            actionLabel = "导出",
            enabled = transactionCount > 0,
            onAction = {
                val csv = onBuildCsv()
                shareText(
                    context = context,
                    mimeType = "text/csv",
                    subject = "一笔 CSV 账单",
                    body = csv
                )
            }
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 10.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        ActionRow(
            icon = Icons.Rounded.Backup,
            title = "导出全量 JSON 备份",
            subtitle = "账单、账户、分类、规则与设置一次性打包",
            actionLabel = "备份",
            onAction = {
                onExportBackupJson { json ->
                    shareText(
                        context = context,
                        mimeType = "application/json",
                        subject = "一笔全量备份",
                        body = json
                    )
                }
            }
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 10.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        ActionRow(
            icon = Icons.Rounded.Restore,
            title = "从 JSON 备份恢复",
            subtitle = "读取本地备份文件并写回当前数据库",
            actionLabel = "选择备份",
            onAction = onPickJsonRestore
        )

        if (importStatus != null) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = (if (importFailed) ExpenseRed else IncomeGreen).copy(alpha = 0.10f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (importFailed) {
                            Icons.Rounded.ErrorOutline
                        } else {
                            Icons.Rounded.CheckCircle
                        },
                        contentDescription = null,
                        tint = if (importFailed) ExpenseRed else IncomeGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = importStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (importFailed) ExpenseRed else IncomeGreen
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
    enabled: Boolean = true
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (enabled) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
            },
            modifier = Modifier.clickable(enabled = enabled) { onAction() }
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// File helpers
// ---------------------------------------------------------------------------

/** Reads a user-picked document into memory; `null` when the provider refuses. */
private fun readDocumentBytes(context: Context, uri: Uri): ByteArray? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
}.getOrNull()

/**
 * Decodes official bill bytes as UTF-8, retrying as GBK when the UTF-8 pass produced replacement
 * characters (U+FFFD) — that is exactly what a GBK-encoded WeChat / Alipay export looks like.
 */
private fun decodeWithGbkFallback(bytes: ByteArray): String {
    var payload = bytes
    if (payload.size >= 3 &&
        payload[0] == 0xEF.toByte() &&
        payload[1] == 0xBB.toByte() &&
        payload[2] == 0xBF.toByte()
    ) {
        payload = payload.copyOfRange(3, payload.size)
    }
    val utf8 = String(payload, Charsets.UTF_8)
    if (utf8.indexOf('\uFFFD') >= 0) {
        val gbk = runCatching { String(payload, Charset.forName("GBK")) }.getOrNull()
        if (gbk != null && gbk.indexOf('\uFFFD') < 0) return gbk
        if (gbk != null) return gbk
    }
    return utf8
}

/** Opens the system share sheet with [body] as plain text (CSV / JSON payloads). */
private fun shareText(context: Context, mimeType: String, subject: String, body: String) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, body)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, subject))
    }
}
