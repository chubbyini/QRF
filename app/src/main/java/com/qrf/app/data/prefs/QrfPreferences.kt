package com.qrf.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.qrf.app.data.security.KeystoreKeyManager
import com.qrf.app.domain.calls.CountryCodeResolver
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.RepeatCallerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal interface PreferenceCipher {
    fun encryptString(value: String): String
    fun decryptString(encoded: String): String
}

internal interface KeyValueStore {
    fun getString(key: String): String?
    fun writeAll(updates: Map<String, String?>)
}

private class SharedPreferencesKeyValueStore(
    private val prefs: SharedPreferences
) : KeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun writeAll(updates: Map<String, String?>) {
        val editor = prefs.edit()
        for ((key, value) in updates) {
            if (value == null) editor.remove(key) else editor.putString(key, value)
        }
        check(editor.commit()) { "Failed to persist encrypted QRF preferences" }
    }
}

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
    val edgePanelVerticalFraction: Float = QrfPreferences.DEFAULT_EDGE_PANEL_VERTICAL_FRACTION,
    val whatsappCallScreeningEnabled: Boolean = true,
    val whatsappCallDeclineByDefault: Boolean = false,
    val whatsappCallAutoReplyEnabled: Boolean = false,
    val backgroundKeepAliveEnabled: Boolean = true,
    val defaultCountryCode: String = "",
    val lastBackupExportAtMs: Long = 0L,
    val lastBackupReminderAtMs: Long = 0L
)

/**
 * Keystore-backed encrypted preferences store for QRF modes, lock state, and screening config.
 *
 * Decrypts persisted keys once during initialization and serves reads/writes from the
 * in-memory [QrfSettings] snapshot so setters avoid redundant Keystore decrypt IPC calls.
 */
