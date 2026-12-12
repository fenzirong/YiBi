package com.autoledger.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.autoledger.app.model.AppSettings
import com.autoledger.app.model.AppThemeStyle
import com.autoledger.app.model.ThemeMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/**
 * DataStore instance for YiBi's user preferences.
 *
 * Declared once at file scope (the delegate is what guarantees a single writer per process); every
 * [SettingsStore] below reaches it through `applicationContext`, so capture components that build
 * their own store still share the same file instead of fighting over it.
 */
private val Context.settingsDataStore: DataStore<Preferences> by
    preferencesDataStore(name = "autoledger_settings")

/**
 * Persisted [AppSettings] backed by Jetpack DataStore Preferences.
 *
 * The whole settings object is stored as flat, individually named keys rather than a serialised blob,
 * so a field added later simply falls back to [AppSettings]'s default when the key is absent — no
 * migration and no "reset everything" moment after an update. That is exactly how
 * `activeLedgerId`, `floatingConfirmEnabled` and v1.4.4's `keepAliveForegroundEnabled` arrived: an
 * existing install reads `1L` / `false` / `false` until the user touches the matching control once.
 *
 * Reads are cold: [settingsFlow] re-reads the file and re-emits on every write, which is what makes
 * `combine(repository.observeSettings(), ...)` in the ViewModel cheap.
 */
class SettingsStore(context: Context) {

    private val appContext: Context = context.applicationContext

    private val dataStore: DataStore<Preferences> = appContext.settingsDataStore

