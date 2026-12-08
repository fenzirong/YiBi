package com.autoledger.app.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.autoledger.app.AutoLedgerApp
import com.autoledger.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Restores the keep-alive layer after a reboot or an in-place app upgrade.
 *
 * Both events leave the app cold: the foreground service is gone, and the notification listener has
 * not been re-bound yet. The receiver therefore re-applies the persisted switch and asks the system
 * to re-bind the listener, so a user who never opens the app again still gets auto-bookkeeping.
 *
 * The settings read is asynchronous (DataStore), which is why the receiver hops onto an IO coroutine
 * through goAsync instead of blocking the main thread past the 10-second broadcast budget.
 */
class BootAndKeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val appContext = context.applicationContext
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                runCatching { restore(appContext) }
            } finally {
                // Always hand the broadcast back, otherwise the process stays alive for ~10s and the
                // system counts it as a stalled receiver.
                runCatching { pendingResult.finish() }
            }
        }
    }

    /**
     * Re-applies the keep-alive preference and re-binds the listener.
     *
     * The container is preferred over a fresh SettingsStore because the Application's onCreate has
     * already run by the time a boot broadcast is delivered. The local fallback covers the rare
     * direct-boot case where the Application instance is not published yet.
     */
    private suspend fun restore(context: Context) {
        val store = AutoLedgerApp.instance?.containerOrNull()?.settingsStore
            ?: SettingsStore(context)
        val settings = store.settingsFlow.first()

        if (settings.keepAliveForegroundEnabled) {
            KeepAliveForegroundService.start(context)
        }

        if (PermissionHelper.isNotificationListenerEnabled(context)) {
            PaymentNotificationListenerService.requestRebindService(context)
        }
    }
}
