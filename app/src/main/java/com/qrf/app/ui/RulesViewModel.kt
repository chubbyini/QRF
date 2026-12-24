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
    val appLockEnabled: Boolean = false,
    val flagSecureEnabled: Boolean = true,
    val pinConfigured: Boolean = false,
    val isSavingPin: Boolean = false,
    val edgePanelEnabled: Boolean = false,
    val edgePanelOnRight: Boolean = true,
    val edgePanelVerticalFraction: Float = QrfPreferences.DEFAULT_EDGE_PANEL_VERTICAL_FRACTION,
    val focusMode: FocusMode = FocusMode.ALL,
    val dismissOriginalsGlobal: Boolean = false,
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
    private val mutationScope: CoroutineScope = scope
) {
    private val isSavingPinFlow = MutableStateFlow(false)

    val uiState: StateFlow<RulesUiState> = combine(
        repository.observeSourceAccounts(),
        repository.observeTriageRules(),
        preferences.settings,
        healthStatus,
        isSavingPinFlow
    ) { accounts, rules, settings, health, savingPin ->
        RulesUiState(
            captureAppCount = accounts.count { it.captureEnabled },
            urgentRuleCount = rules.count { it.enabled && it.lane == Lane.URGENT },
            workRuleCount = rules.count { it.enabled && it.lane == Lane.WORK },
            noiseAppCount = rules.count {
                it.enabled && it.lane == Lane.NOISE && it.matchType == MatchType.APP_SOURCE
            },
            noiseRuleCount = rules.count { it.enabled && it.lane == Lane.NOISE },
            retentionDays = settings.retentionDays,
            appLockEnabled = settings.appLockEnabled,
            flagSecureEnabled = settings.flagSecureEnabled,
            pinConfigured = !settings.pinHash.isNullOrBlank(),
            isSavingPin = savingPin,
            edgePanelEnabled = settings.edgePanelEnabled,
            edgePanelOnRight = settings.edgePanelOnRight,
            edgePanelVerticalFraction = settings.edgePanelVerticalFraction,
            focusMode = settings.focusMode,
            dismissOriginalsGlobal = settings.dismissOriginalsGlobal,
            healthStatus = health,
            sourceAccounts = accounts,
            triageRules = rules
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = RulesUiState(
            retentionDays = preferences.settings.value.retentionDays,
            appLockEnabled = preferences.settings.value.appLockEnabled,
            flagSecureEnabled = preferences.settings.value.flagSecureEnabled,
            pinConfigured = !preferences.settings.value.pinHash.isNullOrBlank(),
            edgePanelEnabled = preferences.settings.value.edgePanelEnabled,
            edgePanelOnRight = preferences.settings.value.edgePanelOnRight,
            edgePanelVerticalFraction = preferences.settings.value.edgePanelVerticalFraction,
            focusMode = preferences.settings.value.focusMode,
            dismissOriginalsGlobal = preferences.settings.value.dismissOriginalsGlobal,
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

    fun refreshHealth() {
        onRefreshHealth()
    }

    fun eraseAllHistory() {
        mutationScope.launch {
            repository.eraseAllHistory()
        }
    }

    private fun defaultPriorityFor(lane: Lane): Int = when (lane) {
        Lane.URGENT -> 10
        Lane.WORK -> 5
        Lane.NOISE -> 0
        Lane.DEFAULT -> 0
    }
}
