package com.qrf.app.data.prefs

import android.content.Context
import com.qrf.app.data.security.KeystoreKeyManager
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.RepeatCallerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class QrfSettings(
    val focusMode: FocusMode = FocusMode.ALL,
    val callMode: CallMode = CallMode.ALLOW_LIST_ONLY,
    val appLockEnabled: Boolean = false,
    val flagSecureEnabled: Boolean = true,
    val retentionDays: Int = QrfPreferences.DEFAULT_RETENTION_DAYS,
    val dismissOriginalsGlobal: Boolean = false,
    val allowAllSavedContacts: Boolean = false,
    val rejectInsteadOfSilenceDefault: Boolean = false,
    val repeatCallerConfig: RepeatCallerConfig = RepeatCallerConfig(),
    val autoSmsConfig: AutoSmsConfig = AutoSmsConfig(
        enabled = false,
        template = QrfPreferences.DEFAULT_AUTO_SMS_TEMPLATE,
        cooldownMinutes = 30
    ),
    val sitrepTime: String = QrfPreferences.DEFAULT_SITREP_TIME,
    val pinHash: String? = null,
    val edgePanelEnabled: Boolean = false,
    val edgePanelOnRight: Boolean = true,
    val edgePanelVerticalFraction: Float = QrfPreferences.DEFAULT_EDGE_PANEL_VERTICAL_FRACTION
)

/**
 * Keystore-backed encrypted preferences store for QRF modes, lock state, and screening config.
 */
