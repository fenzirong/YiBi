package com.autoledger.app.capture

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * One place for the three special permissions the capture layer needs, plus the intents that take
 * the user straight to the right system screen.
 *
 * Every helper is context-in / boolean-out, so the UI can call it from `onResume()` to refresh its
 * permission cards.
 */
object PermissionHelper {

    // ---- 1. notification listener -----------------------------------------

    /**
     * True when this app's notification listener is bound.
     *
     * The framework exposes the granted set directly, but a few OEM ROMs report it empty while the
     * secure setting is already populated, so both sources are consulted.
     */
    fun isNotificationListenerEnabled(context: Context): Boolean {
        val appContext = context.applicationContext
        val granted = runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(appContext)
        }.getOrNull()
        if (granted != null && granted.contains(appContext.packageName)) return true

        val flat = Settings.Secure.getString(
            appContext.contentResolver,
            // 该键在公开 SDK 中是 @hide，Settings.Secure 上无对应常量，只能按字面量读取。
            "enabled_notification_listeners"
        ).orEmpty()
        if (flat.isEmpty()) return false

        val expected = ComponentName(
            appContext,
            PaymentNotificationListenerService::class.java
        ).flattenToString()
        return flat.split(':').any { entry ->
            val candidate = entry.trim()
            candidate.equals(expected, ignoreCase = true) ||
                candidate.startsWith("${appContext.packageName}/", ignoreCase = true)
        }
    }

    /**
     * Opens the notification-access list, deep-linking to this app's entry on Android 11+ and
     * falling back to the global list (and finally to Settings) elsewhere.
     */
    fun openNotificationListenerSettings(context: Context): Boolean {
        val appContext = context.applicationContext
        val detail = Intent(ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
            putExtra(
                EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(
                    appContext,
                    PaymentNotificationListenerService::class.java
                ).flattenToString()
            )
        }
        return launchFirst(
            appContext,
            listOf(
                detail,
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
        )
    }

    // ---- 2. accessibility fallback ----------------------------------------

    /** True when the optional accessibility fallback service is running. */
    fun isAccessibilityEnabled(context: Context): Boolean {
        val appContext = context.applicationContext

        val manager = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        if (manager != null) {
            val running = runCatching {
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            }.getOrNull().orEmpty()
            val bound = running.any { info ->
                info?.resolveInfo?.serviceInfo?.packageName == appContext.packageName
            }
            if (bound) return true
        }

        val flat = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        if (flat.isEmpty()) return false
        val expected = ComponentName(appContext, PaymentAccessibilityService::class.java)
            .flattenToString()
        return flat.split(':').any { it.trim().equals(expected, ignoreCase = true) }
    }

    fun openAccessibilitySettings(context: Context): Boolean = launchFirst(
        context.applicationContext,
        listOf(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
    )

    // ---- 3. battery optimisation ------------------------------------------

    /** False on Android 6+ until the user whitelists the app; always true below that. */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val appContext = context.applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return runCatching {
            powerManager.isIgnoringBatteryOptimizations(appContext.packageName)
        }.getOrDefault(false)
    }

    /** Shows the "ignore battery optimisations" system dialog, or the list when unavailable. */
    fun requestIgnoreBatteryOptimizations(context: Context): Boolean {
        val appContext = context.applicationContext
        if (isIgnoringBatteryOptimizations(appContext)) return true
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${appContext.packageName}")
        )
        return launchFirst(
            appContext,
            listOf(
                direct,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            )
        )
    }

    // ---- 4. runtime notification permission (Android 13+) -----------------

    /** POST_NOTIFICATIONS state; always true below Android 13. */
    fun isPostNotificationsGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** True when the app can currently render a notification (permission + global switch). */
    fun canPostNotifications(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!isPostNotificationsGranted(appContext)) return false
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    // ---- 5. floating overlay (top confirmation banner) ---------------------

    /**
     * True when the app may draw over other apps.
     *
     * The floating confirmation banner is optional: a false here only turns that banner off, it
     * never blocks the capture pipeline, so callers read it as a plain capability flag.
     */
    fun canDrawOverlays(context: Context): Boolean {
        val appContext = context.applicationContext
        return runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
    }

    /**
     * Opens this app's "display over other apps" screen, falling back to the app details page when
     * a ROM does not implement the overlay deep link.
     */
    fun openOverlaySettings(context: Context): Boolean {
        val appContext = context.applicationContext
        val direct = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${appContext.packageName}")
        )
        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${appContext.packageName}")
        )
        return launchFirst(
            appContext,
            listOf(
                direct,
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
                appDetails,
                Intent(Settings.ACTION_SETTINGS)
            )
        )
    }

    // ---- 3b. OEM auto-start / app-launch management ------------------------

    /**
     * 打开各 ROM 的「自启动 / 应用启动管理」页面 —— 国产系统的第二道后台限制。
     *
     * 即便通知监听器已授权、前台服务也起来了，MIUI / EMUI / ColorOS / OriginOS 仍会在「自启动白名单」
     * 之外把应用从后台清掉，所以保活中心必须能把用户直接送到那个开关前面，而不是让他在设置里翻三层。
     *
     * 每个厂商都试一遍：这些组件名既不在公开 SDK 里，也没有统一的 Intent action，只能按包名 +
     * Activity 全名硬跳；命中不了就抛 ActivityNotFoundException / SecurityException，由 [launchFirst]
     * 吞掉并换下一个候选。全都失败时退到本应用的详情页 —— 那是唯一保证能打开的落点，用户至少能顺着
     * 「电池 / 后台限制」继续操作。
     *
     * @return true 表示已经成功拉起某个系统页面。
     */
    fun openAutoStartSettings(context: Context): Boolean {
        val appContext = context.applicationContext
        val candidates = AUTO_START_COMPONENTS.map { (packageName, className) ->
            Intent().setComponent(ComponentName(packageName, className))
        }
        val appDetails = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${appContext.packageName}")
        )
        return launchFirst(appContext, candidates + appDetails)
    }

    // ---- internals ---------------------------------------------------------

    /** `Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS`, spelled out for API 26 safety. */
    private const val ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS =
        "android.settings.NOTIFICATION_LISTENER_DETAIL_SETTINGS"

    private const val EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME =
        "android.provider.extra.NOTIFICATION_LISTENER_COMPONENT_NAME"

    /**
     * 各家 ROM 的「自启动 / 启动管理」页面，按「包名 to Activity 全名」排列。
     *
     * 顺序有意义：同一厂商的新旧两代组件都会写进来，先试新一代（ColorOS 12+ 的 oplus、EMUI 11+ 的
     * StartupNormalAppListActivity），再试老一代，最后才是应用详情页兜底。
     */
    private val AUTO_START_COMPONENTS: List<Pair<String, String>> = listOf(
        // 小米 / Redmi / POCO —— MIUI 12 ~ HyperOS 都是这个页面
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        // 华为 / 荣耀（EMUI 与 HarmonyOS 4 及更早）
        "com.huawei.systemmanager" to
            "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.huawei.systemmanager" to
            "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
        // 荣耀独立后的包名（MagicOS）
        "com.hihonor.systemmanager" to
            "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        // OPPO / OnePlus / Realme —— ColorOS 12+ 换成 oplus 前缀
        "com.oplus.safecenter" to
            "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity",
        // ColorOS 7 ~ 11
        "com.coloros.safecenter" to
            "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        // vivo / iQOO —— OriginOS 与 FuntouchOS 两套
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.vivo.permissionmanager" to
            "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        // 三星 One UI
        "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        // 魅族 Flyme
        "com.meizu.safe" to "com.meizu.safe.permission.SmartBGActivity",
        "com.meizu.safe" to "com.meizu.safe.security.SHOW_APPSEC"
    )

    private fun launchFirst(context: Context, intents: List<Intent>): Boolean {
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return true
            } catch (notFound: ActivityNotFoundException) {
                // The candidate screen is absent on this ROM — try the next one.
            } catch (denied: SecurityException) {
                // Some OEM builds guard the deep link with a permission we do not hold.
            }
        }
        return false
    }
}
