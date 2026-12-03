package com.autoledger.app.capture

import android.app.Notification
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

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Rows are written on post and never retracted, so there is nothing to do here.
    }

    override fun onDestroy() {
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