class QrfPreferences(
    context: Context,
    private val keyManager: KeystoreKeyManager
) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )
    private val lock = Any()
    private val _settings = MutableStateFlow(readSnapshot())
    val settings: StateFlow<QrfSettings> = _settings.asStateFlow()

    var focusMode: FocusMode
        get() = readEnum(KEY_FOCUS_MODE, FocusMode.ALL)
        set(value) = writeString(KEY_FOCUS_MODE, value.name)

    var callMode: CallMode
        get() = readEnum(KEY_CALL_MODE, CallMode.ALLOW_LIST_ONLY)
        set(value) = writeString(KEY_CALL_MODE, value.name)

    var appLockEnabled: Boolean
        get() = readBoolean(KEY_APP_LOCK_ENABLED, false)
        set(value) = writeBoolean(KEY_APP_LOCK_ENABLED, value)

    var flagSecureEnabled: Boolean
        get() = readBoolean(KEY_FLAG_SECURE_ENABLED, true)
        set(value) = writeBoolean(KEY_FLAG_SECURE_ENABLED, value)

    var retentionDays: Int
        get() = readInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS).coerceAtLeast(1)
        set(value) {
            require(value >= 1) { "retentionDays must be at least 1" }
            writeInt(KEY_RETENTION_DAYS, value)
        }

    var dismissOriginalsGlobal: Boolean
        get() = readBoolean(KEY_DISMISS_ORIGINALS_GLOBAL, false)
        set(value) = writeBoolean(KEY_DISMISS_ORIGINALS_GLOBAL, value)

    var allowAllSavedContacts: Boolean
        get() = readBoolean(KEY_ALLOW_ALL_SAVED_CONTACTS, false)
        set(value) = writeBoolean(KEY_ALLOW_ALL_SAVED_CONTACTS, value)

    var rejectInsteadOfSilenceDefault: Boolean
        get() = readBoolean(KEY_REJECT_INSTEAD_OF_SILENCE, false)
        set(value) = writeBoolean(KEY_REJECT_INSTEAD_OF_SILENCE, value)

    var repeatCallerConfig: RepeatCallerConfig
        get() = RepeatCallerConfig(
            enabled = readBoolean(KEY_REPEAT_CALLER_ENABLED, true),
            thresholdCalls = readInt(KEY_REPEAT_CALLER_THRESHOLD, 5).coerceAtLeast(1),
            windowMinutes = readInt(KEY_REPEAT_CALLER_WINDOW_MINUTES, 15).coerceAtLeast(1)
        )
        set(value) {
            require(value.thresholdCalls >= 1) { "thresholdCalls must be at least 1" }
            require(value.windowMinutes >= 1) { "windowMinutes must be at least 1" }
            updateBatch { editor ->
                editor.putString(KEY_REPEAT_CALLER_ENABLED, keyManager.encryptString(value.enabled.toString()))
                editor.putString(KEY_REPEAT_CALLER_THRESHOLD, keyManager.encryptString(value.thresholdCalls.toString()))
                editor.putString(KEY_REPEAT_CALLER_WINDOW_MINUTES, keyManager.encryptString(value.windowMinutes.toString()))
            }
        }

    var autoSmsConfig: AutoSmsConfig
        get() = AutoSmsConfig(
            enabled = readBoolean(KEY_AUTO_SMS_ENABLED, false),
            template = readString(KEY_AUTO_SMS_TEMPLATE) ?: DEFAULT_AUTO_SMS_TEMPLATE,
            cooldownMinutes = readInt(KEY_AUTO_SMS_COOLDOWN_MINUTES, 30).coerceAtLeast(0)
        )
        set(value) {
            require(value.cooldownMinutes >= 0) { "cooldownMinutes must be non-negative" }
            updateBatch { editor ->
                editor.putString(KEY_AUTO_SMS_ENABLED, keyManager.encryptString(value.enabled.toString()))
                editor.putString(KEY_AUTO_SMS_TEMPLATE, keyManager.encryptString(value.template))
                editor.putString(KEY_AUTO_SMS_COOLDOWN_MINUTES, keyManager.encryptString(value.cooldownMinutes.toString()))
            }
        }

    var sitrepTime: String
        get() = readString(KEY_SITREP_TIME) ?: DEFAULT_SITREP_TIME
        set(value) {
            require(SITREP_TIME_REGEX.matches(value)) {
                "sitrepTime must use 24-hour HH:mm format, got: $value"
            }
            writeString(KEY_SITREP_TIME, value)
        }

    var pinHash: String?
        get() = readString(KEY_PIN_HASH)
        set(value) = writeString(KEY_PIN_HASH, value)

    var edgePanelEnabled: Boolean
        get() = readBoolean(KEY_EDGE_PANEL_ENABLED, false)
        set(value) = writeBoolean(KEY_EDGE_PANEL_ENABLED, value)

    var edgePanelOnRight: Boolean
        get() = readBoolean(KEY_EDGE_PANEL_ON_RIGHT, true)
        set(value) = writeBoolean(KEY_EDGE_PANEL_ON_RIGHT, value)

    var edgePanelVerticalFraction: Float
        get() = readFloat(KEY_EDGE_PANEL_VERTICAL_FRACTION, DEFAULT_EDGE_PANEL_VERTICAL_FRACTION)
            .coerceIn(0f, 1f)
        set(value) = writeString(KEY_EDGE_PANEL_VERTICAL_FRACTION, value.coerceIn(0f, 1f).toString())

    private fun readSnapshot(): QrfSettings = synchronized(lock) {
        QrfSettings(
            focusMode = focusMode,
            callMode = callMode,
            appLockEnabled = appLockEnabled,
            flagSecureEnabled = flagSecureEnabled,
            retentionDays = retentionDays,
            dismissOriginalsGlobal = dismissOriginalsGlobal,
            allowAllSavedContacts = allowAllSavedContacts,
            rejectInsteadOfSilenceDefault = rejectInsteadOfSilenceDefault,
            repeatCallerConfig = repeatCallerConfig,
            autoSmsConfig = autoSmsConfig,
            sitrepTime = sitrepTime,
            pinHash = pinHash,
            edgePanelEnabled = edgePanelEnabled,
            edgePanelOnRight = edgePanelOnRight,
            edgePanelVerticalFraction = edgePanelVerticalFraction
        )
    }

    private fun readString(key: String): String? = synchronized(lock) {
        val encoded = prefs.getString(key, null) ?: return null
        return runCatching { keyManager.decryptString(encoded) }
            .getOrElse { cause ->
                throw IllegalStateException("Failed to decrypt preference '$key'", cause)
            }
    }

    private fun writeString(key: String, value: String?) = updateBatch { editor ->
        if (value == null) {
            editor.remove(key)
        } else {
            editor.putString(key, keyManager.encryptString(value))
        }
    }

    private fun readBoolean(key: String, default: Boolean): Boolean =
        readString(key)?.toBooleanStrictOrNull() ?: default

    private fun writeBoolean(key: String, value: Boolean) =
        writeString(key, value.toString())

    private fun readInt(key: String, default: Int): Int =
        readString(key)?.toIntOrNull() ?: default

    private fun writeInt(key: String, value: Int) =
        writeString(key, value.toString())

    private fun readFloat(key: String, default: Float): Float =
        readString(key)?.toFloatOrNull() ?: default

    private inline fun <reified T : Enum<T>> readEnum(key: String, default: T): T {
        val name = readString(key) ?: return default
        return enumValues<T>().firstOrNull { it.name == name } ?: default
    }

    private fun updateBatch(mutate: (android.content.SharedPreferences.Editor) -> Unit) {
        synchronized(lock) {
            val editor = prefs.edit()
            mutate(editor)
            check(editor.commit()) { "Failed to persist encrypted QRF preferences" }
            _settings.value = readSnapshot()
        }
    }

    companion object {
        const val PREFS_NAME = "qrf_encrypted_prefs"
        const val DEFAULT_RETENTION_DAYS = 30
        const val DEFAULT_SITREP_TIME = "20:00"
        const val DEFAULT_AUTO_SMS_TEMPLATE = "I missed your call. Please send a message if urgent."
        const val DEFAULT_EDGE_PANEL_VERTICAL_FRACTION = 0.35f

        private val SITREP_TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        private const val KEY_FOCUS_MODE = "focus_mode"
        private const val KEY_CALL_MODE = "call_mode"
        private const val KEY_APP_LOCK_ENABLED = "app_lock_enabled"
        private const val KEY_FLAG_SECURE_ENABLED = "flag_secure_enabled"
        private const val KEY_RETENTION_DAYS = "retention_days"
        private const val KEY_DISMISS_ORIGINALS_GLOBAL = "dismiss_originals_global"
        private const val KEY_ALLOW_ALL_SAVED_CONTACTS = "allow_all_saved_contacts"
        private const val KEY_REJECT_INSTEAD_OF_SILENCE = "reject_instead_of_silence"
        private const val KEY_REPEAT_CALLER_ENABLED = "repeat_caller_enabled"
        private const val KEY_REPEAT_CALLER_THRESHOLD = "repeat_caller_threshold"
        private const val KEY_REPEAT_CALLER_WINDOW_MINUTES = "repeat_caller_window_minutes"
        private const val KEY_AUTO_SMS_ENABLED = "auto_sms_enabled"
        private const val KEY_AUTO_SMS_TEMPLATE = "auto_sms_template"
        private const val KEY_AUTO_SMS_COOLDOWN_MINUTES = "auto_sms_cooldown_minutes"
        private const val KEY_SITREP_TIME = "sitrep_time"
        private const val KEY_PIN_HASH = "pin_hash"
        private const val KEY_EDGE_PANEL_ENABLED = "edge_panel_enabled"
        private const val KEY_EDGE_PANEL_ON_RIGHT = "edge_panel_on_right"
        private const val KEY_EDGE_PANEL_VERTICAL_FRACTION = "edge_panel_vertical_fraction"
    }
}
