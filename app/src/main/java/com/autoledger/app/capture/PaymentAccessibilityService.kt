package com.autoledger.app.capture

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.autoledger.app.AutoLedgerApp
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.RawPaymentEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Capture channel 3 — the optional, last-resort fallback.
 *
 * Only WeChat / Alipay windows are inspected (the manifest already restricts the package list), and
 * nothing happens unless the user turned `accessibilityFallbackEnabled` on. The service looks for a
 * payment-success screen, snapshots the visible text and hands it to the coordinator exactly like a
 * notification would.
 */
class PaymentAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Guards against the same success screen firing dozens of content-change events. */
    private val lastHandledAt = AtomicLong(0L)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val incoming = event ?: return
        when (incoming.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> Unit
            else -> return
        }

        val packageName = incoming.packageName?.toString() ?: return
        val isWeChat = packageName in PaymentPackages.WECHAT
        val isAlipay = packageName in PaymentPackages.ALIPAY
        if (!isWeChat && !isAlipay) return

        val now = System.currentTimeMillis()
        if (now - lastHandledAt.get() < COOLDOWN_MS) return

        // Node reads happen here, on the callback thread, and are bounded hard: this runs on the
        // main thread, so it has to stay cheap.
        val snapshot = readWindowText()
        if (snapshot.isEmpty()) return
        if (SUCCESS_MARKERS.none { marker -> snapshot.contains(marker) }) return

        val container = AutoLedgerApp.instance?.containerOrNull() ?: return
        val handler = container.autoRecordHandler
        val repository = container.repository

        // Claim the slot before dispatching so a burst of content-change events cannot enqueue twice.
        lastHandledAt.set(now)

        scope.launch {
            val settings = runCatching { repository.observeSettings().first() }.getOrNull()
                ?: return@launch
            if (!settings.accessibilityFallbackEnabled || !settings.autoRecordEnabled) return@launch

            val rawEvent = RawPaymentEvent(
                source = CaptureSource.ACCESSIBILITY,
                packageName = packageName,
                sender = null,
                title = if (isWeChat) "微信" else "支付宝",
                content = snapshot,
                timestamp = now
            )
            runCatching { handler.handleRawEvent(rawEvent) }
        }
    }

    override fun onInterrupt() {
        // Nothing to interrupt: every callback is short and self-contained.
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Depth- and length-bounded dump of the active window's visible text. */
    private fun readWindowText(): String {
        val root = rootInActiveWindow ?: return ""
        val builder = StringBuilder()
        collectText(root, builder, depth = 0)
        return builder.toString().trim()
    }

    private fun collectText(node: AccessibilityNodeInfo?, builder: StringBuilder, depth: Int) {
        if (node == null || depth > MAX_DEPTH || builder.length >= MAX_CHARS) return

        val text = node.text?.toString()?.trim().orEmpty()
        if (text.isNotEmpty() && builder.length + text.length < MAX_CHARS) {
            builder.append(text).append('\n')
        }
        val description = node.contentDescription?.toString()?.trim().orEmpty()
        if (description.isNotEmpty() && description != text &&
            builder.length + description.length < MAX_CHARS
        ) {
            builder.append(description).append('\n')
        }

        for (index in 0 until node.childCount) {
            if (builder.length >= MAX_CHARS) return
            collectText(node.getChild(index), builder, depth + 1)
        }
    }

    private companion object {
        const val COOLDOWN_MS = 5_000L
        const val MAX_DEPTH = 8
        const val MAX_CHARS = 2_000

        val SUCCESS_MARKERS = listOf(
            "支付成功",
            "付款成功",
            "转账成功",
            "收款成功"
        )
    }
}
