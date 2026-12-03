package com.autoledger.app.capture

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.autoledger.app.R
import com.autoledger.app.model.Transaction
import com.autoledger.app.model.TransactionType
import java.util.Locale

/**
 * Owns the "自动记账通知" channel and renders the one-shot confirmation the user sees after a
 * transaction was captured automatically.
 *
 * Everything here is best-effort: a missing POST_NOTIFICATIONS grant (Android 13+) or a disabled
 * notification channel must never break the capture pipeline, so every call degrades to a no-op
 * instead of throwing.
 */
class NotificationHelper(context: Context) {

    private val appContext: Context = context.applicationContext
    private val manager: NotificationManagerCompat = NotificationManagerCompat.from(appContext)

    init {
        ensureChannel()
    }

    /**
     * Creates [CHANNEL_ID], or refreshes its name/description when an older install still carries
     * the pre-rebrand text. Safe to call from any thread.
     */
    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val systemManager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val existing = systemManager.getNotificationChannel(CHANNEL_ID)
        if (existing != null &&
            existing.name == CHANNEL_NAME &&
            existing.description == CHANNEL_DESCRIPTION
        ) {
            return
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = CHANNEL_DESCRIPTION
            setShowBadge(true)
            enableVibration(true)
        }
        // Re-creating an existing id only updates the user-visible name/description; an importance
        // the user changed in system settings is preserved by the framework.
        systemManager.createNotificationChannel(channel)
    }

    /** True when the app is both allowed to post notifications and holds the runtime permission. */
    fun canNotify(): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * Shows "已自动记账：餐饮美食 -¥35.80" with merchant / channel / account detail underneath.
     *
     * @return true when the notification was handed to the system, false when suppressed.
     */
    fun notifyTransactionRecorded(tx: Transaction): Boolean {
        if (!canNotify()) return false
        ensureChannel()

        val categoryLabel = tx.categoryName.ifBlank { DEFAULT_CATEGORY_LABEL }
        val amountLabel = formatSignedAmount(tx.amountCents, tx.type)
        val title = "$BRAND · 已自动记账：$categoryLabel $amountLabel"

        val details = buildString {
            append(tx.merchant.ifBlank { "未知商户" })
            append(" · ")
            append(tx.channel.displayName)
            if (tx.accountName.isNotBlank()) {
                append(" · ")
                append(tx.accountName)
            }
            if (!tx.cardLast4.isNullOrBlank()) {
                append("（尾号")
                append(tx.cardLast4)
                append("）")
            }
            if (!tx.isConfirmed) {
                append(" · 待确认")
            }
        }

        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(details)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$title\n$details"))
            .setColor(tx.categoryColorHex.toInt())
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setWhen(if (tx.timestamp > 0L) tx.timestamp else System.currentTimeMillis())

        contentIntent(tx.id)?.let(builder::setContentIntent)

        return runCatching {
            manager.notify(notificationId(tx.id), builder.build())
            true
        }.getOrDefault(false)
    }

    /** Drops the notification that belongs to [transactionId], if any. */
    fun cancelTransactionRecorded(transactionId: Long) {
        runCatching { manager.cancel(notificationId(transactionId)) }
    }

    /**
     * Tapping the notification just brings the app to the front; the ledger screen reads the id from
     * its own state, so no screen class is referenced from this layer.
     */
    private fun contentIntent(transactionId: Long): PendingIntent? {
        val launch = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?: return null
        launch.flags = launch.flags or
            Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP
        launch.putExtra(EXTRA_TRANSACTION_ID, transactionId)
        return runCatching {
            PendingIntent.getActivity(
                appContext,
                REQUEST_CODE,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()
    }

    private fun notificationId(transactionId: Long): Int {
        // Keep the id stable per row while staying inside the positive int space.
        val base = if (transactionId > 0L) transactionId else System.currentTimeMillis()
        return NOTIFICATION_ID_BASE + (base % NOTIFICATION_ID_RANGE).toInt()
    }

    companion object {
        /** Brand string used in every user-visible notification surface. */
        const val BRAND = "一笔"

        const val CHANNEL_ID = "autoledger_record_channel"
        const val CHANNEL_NAME = "$BRAND · 自动记账通知"
        const val CHANNEL_DESCRIPTION = "$BRAND 自动记账成功后的本地提醒，仅在本机展示"

        /** Extra key carrying the freshly recorded transaction id into the app. */
        const val EXTRA_TRANSACTION_ID = "com.autoledger.app.extra.TRANSACTION_ID"

        private const val DEFAULT_CATEGORY_LABEL = "未分类"
        private const val NOTIFICATION_ID_BASE = 1000
        private const val NOTIFICATION_ID_RANGE = 90_000L
        private const val REQUEST_CODE = 0

        /** `1234567` cents -> `-¥12,345.67`. */
        fun formatSignedAmount(amountCents: Long, type: TransactionType): String {
            val abs = if (amountCents < 0L) -amountCents else amountCents
            val body = "¥" + groupThousands(abs / 100L) +
                String.format(Locale.US, ".%02d", abs % 100L)
            val sign = when (type) {
                TransactionType.EXPENSE -> "-"
                TransactionType.INCOME -> "+"
                TransactionType.TRANSFER -> ""
            }
            return sign + body
        }

        private fun groupThousands(value: Long): String {
            val digits = value.toString()
            if (digits.length <= 3) return digits
            val builder = StringBuilder(digits.length + digits.length / 3)
            digits.forEachIndexed { index, char ->
                if (index > 0 && (digits.length - index) % 3 == 0) builder.append(',')
                builder.append(char)
            }
            return builder.toString()
        }
    }
}