class QrfPreferences internal constructor(
    private val store: KeyValueStore,
    private val cipher: PreferenceCipher
) {
    constructor(context: Context, keyManager: KeystoreKeyManager) : this(
        store = SharedPreferencesKeyValueStore(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ),
        cipher = keyManager
    )

    private val lock = Any()
    private val _settings = MutableStateFlow(loadSnapshot())
    val settings: StateFlow<QrfSettings> = _settings.asStateFlow()

    var focusMode: FocusMode
        get() = _settings.value.focusMode
        set(value) = updateSettings(mapOf(KEY_FOCUS_MODE to value.name)) {
            it.copy(focusMode = value)
        }

    var callMode: CallMode
        get() = _settings.value.callMode
        set(value) = updateSettings(mapOf(KEY_CALL_MODE to value.name)) {
            it.copy(callMode = value)
        }

    var appLockEnabled: Boolean
        get() = _settings.value.appLockEnabled
        set(value) = updateSettings(mapOf(KEY_APP_LOCK_ENABLED to value.toString())) {
            it.copy(appLockEnabled = value)
        }

    var flagSecureEnabled: Boolean
        get() = _settings.value.flagSecureEnabled
        set(value) = updateSettings(mapOf(KEY_FLAG_SECURE_ENABLED to value.toString())) {
            it.copy(flagSecureEnabled = value)
        }

    var retentionDays: Int
        get() = _settings.value.retentionDays
        set(value) {
            require(value >= 1) { "retentionDays must be at least 1" }
            updateSettings(mapOf(KEY_RETENTION_DAYS to value.toString())) {
                it.copy(retentionDays = value)
            }
        }

    var dismissOriginalsGlobal: Boolean
        get() = _settings.value.dismissOriginalsGlobal
        set(value) = updateSettings(mapOf(KEY_DISMISS_ORIGINALS_GLOBAL to value.toString())) {
            it.copy(dismissOriginalsGlobal = value)
        }

    var allowAllSavedContacts: Boolean
        get() = _settings.value.allowAllSavedContacts
        set(value) = updateSettings(mapOf(KEY_ALLOW_ALL_SAVED_CONTACTS to value.toString())) {
            it.copy(allowAllSavedContacts = value)
        }

    var rejectInsteadOfSilenceDefault: Boolean
        get() = _settings.value.rejectInsteadOfSilenceDefault
        set(value) = updateSettings(mapOf(KEY_REJECT_INSTEAD_OF_SILENCE to value.toString())) {
            it.copy(rejectInsteadOfSilenceDefault = value)
        }

    var repeatCallerConfig: RepeatCallerConfig
        get() = _settings.value.repeatCallerConfig
        set(value) {
            require(value.thresholdCalls >= 1) { "thresholdCalls must be at least 1" }
            require(value.windowMinutes >= 1) { "windowMinutes must be at least 1" }
            updateSettings(
                mapOf(
                    KEY_REPEAT_CALLER_ENABLED to value.enabled.toString(),
                    KEY_REPEAT_CALLER_THRESHOLD to value.thresholdCalls.toString(),
                    KEY_REPEAT_CALLER_WINDOW_MINUTES to value.windowMinutes.toString()
                )
            ) {
                it.copy(repeatCallerConfig = value)
            }
        }

    var autoSmsConfig: AutoSmsConfig
        get() = _settings.value.autoSmsConfig
        set(value) {
            require(value.cooldownMinutes >= 0) { "cooldownMinutes must be non-negative" }
            updateSettings(
                mapOf(
                    KEY_AUTO_SMS_ENABLED to value.enabled.toString(),
                    KEY_AUTO_SMS_TEMPLATE to value.template,
                    KEY_AUTO_SMS_COOLDOWN_MINUTES to value.cooldownMinutes.toString()
                )
            ) {
                it.copy(autoSmsConfig = value)
            }
        }

    var sitrepTime: String
        get() = _settings.value.sitrepTime
        set(value) {
            require(SITREP_TIME_REGEX.matches(value)) {
                "sitrepTime must use 24-hour HH:mm format, got: $value"
            }
            updateSettings(mapOf(KEY_SITREP_TIME to value)) {
                it.copy(sitrepTime = value)
            }
        }

    var pinHash: String?
        get() = _settings.value.pinHash
        set(value) = updateSettings(mapOf(KEY_PIN_HASH to value)) {
            it.copy(pinHash = value)
        }

    var edgePanelEnabled: Boolean
        get() = _settings.value.edgePanelEnabled
        set(value) = updateSettings(mapOf(KEY_EDGE_PANEL_ENABLED to value.toString())) {
            it.copy(edgePanelEnabled = value)
        }

    var edgePanelOnRight: Boolean
        get() = _settings.value.edgePanelOnRight
        set(value) = updateSettings(mapOf(KEY_EDGE_PANEL_ON_RIGHT to value.toString())) {
            it.copy(edgePanelOnRight = value)
        }

    var edgePanelVerticalFraction: Float
        get() = _settings.value.edgePanelVerticalFraction
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            updateSettings(mapOf(KEY_EDGE_PANEL_VERTICAL_FRACTION to clamped.toString())) {
                it.copy(edgePanelVerticalFraction = clamped)
            }
        }

    var whatsappCallScreeningEnabled: Boolean
        get() = _settings.value.whatsappCallScreeningEnabled
        set(value) = updateSettings(mapOf(KEY_WHATSAPP_CALL_SCREENING_ENABLED to value.toString())) {
            it.copy(whatsappCallScreeningEnabled = value)
        }

    var whatsappCallDeclineByDefault: Boolean
        get() = _settings.value.whatsappCallDeclineByDefault
        set(value) = updateSettings(mapOf(KEY_WHATSAPP_CALL_DECLINE_BY_DEFAULT to value.toString())) {
            it.copy(whatsappCallDeclineByDefault = value)
        }

    var whatsappCallAutoReplyEnabled: Boolean
        get() = _settings.value.whatsappCallAutoReplyEnabled
        set(value) = updateSettings(mapOf(KEY_WHATSAPP_CALL_AUTO_REPLY_ENABLED to value.toString())) {
            it.copy(whatsappCallAutoReplyEnabled = value)
        }

    var backgroundKeepAliveEnabled: Boolean
        get() = _settings.value.backgroundKeepAliveEnabled
        set(value) = updateSettings(mapOf(KEY_BACKGROUND_KEEP_ALIVE_ENABLED to value.toString())) {
            it.copy(backgroundKeepAliveEnabled = value)
        }

    var defaultCountryCode: String
        get() = _settings.value.defaultCountryCode
        set(value) {
            val normalized = CountryCodeResolver.normalizeOverrideInput(value)
            require(normalized != null) {
                "defaultCountryCode must be blank (auto) or + followed by 1-3 digits, got: $value"
            }
            updateSettings(mapOf(KEY_DEFAULT_COUNTRY_CODE to normalized)) {
                it.copy(defaultCountryCode = normalized)
            }
        }

    var lastBackupExportAtMs: Long
        get() = _settings.value.lastBackupExportAtMs
        set(value) {
            require(value >= 0L) { "lastBackupExportAtMs must be non-negative" }
            updateSettings(mapOf(KEY_LAST_BACKUP_EXPORT_AT_MS to value.toString())) {
                it.copy(lastBackupExportAtMs = value)
            }
        }

    var lastBackupReminderAtMs: Long
        get() = _settings.value.lastBackupReminderAtMs
        set(value) {
            require(value >= 0L) { "lastBackupReminderAtMs must be non-negative" }
            updateSettings(mapOf(KEY_LAST_BACKUP_REMINDER_AT_MS to value.toString())) {
                it.copy(lastBackupReminderAtMs = value)
            }
        }

    fun replaceSettings(next: QrfSettings) {
        require(next.retentionDays >= 1) { "retentionDays must be at least 1" }
        require(next.repeatCallerConfig.thresholdCalls >= 1) { "thresholdCalls must be at least 1" }
        require(next.repeatCallerConfig.windowMinutes >= 1) { "windowMinutes must be at least 1" }
        require(next.autoSmsConfig.cooldownMinutes >= 0) { "cooldownMinutes must be non-negative" }
        require(isValidSitrepTime(next.sitrepTime)) {
            "sitrepTime must use 24-hour HH:mm format, got: ${next.sitrepTime}"
        }
        val normalizedCountryCode = CountryCodeResolver.normalizeOverrideInput(next.defaultCountryCode)
        require(normalizedCountryCode != null) {
            "defaultCountryCode must be blank (auto) or + followed by 1-3 digits, got: ${next.defaultCountryCode}"
        }
        val clampedFraction = if (next.edgePanelVerticalFraction.isFinite()) {
            next.edgePanelVerticalFraction.coerceIn(0f, 1f)
        } else {
            DEFAULT_EDGE_PANEL_VERTICAL_FRACTION
        }
        require(next.lastBackupExportAtMs >= 0L) { "lastBackupExportAtMs must be non-negative" }
        require(next.lastBackupReminderAtMs >= 0L) { "lastBackupReminderAtMs must be non-negative" }
        val normalized = next.copy(
            edgePanelVerticalFraction = clampedFraction,
            defaultCountryCode = normalizedCountryCode
        )
        updateSettings(
            mapOf(
                KEY_FOCUS_MODE to normalized.focusMode.name,
                KEY_CALL_MODE to normalized.callMode.name,
                KEY_APP_LOCK_ENABLED to normalized.appLockEnabled.toString(),
                KEY_FLAG_SECURE_ENABLED to normalized.flagSecureEnabled.toString(),
                KEY_RETENTION_DAYS to normalized.retentionDays.toString(),
                KEY_DISMISS_ORIGINALS_GLOBAL to normalized.dismissOriginalsGlobal.toString(),
                KEY_ALLOW_ALL_SAVED_CONTACTS to normalized.allowAllSavedContacts.toString(),
                KEY_REJECT_INSTEAD_OF_SILENCE to normalized.rejectInsteadOfSilenceDefault.toString(),
                KEY_REPEAT_CALLER_ENABLED to normalized.repeatCallerConfig.enabled.toString(),
                KEY_REPEAT_CALLER_THRESHOLD to normalized.repeatCallerConfig.thresholdCalls.toString(),
                KEY_REPEAT_CALLER_WINDOW_MINUTES to normalized.repeatCallerConfig.windowMinutes.toString(),
                KEY_AUTO_SMS_ENABLED to normalized.autoSmsConfig.enabled.toString(),
                KEY_AUTO_SMS_TEMPLATE to normalized.autoSmsConfig.template,
                KEY_AUTO_SMS_COOLDOWN_MINUTES to normalized.autoSmsConfig.cooldownMinutes.toString(),
                KEY_SITREP_TIME to normalized.sitrepTime,
                KEY_PIN_HASH to normalized.pinHash,
                KEY_EDGE_PANEL_ENABLED to normalized.edgePanelEnabled.toString(),
                KEY_EDGE_PANEL_ON_RIGHT to normalized.edgePanelOnRight.toString(),
                KEY_EDGE_PANEL_VERTICAL_FRACTION to normalized.edgePanelVerticalFraction.toString(),
                KEY_WHATSAPP_CALL_SCREENING_ENABLED to normalized.whatsappCallScreeningEnabled.toString(),
                KEY_WHATSAPP_CALL_DECLINE_BY_DEFAULT to normalized.whatsappCallDeclineByDefault.toString(),
                KEY_WHATSAPP_CALL_AUTO_REPLY_ENABLED to normalized.whatsappCallAutoReplyEnabled.toString(),
                KEY_BACKGROUND_KEEP_ALIVE_ENABLED to normalized.backgroundKeepAliveEnabled.toString(),
                KEY_DEFAULT_COUNTRY_CODE to normalized.defaultCountryCode,
                KEY_LAST_BACKUP_EXPORT_AT_MS to normalized.lastBackupExportAtMs.toString(),
                KEY_LAST_BACKUP_REMINDER_AT_MS to normalized.lastBackupReminderAtMs.toString()
            )
        ) { normalized }
    }

    private fun loadSnapshot(): QrfSettings = synchronized(lock) {
        QrfSettings(
            focusMode = readEnum(KEY_FOCUS_MODE, FocusMode.ALL),
            callMode = readEnum(KEY_CALL_MODE, CallMode.ALLOW_LIST_ONLY),
            appLockEnabled = readBoolean(KEY_APP_LOCK_ENABLED, false),
            flagSecureEnabled = readBoolean(KEY_FLAG_SECURE_ENABLED, true),
            retentionDays = readInt(KEY_RETENTION_DAYS, DEFAULT_RETENTION_DAYS).coerceAtLeast(1),
            dismissOriginalsGlobal = readBoolean(KEY_DISMISS_ORIGINALS_GLOBAL, false),
            allowAllSavedContacts = readBoolean(KEY_ALLOW_ALL_SAVED_CONTACTS, false),
            rejectInsteadOfSilenceDefault = readBoolean(KEY_REJECT_INSTEAD_OF_SILENCE, false),
            repeatCallerConfig = RepeatCallerConfig(
                enabled = readBoolean(KEY_REPEAT_CALLER_ENABLED, true),
                thresholdCalls = readInt(KEY_REPEAT_CALLER_THRESHOLD, 5).coerceAtLeast(1),
                windowMinutes = readInt(KEY_REPEAT_CALLER_WINDOW_MINUTES, 15).coerceAtLeast(1)
            ),
            autoSmsConfig = AutoSmsConfig(
                enabled = readBoolean(KEY_AUTO_SMS_ENABLED, false),
                template = readString(KEY_AUTO_SMS_TEMPLATE) ?: DEFAULT_AUTO_SMS_TEMPLATE,
                cooldownMinutes = readInt(KEY_AUTO_SMS_COOLDOWN_MINUTES, 30).coerceAtLeast(0)
            ),
            sitrepTime = readString(KEY_SITREP_TIME) ?: DEFAULT_SITREP_TIME,
            pinHash = readString(KEY_PIN_HASH),
            edgePanelEnabled = readBoolean(KEY_EDGE_PANEL_ENABLED, false),
            edgePanelOnRight = readBoolean(KEY_EDGE_PANEL_ON_RIGHT, true),
            edgePanelVerticalFraction = readFloat(
                KEY_EDGE_PANEL_VERTICAL_FRACTION,
                DEFAULT_EDGE_PANEL_VERTICAL_FRACTION
            ).coerceIn(0f, 1f),
            whatsappCallScreeningEnabled = readBoolean(KEY_WHATSAPP_CALL_SCREENING_ENABLED, true),
            whatsappCallDeclineByDefault = readBoolean(KEY_WHATSAPP_CALL_DECLINE_BY_DEFAULT, false),
            whatsappCallAutoReplyEnabled = readBoolean(KEY_WHATSAPP_CALL_AUTO_REPLY_ENABLED, false),
            backgroundKeepAliveEnabled = readBoolean(KEY_BACKGROUND_KEEP_ALIVE_ENABLED, true),
            defaultCountryCode = readString(KEY_DEFAULT_COUNTRY_CODE)
                ?.let(CountryCodeResolver::normalizeOverrideInput)
                ?: "",
            lastBackupExportAtMs = readLong(KEY_LAST_BACKUP_EXPORT_AT_MS, 0L).coerceAtLeast(0L),
            lastBackupReminderAtMs = readLong(KEY_LAST_BACKUP_REMINDER_AT_MS, 0L).coerceAtLeast(0L)
        )
    }

    private fun readString(key: String): String? {
        val encoded = store.getString(key) ?: return null
        return runCatching { cipher.decryptString(encoded) }
            .getOrElse { cause ->
                throw IllegalStateException("Failed to decrypt preference '$key'", cause)
            }
    }

    private fun readBoolean(key: String, default: Boolean): Boolean =
        readString(key)?.toBooleanStrictOrNull() ?: default

    private fun readInt(key: String, default: Int): Int =
        readString(key)?.toIntOrNull() ?: default

    private fun readLong(key: String, default: Long): Long =
        readString(key)?.toLongOrNull() ?: default

    private fun readFloat(key: String, default: Float): Float =
        readString(key)?.toFloatOrNull() ?: default

    private inline fun <reified T : Enum<T>> readEnum(key: String, default: T): T {
        val name = readString(key) ?: return default
        return enumValues<T>().firstOrNull { it.name == name } ?: default
    }

    private fun updateSettings(
        plainUpdates: Map<String, String?>,
        transform: (QrfSettings) -> QrfSettings
    ) {
        synchronized(lock) {
            val encryptedUpdates = plainUpdates.mapValues { (_, value) ->
                value?.let(cipher::encryptString)
            }
            store.writeAll(encryptedUpdates)
            _settings.value = transform(_settings.value)
        }
    }

    companion object {
        const val PREFS_NAME = "qrf_encrypted_prefs"
        const val DEFAULT_RETENTION_DAYS = 30
        const val DEFAULT_SITREP_TIME = "20:00"
        const val DEFAULT_AUTO_SMS_TEMPLATE = "I missed your call. Please send a message if urgent."
        const val DEFAULT_EDGE_PANEL_VERTICAL_FRACTION = 0.35f

        private val SITREP_TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

        fun isValidSitrepTime(value: String): Boolean = SITREP_TIME_REGEX.matches(value)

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
        private const val KEY_WHATSAPP_CALL_SCREENING_ENABLED = "whatsapp_call_screening_enabled"
        private const val KEY_WHATSAPP_CALL_DECLINE_BY_DEFAULT = "whatsapp_call_decline_by_default"
        private const val KEY_WHATSAPP_CALL_AUTO_REPLY_ENABLED = "whatsapp_call_auto_reply_enabled"
        private const val KEY_BACKGROUND_KEEP_ALIVE_ENABLED = "background_keep_alive_enabled"
        private const val KEY_DEFAULT_COUNTRY_CODE = "default_country_code"
        private const val KEY_LAST_BACKUP_EXPORT_AT_MS = "last_backup_export_at_ms"
        private const val KEY_LAST_BACKUP_REMINDER_AT_MS = "last_backup_reminder_at_ms"
    }
}
