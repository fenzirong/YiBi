package com.autoledger.app.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.autoledger.app.MainActivity
import com.autoledger.app.R

/**
 * 后台防杀保活：一条常驻前台服务，只为了让通知监听器不被国产 ROM 顺手回收。
 *
 * 国产 ROM（小米 / 华为 / OPPO / vivo / 荣耀）在应用退到后台几分钟后就会把「没有前台服务」的进程
 * 判成可回收，通知监听器随之被解绑 —— 权限列表里仍显示已授权，但支付通知一条都收不到。挂一条
 * 前台服务之后，进程有了 PROCESS_STATE_FOREGROUND_SERVICE，回收优先级明显提高；用
 * IMPORTANCE_MIN 且静音的渠道，用户在通知栏里几乎看不到它，只有下拉到底才能发现。
 *
 * 本服务自身不做任何业务：不联网、不读数据库、不起定时器。它只在启动时顺手把通知监听器重新绑一次。
 */
class KeepAliveForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    /**
     * Starts foreground mode and nudges the listener.
     *
     * startForeground is wrapped because two things can legitimately fail here: Android 12+ refuses a
     * foreground start from the background (ForegroundServiceStartNotAllowedException), and an OEM
     * build may reject the specialUse type. Neither should crash the process, so a failure just leaves
     * the service un-promoted and the caller retries the next time the app is in the foreground.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildNotification()
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess

        if (!promoted) {
            // 前台化失败（后台启动限制 / ROM 拒绝 specialUse / 缺权限）时必须立刻停掉自己：一旦
            // startForegroundService 被调用而 5 秒内没有 startForeground，系统会直接抛
            // ForegroundServiceDidNotStartInTimeException 杀掉进程，吞掉异常救不了。
            stopSelf()
            return START_NOT_STICKY
        }

        if (PermissionHelper.isNotificationListenerEnabled(this)) {
            // 前台服务刚拉起时进程还活着，但监听器可能已被解绑，顺着这次机会要一次重绑。
            PaymentNotificationListenerService.requestRebindService(this)
        }

        // START_STICKY: if a low-memory kill does take us out, the system restarts the service with a
        // null intent and the notification is rebuilt from scratch — no state to restore.
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** IMPORTANCE_MIN + 静音 + 无角标，通知栏里几乎不留痕迹。 */
    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = CHANNEL_DESCRIPTION
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
            setSound(null, null)
        }
        runCatching { manager.createNotificationChannel(channel) }
    }

    private fun buildNotification(): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(NOTIFICATION_TITLE)
            .setContentText(NOTIFICATION_TEXT)
            .setStyle(NotificationCompat.BigTextStyle().bigText(NOTIFICATION_TEXT))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)

        contentIntent()?.let(builder::setContentIntent)
        return builder.build()
    }

    /** Tapping the guardian notification just opens the app; nothing is deep-linked. */
    private fun contentIntent(): PendingIntent? {
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return runCatching {
            PendingIntent.getActivity(
                this,
                REQUEST_CODE,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }.getOrNull()
    }

    companion object {

        /** Silent, minimum-importance channel that only exists to carry the foreground service. */
        const val CHANNEL_ID = "yibi_keep_alive_channel"

        private const val CHANNEL_NAME = "后台防杀保活"
        private const val CHANNEL_DESCRIPTION = "保持支付通知监听在线，纯本地运行，不联网、不收集任何数据"
        private const val NOTIFICATION_TITLE = "一笔 · 自动记账守护中"
        private const val NOTIFICATION_TEXT = "纯本地零联网 · 保持支付通知监听在线"
        private const val NOTIFICATION_ID = 2001
        private const val REQUEST_CODE = 2001

        /**
         * Starts the guardian service.
         *
         * ContextCompat.startForegroundService needs a try/catch of its own on Android 12+: starting a
         * foreground service while the app is in the background throws, and a user who turned the
         * feature off in system settings must not see a crash. Every caller treats silence as
         * "not started".
         */
        fun start(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    appContext,
                    Intent(appContext, KeepAliveForegroundService::class.java)
                )
            }
        }

        /** Stops the guardian service; a no-op when it is not running. */
        fun stop(context: Context) {
            val appContext = context.applicationContext
            runCatching {
                appContext.stopService(Intent(appContext, KeepAliveForegroundService::class.java))
            }
        }

        /**
         * Mirrors the persisted switch onto the actual service state.
         *
         * Used by the settings toggle, app start and the boot receiver so all three agree: the
         * preference is the single source of truth and the service merely follows it.
         */
        fun syncWithSettings(context: Context, enabled: Boolean) {
            if (enabled) start(context) else stop(context)
        }
    }
}
