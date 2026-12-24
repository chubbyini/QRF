package com.qrf.app.ui

import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.CallRepository
import com.qrf.app.domain.calls.PhoneNormalizer
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CallsUiState(
    val callMode: CallMode = CallMode.ALLOW_LIST_ONLY,
    val allowAllSavedContacts: Boolean = false,
    val defaultRejectInsteadOfSilence: Boolean = false,
    val repeatConfig: RepeatCallerConfig = RepeatCallerConfig(),
    val autoSmsConfig: AutoSmsConfig = AutoSmsConfig(
        enabled = false,
        template = QrfPreferences.DEFAULT_AUTO_SMS_TEMPLATE,
        cooldownMinutes = 30
    ),
    val allowEntries: List<CallEntryEntity> = emptyList(),
    val blockEntries: List<CallEntryEntity> = emptyList(),
    val callLog: List<CallLogEntity> = emptyList()
)

/**
 * Pure-Kotlin state holder for the Calls screen.
 * Exposes live screening policies, Allow/Block lists, Repeat-Caller & Auto-SMS config,
 * and the chronological screened-call log.
 */
class CallsViewModel(
    private val repository: CallRepository,
    private val preferences: QrfPreferences,
    scope: CoroutineScope,
    private val mutationScope: CoroutineScope = scope
) {
    val uiState: StateFlow<CallsUiState> = combine(
        repository.observeEntries(),
        repository.observeCallLog(),
        preferences.settings
    ) { entries, logs, settings ->
        CallsUiState(
            callMode = settings.callMode,
            allowAllSavedContacts = settings.allowAllSavedContacts,
            defaultRejectInsteadOfSilence = settings.rejectInsteadOfSilenceDefault,
            repeatConfig = settings.repeatCallerConfig,
            autoSmsConfig = settings.autoSmsConfig,
            allowEntries = entries.filter { it.listType == CallListType.ALLOW },
            blockEntries = entries.filter { it.listType == CallListType.BLOCK },
            callLog = logs.sortedWith(
                compareByDescending<CallLogEntity> { it.calledAt }.thenByDescending { it.id }
            )
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = CallsUiState(
            callMode = preferences.settings.value.callMode,
            allowAllSavedContacts = preferences.settings.value.allowAllSavedContacts,
            defaultRejectInsteadOfSilence = preferences.settings.value.rejectInsteadOfSilenceDefault,
            repeatConfig = preferences.settings.value.repeatCallerConfig,
            autoSmsConfig = preferences.settings.value.autoSmsConfig
        )
    )

    fun setCallMode(mode: CallMode) {
        preferences.callMode = mode
    }

    fun setAllowAllSavedContacts(enabled: Boolean) {
        preferences.allowAllSavedContacts = enabled
    }

    fun setDefaultRejectInsteadOfSilence(rejectInsteadOfSilence: Boolean) {
        preferences.rejectInsteadOfSilenceDefault = rejectInsteadOfSilence
    }

    fun updateRepeatConfig(
        enabled: Boolean,
        thresholdCalls: Int,
        windowMinutes: Int
    ) {
        if (thresholdCalls < 1 || windowMinutes < 1) return
        preferences.repeatCallerConfig = RepeatCallerConfig(
            enabled = enabled,
            thresholdCalls = thresholdCalls,
            windowMinutes = windowMinutes
        )
    }

    fun updateRepeatConfig(config: RepeatCallerConfig) {
        updateRepeatConfig(
            enabled = config.enabled,
            thresholdCalls = config.thresholdCalls,
            windowMinutes = config.windowMinutes
        )
    }

    fun updateAutoSmsConfig(
        enabled: Boolean,
        template: String,
        cooldownMinutes: Int
    ) {
        if (cooldownMinutes < 0) return
        preferences.autoSmsConfig = AutoSmsConfig(
            enabled = enabled,
            template = template.trim(),
            cooldownMinutes = cooldownMinutes
        )
    }

    fun updateAutoSmsConfig(config: AutoSmsConfig) {
        updateAutoSmsConfig(
            enabled = config.enabled,
            template = config.template,
            cooldownMinutes = config.cooldownMinutes
        )
    }

    fun addCallEntry(
        rawNumber: String,
        displayName: String,
        listType: CallListType,
        rejectInsteadOfSilence: Boolean = false
    ): Boolean {
        val normalized = PhoneNormalizer.normalize(rawNumber) ?: return false
        mutationScope.launch {
            repository.addEntry(
                rawNumber = normalized,
                displayName = displayName.trim(),
                listType = listType,
                rejectInsteadOfSilence = rejectInsteadOfSilence
            )
        }
        return true
    }

    fun removeCallEntry(id: Long) {
        mutationScope.launch {
            repository.deleteEntry(id)
        }
    }
}
