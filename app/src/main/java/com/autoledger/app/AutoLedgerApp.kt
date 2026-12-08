package com.autoledger.app

import android.app.Application
import com.autoledger.app.capture.KeepAliveForegroundService
import com.autoledger.app.capture.PaymentNotificationListenerService
import com.autoledger.app.capture.PermissionHelper
import com.autoledger.app.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Process entry point.
 *
 * Owns the single [AppContainer] and seeds the built-in categories off the main thread. Screens read
 * the graph from their own `application` reference; capture components (notification listener, SMS
 * receiver, accessibility service) go through [instance], which stays null-safe because a cold-start
 * broadcast can arrive before `onCreate` finishes.
 */
class AutoLedgerApp : Application() {

    lateinit var container: AppContainer
        private set

    /** Process-scoped scope for work that must outlive any screen (seeding, channel setup). */
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var containerReady: Boolean = false

    override fun onCreate() {
        super.onCreate()
        instance = this

        container = AppContainer(this)
        containerReady = true

        applicationScope.launch {
            runCatching { container.repository.ensureSeeded() }
            // 冷启动补记：上次打开之后跨过的周期账单（房租、会员费、还贷）在这里落库。
            // 失败只吞掉异常，不影响任何界面；下一次启动会再补。
            runCatching { container.recurringScheduler.processDueTemplates() }
            // Channels are also created lazily by NotificationHelper; doing it here means the user
            // sees "一笔 · 自动记账通知" in system settings right after the first launch.
            runCatching { container.notificationHelper.ensureChannel() }
            // v1.4.4 保活：用户开了「后台防杀」就把前台服务重新挂上，并顺手把被 ROM 解绑的监听器
            // 重新要回来。两步都是幂等的：服务已在跑时 startForegroundService 只是重复投递一次
            // 通知，监听器已连着时 requestRebind 由系统直接忽略。
            runCatching { restoreKeepAlive() }
        }
    }

    /**
     * Re-applies the persisted keep-alive state on every process start.
     *
     * Deliberately silent on failure: a denied foreground start (Android 12+ background restriction) or
     * a refused rebind must never turn a normal cold start into a crash. The settings switch stays the
     * source of truth, and the next foreground start retries.
     */
    private suspend fun restoreKeepAlive() {
        val settings = container.settingsStore.settingsFlow.first()
        if (settings.keepAliveForegroundEnabled) {
            KeepAliveForegroundService.start(this)
        }
        if (PermissionHelper.isNotificationListenerEnabled(this) &&
            !PaymentNotificationListenerService.isConnected
        ) {
            PaymentNotificationListenerService.requestRebindService(this)
        }
    }

    /** The container, or null during the brief window before [onCreate] finished. */
    fun containerOrNull(): AppContainer? = if (containerReady) container else null

    companion object {
        /** Set in [onCreate]; capture channels read this instead of holding a Context. */
        @Volatile
        var instance: AutoLedgerApp? = null
            private set
    }
}