    /**
     * Current settings, starting with [AppSettings] defaults for any key that has never been written.
     *
     * `catch` deliberately swallows only [IOException] (a torn / unreadable file): settings falling
     * back to defaults keeps the app usable, while a programming error still crashes loudly.
     */
    val settingsFlow: Flow<AppSettings> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> preferences.toAppSettings() }

    /**
     * Read-modify-write the settings atomically.
     *
     * [transform] is applied inside the DataStore transaction against the latest persisted snapshot,
     * so two concurrent callers each toggling a different switch never clobber one another.
     */
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { preferences ->
            val updated = transform(preferences.toAppSettings())
            preferences.writeFrom(updated)
        }
    }

    /** Defaults for any key that is missing from the file. */
    private fun Preferences.toAppSettings(): AppSettings = AppSettings(
        autoRecordEnabled = this[SettingsKeys.AUTO_RECORD_ENABLED] ?: DEFAULTS.autoRecordEnabled,
        listenWeChat = this[SettingsKeys.LISTEN_WECHAT] ?: DEFAULTS.listenWeChat,
        listenAlipay = this[SettingsKeys.LISTEN_ALIPAY] ?: DEFAULTS.listenAlipay,
        listenBankSms = this[SettingsKeys.LISTEN_BANK_SMS] ?: DEFAULTS.listenBankSms,
        listenBankApp = this[SettingsKeys.LISTEN_BANK_APP] ?: DEFAULTS.listenBankApp,
        listenUnionPay = this[SettingsKeys.LISTEN_UNIONPAY] ?: DEFAULTS.listenUnionPay,
        accessibilityFallbackEnabled = this[SettingsKeys.ACCESSIBILITY_FALLBACK_ENABLED]
            ?: DEFAULTS.accessibilityFallbackEnabled,
        notifyOnRecord = this[SettingsKeys.NOTIFY_ON_RECORD] ?: DEFAULTS.notifyOnRecord,
        dedupWindowSeconds = this[SettingsKeys.DEDUP_WINDOW_SECONDS] ?: DEFAULTS.dedupWindowSeconds,
        monthlyBudgetCents = this[SettingsKeys.MONTHLY_BUDGET_CENTS] ?: DEFAULTS.monthlyBudgetCents,
        // 1L is the daily book; a stale / deleted ledger id is normalised by the repository, not
        // here, so the stored preference always reflects what the user actually picked.
        activeLedgerId = this[SettingsKeys.ACTIVE_LEDGER_ID] ?: DEFAULTS.activeLedgerId,
        floatingConfirmEnabled = this[SettingsKeys.FLOATING_CONFIRM_ENABLED]
            ?: DEFAULTS.floatingConfirmEnabled,
        // Off by default: the keep-alive foreground service only runs after the user opts in on a
        // ROM that actually kills the listener, so a fresh install never shows a permanent icon.
        keepAliveForegroundEnabled = this[SettingsKeys.KEEP_ALIVE_FOREGROUND_ENABLED]
            ?: DEFAULTS.keepAliveForegroundEnabled,
        themeStyle = this[SettingsKeys.THEME_STYLE]
            ?.let { raw -> runCatching { AppThemeStyle.valueOf(raw) }.getOrNull() }
            ?: DEFAULTS.themeStyle,
        themeMode = this[SettingsKeys.THEME_MODE]
            ?.let { raw -> runCatching { ThemeMode.valueOf(raw) }.getOrNull() }
            ?: DEFAULTS.themeMode
    )

    /** Writes every field, so the persisted snapshot is always complete. */
    private fun MutablePreferences.writeFrom(settings: AppSettings) {
        this[SettingsKeys.AUTO_RECORD_ENABLED] = settings.autoRecordEnabled
        this[SettingsKeys.LISTEN_WECHAT] = settings.listenWeChat
        this[SettingsKeys.LISTEN_ALIPAY] = settings.listenAlipay
        this[SettingsKeys.LISTEN_BANK_SMS] = settings.listenBankSms
        this[SettingsKeys.LISTEN_BANK_APP] = settings.listenBankApp
        this[SettingsKeys.LISTEN_UNIONPAY] = settings.listenUnionPay
        this[SettingsKeys.ACCESSIBILITY_FALLBACK_ENABLED] = settings.accessibilityFallbackEnabled
        this[SettingsKeys.NOTIFY_ON_RECORD] = settings.notifyOnRecord
        this[SettingsKeys.DEDUP_WINDOW_SECONDS] = settings.dedupWindowSeconds
        this[SettingsKeys.MONTHLY_BUDGET_CENTS] = settings.monthlyBudgetCents
        this[SettingsKeys.ACTIVE_LEDGER_ID] = settings.activeLedgerId
        this[SettingsKeys.FLOATING_CONFIRM_ENABLED] = settings.floatingConfirmEnabled
        this[SettingsKeys.KEEP_ALIVE_FOREGROUND_ENABLED] = settings.keepAliveForegroundEnabled
        this[SettingsKeys.THEME_STYLE] = settings.themeStyle.name
        this[SettingsKeys.THEME_MODE] = settings.themeMode.name
    }

    /** Preference keys. Renaming one silently resets that field, so treat these as persisted API. */
    private object SettingsKeys {

        val AUTO_RECORD_ENABLED = booleanPreferencesKey("auto_record_enabled")
        val LISTEN_WECHAT = booleanPreferencesKey("listen_wechat")
        val LISTEN_ALIPAY = booleanPreferencesKey("listen_alipay")
        val LISTEN_BANK_SMS = booleanPreferencesKey("listen_bank_sms")
        val LISTEN_BANK_APP = booleanPreferencesKey("listen_bank_app")
        val LISTEN_UNIONPAY = booleanPreferencesKey("listen_unionpay")
        val ACCESSIBILITY_FALLBACK_ENABLED = booleanPreferencesKey("accessibility_fallback_enabled")
        val NOTIFY_ON_RECORD = booleanPreferencesKey("notify_on_record")

        /** Seconds; the coordinator clamps this to `1..3600` before using it. */
        val DEDUP_WINDOW_SECONDS = intPreferencesKey("dedup_window_seconds")

        /** Monthly budget in cents (never yuan-as-float). */
        val MONTHLY_BUDGET_CENTS = longPreferencesKey("monthly_budget_cents")

        /** Id of the ledger book the list / stats screens are pinned to; defaults to the daily book. */
        val ACTIVE_LEDGER_ID = longPreferencesKey("active_ledger_id")

        /** Ask before saving a notification-captured row, instead of writing it silently. */
        val FLOATING_CONFIRM_ENABLED = booleanPreferencesKey("floating_confirm_enabled")

        /**
         * Keep the notification listener alive through a low-importance foreground service.
         *
         * Only flipped on by the user from the 保活中心, because OEM ROMs (Xiaomi / Huawei / OPPO /
         * vivo / Honor) reclaim an idle listener even while it still shows up as granted.
         */
        val KEEP_ALIVE_FOREGROUND_ENABLED = booleanPreferencesKey("keep_alive_foreground_enabled")
        val THEME_STYLE = stringPreferencesKey("theme_style")
        val THEME_MODE = stringPreferencesKey("theme_mode")
    }

    private companion object {

        /** One instance is enough; it is immutable and only read for its defaults. */
        val DEFAULTS: AppSettings = AppSettings()
    }
}
