package com.autoledger.app

import android.app.Application
import com.autoledger.app.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
