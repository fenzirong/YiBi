package com.autoledger.app.capture

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.autoledger.app.AutoLedgerApp
import com.autoledger.app.model.CaptureSource
import com.autoledger.app.model.RawPaymentEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Capture channel 1: reads payment notifications posted by WeChat, Alipay, UnionPay, the bank apps
 * and the big merchant apps.
 *
 * Two guard rails keep this cheap on battery:
 *  - only allow-listed packages are inspected ([PaymentPackages]);
 *  - all parsing / persistence happens off the main thread in an IO scope, and the callback itself
 *    never blocks.
 */
class PaymentNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val posted = sbn ?: return
        val packageName = posted.packageName ?: return
        if (packageName == this.packageName) return
        if (!PaymentPackages.isWatched(packageName)) return

        val notification = posted.notification ?: return
        // Group summaries repeat their child rows — handling both would double count.
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras: Bundle = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val content = extractContent(extras)
        if (title.isEmpty() && content.isEmpty()) return

        val timestamp = if (posted.postTime > 0L) posted.postTime else System.currentTimeMillis()
        val event = RawPaymentEvent(
            source = CaptureSource.NOTIFICATION,
            packageName = packageName,
            sender = null,
            title = title,
            content = content,
            timestamp = timestamp
        )

        val handler = AutoLedgerApp.instance?.containerOrNull()?.autoRecordHandler ?: return
        scope.launch {
            runCatching { handler.handleRawEvent(event) }
        }
    }

    /**
     * The platform really bound us, which is the only moment payment notifications start flowing.
     *
     * "Granted in settings" and "actually connected" are two different things on OEM ROMs: the
     * listener stays listed as authorised while a background-cleaner already tore the binding down,
     * so the UI tracks this flag instead of the permission alone.
     */
    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnectedFlow.value = true
    }

    /**
     * The binding is gone (ROM cleaner, low-memory kill, user revoked access).
     *
     * Flipping the flag lets the keep-alive UI offer a one-tap reconnect, and asking the framework
     * to rebind is the cheapest recovery: on most builds the system re-establishes the connection
     * within a second without the user touching any system screen.
     */
    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _isConnectedFlow.value = false
        requestRebindService(applicationContext)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Rows are written on post and never retracted, so there is nothing to do here.
    }

    override fun onDestroy() {
        _isConnectedFlow.value = false
        scope.cancel()
        super.onDestroy()
    }

    /**
     * Joins every text slot the platform may use.
     *
     * Aggregated notifications ("[3条] 瑞幸咖啡 …") keep the individual rows in
     * [Notification.EXTRA_TEXT_LINES] while [Notification.EXTRA_TEXT] only carries the summary, so
     * both are collected — de-duplicated and newline separated — and the parser picks the row it
     * understands.
     */
    private fun extractContent(extras: Bundle): String {
        val parts = LinkedHashSet<String>()

        fun add(raw: CharSequence?) {
            val text = raw?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) parts.add(text)
        }

        add(extras.getCharSequence(Notification.EXTRA_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(it) }

        return parts.joinToString(separator = "\n")
    }

    companion object {

        /**
         * Live binding state of this listener, exposed as a hot flow.
         *
         * Written only from the service callbacks (main thread), read from the UI and the keep-alive
         * helpers on any thread, which is exactly what [MutableStateFlow] is for.
         */
        private val _isConnectedFlow = MutableStateFlow(false)

        /** Read-only stream of [isConnected] for the 保活中心 to collect. */
        val isConnectedFlow: StateFlow<Boolean> = _isConnectedFlow.asStateFlow()

        /** Synchronous snapshot for one-shot checks (startup, receiver, diagnostics). */
        val isConnected: Boolean get() = _isConnectedFlow.value

        /** Component name of this listener, resolved against the application context. */
        private fun componentName(context: Context): ComponentName =
            ComponentName(context.applicationContext, PaymentNotificationListenerService::class.java)

        /**
         * Asks the framework to re-bind the listener right now.
         *
         * Available since API 24 and the only supported nudge: the system decides whether to honour
         * it, so a denied or ignored request is a no-op rather than an error.
         */
        fun requestRebindService(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                NotificationListenerService.requestRebind(componentName(appContext))
            }
        }

        /**
         * Disables then immediately re-enables the listener component without killing the process.
         *
         * This is the standard auto-bookkeeping trick for OEM ROMs: `requestRebind` alone is ignored
         * once the system considers the component stale, while a `DONT_KILL_APP` disable/enable pair
         * makes the notification manager treat it as a brand-new listener and re-bind it — without
         * dropping the user's granted access, because the grant lives on the package, not the
         * component state.
         */
        fun toggleAndRebind(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                val component = componentName(appContext)
                val packageManager = appContext.packageManager
                packageManager.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
                packageManager.setComponentEnabledSetting(
                    component,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
            }
            // Always follow up with an explicit rebind: on fast toggle the framework may coalesce
            // the two state changes and never schedule a binding of its own.
            requestRebindService(appContext)
        }
    }
}

/**
 * Allow-list of packages worth waking the app up for.
 *
 * Lives next to the notification listener because that is the only channel filtering by package;
 * [AutoRecordCoordinator] re-uses the same sets to map a package onto a settings toggle.
 */
internal object PaymentPackages {

    /** WeChat. */
    val WECHAT: Set<String> = setOf("com.tencent.mm")

    /** Alipay (mainland + HK wallet). */
    val ALIPAY: Set<String> = setOf(
        "com.eg.android.AlipayGphone",
        "com.eg.android.AlipayGphoneAlipay",
        "hk.alipay.wallet"
    )

    /** UnionPay QuickPass / 云闪付. */
    val UNIONPAY: Set<String> = setOf(
        "com.unionpay",
        "com.unionpay.mobilepay",
        "com.unionpay.cloudpay"
    )

    /** Merchant-app receipts: Meituan, JD, Douyin. */
    val ECOMMERCE: Set<String> = setOf(
        "com.sankuai.meituan",
        "com.jingdong.app.mall",
        "com.ss.android.ugc.aweme"
    )

    /** Mobile banking apps: ICBC, CCB, CMB, ABC, BOC, BOCOM, PSBC, CGB, PingAn, CMBC, CIB, CITIC, SPDB. */
    val BANK_APPS: Set<String> = setOf(
        "com.icbc",
        "com.chinamworld.main",
        "cmb.pb",
        "com.android.bankabc",
        "com.chinamworld.bocmbci",
        "com.bankcomm.Bankcomm",
        "com.yitong.mbank.psbc",
        "com.cgbchina.android.app",
        "com.pingan.paces.ccms",
        "com.cmbc.cc.mbank",
        "com.cib.xyk",
        "com.ecitic.bank.mobile",
        "com.spdbccc.app"
    )

    /** Everything the listener is willing to inspect. */
    val ALL: Set<String> = WECHAT + ALIPAY + UNIONPAY + ECOMMERCE + BANK_APPS

    fun isWatched(packageName: String): Boolean = packageName in ALL

    /** Display label for diagnostics and the in-app capture log. */
    fun labelOf(packageName: String): String = when (packageName) {
        in WECHAT -> "微信"
        in ALIPAY -> "支付宝"
        in UNIONPAY -> "云闪付"
        in ECOMMERCE -> "商户应用"
        in BANK_APPS -> "手机银行"
        else -> packageName
    }
}
