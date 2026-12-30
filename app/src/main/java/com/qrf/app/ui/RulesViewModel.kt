package com.qrf.app.ui

import com.qrf.app.capture.HealthStatus
import com.qrf.app.data.db.SourceAccountEntity
import com.qrf.app.data.db.TriageRuleEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.ui.lock.PinHasher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RulesUiState(
    val captureAppCount: Int = 0,
    val urgentRuleCount: Int = 0,
    val workRuleCount: Int = 0,
    val noiseAppCount: Int = 0,
    val noiseRuleCount: Int = 0,
    val retentionDays: Int = QrfPreferences.DEFAULT_RETENTION_DAYS,
    val sitrepTime: String = QrfPreferences.DEFAULT_SITREP_TIME,
    val appLockEnabled: Boolean = false,
    val flagSecureEnabled: Boolean = true,
    val pinConfigured: Boolean = false,
    val isSavingPin: Boolean = false,
    val backupInProgress: Boolean = false,
    val backupStatusMessage: String? = null,
    val backupErrorMessage: String? = null,
    val edgePanelEnabled: Boolean = false,
    val edgePanelOnRight: Boolean = true,
    val edgePanelVerticalFraction: Float = QrfPreferences.DEFAULT_EDGE_PANEL_VERTICAL_FRACTION,
    val focusMode: FocusMode = FocusMode.ALL,
    val dismissOriginalsGlobal: Boolean = false,
    val whatsappCallScreeningEnabled: Boolean = true,
    val backgroundKeepAliveEnabled: Boolean = true,
    val healthStatus: HealthStatus = HealthStatus(
        listenerConnected = false,
        callScreeningHeld = false,
        batteryExempt = false
    ),
    val sourceAccounts: List<SourceAccountEntity> = emptyList(),
    val triageRules: List<TriageRuleEntity> = emptyList()
)

/**
 * Pure-Kotlin state holder for the Rules screen. Exposes live counts for Capture apps,
 * Urgent/Work rules, Noise apps, retention, App Lock, and HealthStatus.
 */
