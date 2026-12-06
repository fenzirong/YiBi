package com.autoledger.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.app.ui.theme.IncomeGreen
import com.autoledger.app.ui.theme.WarmAccent
import com.autoledger.app.update.ReleaseInfo
import com.autoledger.app.update.UpdateState
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 应用内自动更新弹窗。
 *
 * 只在「有新版本 / 正在下载 / 下载完成待安装」三种状态下出现：
 * [UpdateState.Idle]、[UpdateState.Checking]、[UpdateState.UpToDate]、[UpdateState.Error]
 * 一律不渲染 —— 更新失败只用设置页的状态文案提示，不打断用户记账。
 *
 * @param updateState 更新状态机（由 MainViewModel 驱动）
 * @param onDownloadAndInstall 点「立即更新」：下载 APK 并交给系统安装器
 * @param onInstallReady 点「立即安装」：安装已经下载好的 APK 路径
 * @param onOpenBrowser 点「浏览器下载」：用浏览器打开下载 / 发布页
 * @param onDismiss 点「稍后再说」
 */
@Composable
fun UpdateDialog(
    updateState: UpdateState,
    onDownloadAndInstall: (ReleaseInfo) -> Unit,
    onInstallReady: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val release: ReleaseInfo
    val progressFraction: Float
    val readyApkPath: String?
    when (val state = updateState) {
        is UpdateState.Available -> {
            release = state.release
            progressFraction = 0f
            readyApkPath = null
        }

        is UpdateState.Downloading -> {
            release = state.release
            progressFraction = normalizeProgress(state.progress.toFloat())
            readyApkPath = null
        }

        is UpdateState.ReadyToInstall -> {
            release = state.release
            progressFraction = 1f
            readyApkPath = state.apkPath
        }

        else -> return
    }

    val downloading = updateState is UpdateState.Downloading
    val versionLabel = release.tagName.ifBlank { "v" + release.versionName }
    val sizeLabel = formatApkSize(release.apkSizeBytes)
    val browserUrl = release.apkDownloadUrl?.takeIf { it.isNotBlank() } ?: release.htmlUrl
    val percent = (progressFraction * 100f).roundToInt().coerceIn(0, 100)
    val primaryLabel = when {
        readyApkPath != null -> "立即安装"
        downloading -> "正在下载 $percent%"
        else -> "立即更新"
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
                // ---- 标题 + 版本 / 体积徽章 ------------------------------------
                Text(
                    text = "发现新版本",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                        )
                    ) {
                        Text(
                            text = versionLabel,
                            style = MaterialTheme.typography.labelSmall
                                .copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                    ) {
                        Text(
                            text = "APK · $sizeLabel",
                            style = MaterialTheme.typography.labelSmall
                                .copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                if (release.title.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = release.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Spacer(Modifier.height(10.dp))

                // ---- 更新说明（可滚动） ----------------------------------------
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 190.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text(
                            text = "更新内容",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = release.notes.ifBlank { "本次更新没有附加说明。" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // ---- 下载进度 -------------------------------------------------
                if (downloading || readyApkPath != null) {
                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                        color = if (readyApkPath != null) IncomeGreen else WarmAccent,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (downloading) {
                            "正在下载安装包… $percent%"
                        } else {
                            "安装包已下载完成，点「立即安装」继续"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(16.dp))

                // ---- 操作 -----------------------------------------------------
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("稍后再说") }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = { onOpenBrowser(browserUrl) },
                        enabled = browserUrl.isNotBlank()
                    ) {
                        Text("浏览器下载")
                    }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = {
                            if (readyApkPath != null) {
                                onInstallReady(readyApkPath)
                            } else {
                                onDownloadAndInstall(release)
                            }
                        },
                        enabled = !downloading,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(primaryLabel)
                    }
                }
            }
        }
    }
}

/** 进度值既可能是 `0f..1f`，也可能来自 `0..100` 的百分比，统一归一到 `0f..1f`。 */
private fun normalizeProgress(raw: Float): Float {
    if (raw.isNaN()) return 0f
    val fraction = if (raw > 1f) raw / 100f else raw
    return fraction.coerceIn(0f, 1f)
}

/** `12582912` -> `"12.0 MB"`；体积未知时给一句人话。 */
private fun formatApkSize(bytes: Long): String {
    if (bytes <= 0L) return "大小未知"
    val megaBytes = bytes / (1024.0 * 1024.0)
    return if (megaBytes >= 1.0) {
        String.format(Locale.US, "%.1f MB", megaBytes)
    } else {
        String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    }
}