class RulesViewModel(
    private val repository: MessageRepository,
    private val preferences: QrfPreferences,
    healthStatus: StateFlow<HealthStatus>,
    private val onRefreshHealth: () -> Unit,
    scope: CoroutineScope,
    private val mutationScope: CoroutineScope = scope,
    private val onSitrepTimeChanged: (String) -> Unit = {},
    private val onRunSitrepNow: (suspend () -> Result<String>)? = null,
    private val onHistoryErased: () -> Unit = {},
    private val onBackupNoticeChanged: (String?, String?) -> Unit = { _, _ -> },
    initialBackupStatusMessage: String? = null,
    initialBackupErrorMessage: String? = null
) {
    private val isSavingPinFlow = MutableStateFlow(false)
    private data class BackupUiState(
        val inProgress: Boolean = false,
        val statusMessage: String? = null,
        val errorMessage: String? = null
    )
    private val backupStateFlow = MutableStateFlow(
        BackupUiState(
            statusMessage = initialBackupStatusMessage,
            errorMessage = initialBackupErrorMessage
        )
    )

    private data class CoreRulesData(
        val accounts: List<SourceAccountEntity>,
        val rules: List<TriageRuleEntity>,
        val settings: com.qrf.app.data.prefs.QrfSettings,
        val health: HealthStatus
    )

    val uiState: StateFlow<RulesUiState> = combine(
        combine(
            repository.observeSourceAccounts(),
            repository.observeTriageRules(),
            preferences.settings,
            healthStatus,
            ::CoreRulesData
        ),
        isSavingPinFlow,
        backupStateFlow
    ) { core, savingPin, backup ->
        val accounts = core.accounts
        val rules = core.rules
        val settings = core.settings
        val health = core.health
        RulesUiState(
            captureAppCount = accounts.count { it.captureEnabled },
            urgentRuleCount = rules.count { it.enabled && it.lane == Lane.URGENT },
            workRuleCount = rules.count { it.enabled && it.lane == Lane.WORK },
            noiseAppCount = rules.count {
                it.enabled && it.lane == Lane.NOISE && it.matchType == MatchType.APP_SOURCE
            },
            noiseRuleCount = rules.count { it.enabled && it.lane == Lane.NOISE },
            retentionDays = settings.retentionDays,
            sitrepTime = settings.sitrepTime,
            appLockEnabled = settings.appLockEnabled,
            flagSecureEnabled = settings.flagSecureEnabled,
            pinConfigured = !settings.pinHash.isNullOrBlank(),
            isSavingPin = savingPin,
            backupInProgress = backup.inProgress,
            backupStatusMessage = backup.statusMessage,
            backupErrorMessage = backup.errorMessage,
            edgePanelEnabled = settings.edgePanelEnabled,
            edgePanelOnRight = settings.edgePanelOnRight,
            edgePanelVerticalFraction = settings.edgePanelVerticalFraction,
            focusMode = settings.focusMode,
            dismissOriginalsGlobal = settings.dismissOriginalsGlobal,
            whatsappCallScreeningEnabled = settings.whatsappCallScreeningEnabled,
            backgroundKeepAliveEnabled = settings.backgroundKeepAliveEnabled,
            healthStatus = health,
            sourceAccounts = accounts,
            triageRules = rules
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = RulesUiState(
            retentionDays = preferences.settings.value.retentionDays,
            sitrepTime = preferences.settings.value.sitrepTime,
            appLockEnabled = preferences.settings.value.appLockEnabled,
            flagSecureEnabled = preferences.settings.value.flagSecureEnabled,
            pinConfigured = !preferences.settings.value.pinHash.isNullOrBlank(),
            backupStatusMessage = initialBackupStatusMessage,
            backupErrorMessage = initialBackupErrorMessage,
            edgePanelEnabled = preferences.settings.value.edgePanelEnabled,
            edgePanelOnRight = preferences.settings.value.edgePanelOnRight,
            edgePanelVerticalFraction = preferences.settings.value.edgePanelVerticalFraction,
            focusMode = preferences.settings.value.focusMode,
            dismissOriginalsGlobal = preferences.settings.value.dismissOriginalsGlobal,
            whatsappCallScreeningEnabled = preferences.settings.value.whatsappCallScreeningEnabled,
            backgroundKeepAliveEnabled = preferences.settings.value.backgroundKeepAliveEnabled,
            healthStatus = healthStatus.value
        )
    )

    fun saveTriageRule(
        id: Long = 0L,
        lane: Lane,
        matchType: MatchType,
        pattern: String,
        isVip: Boolean,
        enabled: Boolean = true,
        priority: Int = defaultPriorityFor(lane)
    ) {
        val cleaned = pattern.trim()
        if (cleaned.isEmpty()) return
        mutationScope.launch {
            repository.saveTriageRule(
                TriageRuleEntity(
                    id = id,
                    lane = lane,
                    matchType = matchType,
                    pattern = cleaned,
                    isVip = isVip,
                    enabled = enabled,
                    priority = priority
                )
            )
        }
    }

    fun toggleTriageRule(rule: TriageRuleEntity, enabled: Boolean) {
        mutationScope.launch {
            repository.saveTriageRule(rule.copy(enabled = enabled))
        }
    }

    fun deleteTriageRule(id: Long) {
        mutationScope.launch {
            repository.deleteTriageRule(id)
        }
    }

    fun addSourceAccount(
        packageName: String,
        profileId: Int = 0,
        label: String = "",
        badge: String = ""
    ) {
        val cleanedPackage = packageName.trim()
        if (cleanedPackage.isEmpty()) return
        mutationScope.launch {
            repository.upsertSourceAccount(
                packageName = cleanedPackage,
                profileId = profileId,
                label = label,
                badge = badge,
                captureEnabled = true,
                dismissOriginal = false
            )
        }
    }

    fun setSourceAccountCapture(
        account: SourceAccountEntity,
        enabled: Boolean,
        wipeHistory: Boolean = false
    ) {
        mutationScope.launch {
            repository.setSourceAccountCapture(
                account = account,
                enabled = enabled,
                wipeHistory = wipeHistory
            )
        }
    }

    fun setSourceAccountDismissOriginal(account: SourceAccountEntity, dismissOriginal: Boolean) {
        mutationScope.launch {
            repository.updateSourceAccount(account.copy(dismissOriginal = dismissOriginal))
        }
    }

    fun setDismissOriginalsGlobal(enabled: Boolean) {
        preferences.dismissOriginalsGlobal = enabled
    }

    fun setFocusMode(mode: FocusMode) {
        preferences.focusMode = mode
    }

    fun setRetentionDays(days: Int) {
        if (days >= 1) {
            preferences.retentionDays = days
        }
    }

    fun setSitrepTime(time: String) {
        val cleaned = time.trim()
        if (!QrfPreferences.isValidSitrepTime(cleaned)) return
        preferences.sitrepTime = cleaned
        onSitrepTimeChanged(cleaned)
    }

    fun triggerSitrepNow() {
        val runner = onRunSitrepNow ?: return
        if (backupStateFlow.value.inProgress) return
        mutationScope.launch {
            runner()
                .onSuccess { message ->
                    setBackupNotice(status = message, error = null)
                }
                .onFailure { err ->
                    setBackupNotice(status = null, error = err.message ?: "Unable to generate Daily SITREP")
                }
        }
    }

    fun runBackupExport(
        passphrase: CharArray,
        action: suspend (CharArray) -> Result<String>
    ) {
        val copy = passphrase.copyOf()
        if (backupStateFlow.value.inProgress) {
            copy.fill('\u0000')
            return
        }
        backupStateFlow.value = BackupUiState(inProgress = true)
        onBackupNoticeChanged(null, null)
        mutationScope.launch {
            try {
                action(copy)
                    .onSuccess { msg ->
                        setBackupNotice(status = msg, error = null)
                    }
                    .onFailure { err ->
                        setBackupNotice(status = null, error = err.message ?: "Backup export failed")
                    }
            } finally {
                copy.fill('\u0000')
            }
        }
    }

    fun runBackupRestore(
        passphrase: CharArray,
        action: suspend (CharArray) -> Result<String>
    ) {
        val copy = passphrase.copyOf()
        if (backupStateFlow.value.inProgress) {
            copy.fill('\u0000')
            return
        }
        backupStateFlow.value = BackupUiState(inProgress = true)
        onBackupNoticeChanged(null, null)
        mutationScope.launch {
            try {
                action(copy)
                    .onSuccess { msg ->
                        setBackupNotice(status = msg, error = null)
                    }
                    .onFailure { err ->
                        setBackupNotice(
                            status = null,
                            error = err.message ?: "Backup restore failed. Live data was not changed."
                        )
                    }
            } finally {
                copy.fill('\u0000')
            }
        }
    }

    fun clearBackupNotice() {
        setBackupNotice(status = null, error = null)
    }

    private fun setBackupNotice(status: String?, error: String?) {
        backupStateFlow.value = BackupUiState(
            inProgress = false,
            statusMessage = status,
            errorMessage = error
        )
        onBackupNoticeChanged(status, error)
    }

    fun setAppLockEnabled(enabled: Boolean) {
        preferences.appLockEnabled = enabled
    }

    fun setFlagSecureEnabled(enabled: Boolean) {
        preferences.flagSecureEnabled = enabled
    }

    fun setAppLockPin(pin: String) {
        val cleaned = pin.trim()
        if (cleaned.length < 4 || !cleaned.all(Char::isDigit) || isSavingPinFlow.value) return
        isSavingPinFlow.value = true
        mutationScope.launch {
            try {
                val hashed = withContext(Dispatchers.Default) {
                    PinHasher.hash(cleaned)
                }
                preferences.pinHash = hashed
            } finally {
                isSavingPinFlow.value = false
            }
        }
    }

    fun clearAppLockPin() {
        preferences.pinHash = null
    }

    fun setEdgePanelEnabled(enabled: Boolean) {
        preferences.edgePanelEnabled = enabled
    }

    fun setEdgePanelOnRight(onRight: Boolean) {
        preferences.edgePanelOnRight = onRight
    }

    fun setEdgePanelVerticalFraction(fraction: Float) {
        preferences.edgePanelVerticalFraction = fraction.coerceIn(0f, 1f)
    }

    fun setBackgroundKeepAliveEnabled(enabled: Boolean) {
        preferences.backgroundKeepAliveEnabled = enabled
    }

    fun refreshHealth() {
        onRefreshHealth()
    }

    fun eraseAllHistory() {
        mutationScope.launch {
            repository.eraseAllHistory()
            onHistoryErased()
        }
    }

    private fun defaultPriorityFor(lane: Lane): Int = when (lane) {
        Lane.URGENT -> 10
        Lane.WORK -> 5
        Lane.NOISE -> 0
        Lane.DEFAULT -> 0
    }
}
