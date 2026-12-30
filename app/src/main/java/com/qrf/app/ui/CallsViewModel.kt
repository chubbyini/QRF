package com.qrf.app.ui

import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.CallRepository
import com.qrf.app.domain.calls.CountryCodeResolver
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
    val whatsappCallScreeningEnabled: Boolean = true,
    val whatsappCallDeclineByDefault: Boolean = false,
    val whatsappCallAutoReplyEnabled: Boolean = false,
    val repeatConfig: RepeatCallerConfig = RepeatCallerConfig(),
    val autoSmsConfig: AutoSmsConfig = AutoSmsConfig(
        enabled = false,
        template = QrfPreferences.DEFAULT_AUTO_SMS_TEMPLATE,
        cooldownMinutes = 30
    ),
    val allowEntries: List<CallEntryEntity> = emptyList(),
    val blockEntries: List<CallEntryEntity> = emptyList(),
    val callLog: List<CallLogEntity> = emptyList(),
    val configuredCountryCode: String = "",
    val effectiveCountryCode: String = CountryCodeResolver.DEFAULT_DIAL_CODE
)

sealed interface AddCallEntryResult {
    data class Added(
        val id: Long,
        val normalizedNumber: String,
        val listType: CallListType,
        val blockPrecedenceWarning: Boolean = false
    ) : AddCallEntryResult

    data class Duplicate(
        val normalizedNumber: String,
        val listType: CallListType
    ) : AddCallEntryResult

    data object InvalidNumber : AddCallEntryResult
}

sealed interface AutoSmsUpdateResult {
    data object Saved : AutoSmsUpdateResult
    data object BlankTemplateWhenEnabled : AutoSmsUpdateResult
    data object InvalidCooldown : AutoSmsUpdateResult
}

/**
 * Pure-Kotlin state holder for the Calls screen.
 * Exposes live screening policies, Allow/Block lists, Repeat-Caller & Auto-SMS config,
 * and the chronological screened-call log.
 */
class CallsViewModel(
    private val repository: CallRepository,
    private val preferences: QrfPreferences,
    private val scope: CoroutineScope,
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
            whatsappCallScreeningEnabled = settings.whatsappCallScreeningEnabled,
            whatsappCallDeclineByDefault = settings.whatsappCallDeclineByDefault,
            whatsappCallAutoReplyEnabled = settings.whatsappCallAutoReplyEnabled,
            repeatConfig = settings.repeatCallerConfig,
            autoSmsConfig = settings.autoSmsConfig,
            allowEntries = entries.filter { it.listType == CallListType.ALLOW },
            blockEntries = entries.filter { it.listType == CallListType.BLOCK },
            callLog = logs.sortedWith(
                compareByDescending<CallLogEntity> { it.calledAt }.thenByDescending { it.id }
            ),
            configuredCountryCode = settings.defaultCountryCode,
            effectiveCountryCode = repository.resolveEffectiveCountryCode(settings.defaultCountryCode)
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = CallsUiState(
            callMode = preferences.settings.value.callMode,
            allowAllSavedContacts = preferences.settings.value.allowAllSavedContacts,
            defaultRejectInsteadOfSilence = preferences.settings.value.rejectInsteadOfSilenceDefault,
            whatsappCallScreeningEnabled = preferences.settings.value.whatsappCallScreeningEnabled,
            whatsappCallDeclineByDefault = preferences.settings.value.whatsappCallDeclineByDefault,
            whatsappCallAutoReplyEnabled = preferences.settings.value.whatsappCallAutoReplyEnabled,
            repeatConfig = preferences.settings.value.repeatCallerConfig,
            autoSmsConfig = preferences.settings.value.autoSmsConfig,
            configuredCountryCode = preferences.settings.value.defaultCountryCode,
            effectiveCountryCode = repository.resolveEffectiveCountryCode(preferences.settings.value.defaultCountryCode)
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

    fun setWhatsappCallScreeningEnabled(enabled: Boolean) {
        preferences.whatsappCallScreeningEnabled = enabled
    }

    fun setWhatsappCallDeclineByDefault(decline: Boolean) {
        preferences.whatsappCallDeclineByDefault = decline
    }

    fun setWhatsAppCallAutoReplyEnabled(enabled: Boolean) {
        preferences.whatsappCallAutoReplyEnabled = enabled
    }

    fun setDefaultCountryCode(raw: String): Boolean {
        val normalized = CountryCodeResolver.normalizeOverrideInput(raw) ?: return false
        preferences.defaultCountryCode = normalized
        return true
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
    ): AutoSmsUpdateResult {
        if (cooldownMinutes < 0) return AutoSmsUpdateResult.InvalidCooldown
        val trimmedTemplate = template.trim()
        if (enabled && trimmedTemplate.isEmpty()) {
            return AutoSmsUpdateResult.BlankTemplateWhenEnabled
        }
        preferences.autoSmsConfig = AutoSmsConfig(
            enabled = enabled,
            template = trimmedTemplate,
            cooldownMinutes = cooldownMinutes
        )
        return AutoSmsUpdateResult.Saved
    }

    fun updateAutoSmsConfig(config: AutoSmsConfig): AutoSmsUpdateResult =
        updateAutoSmsConfig(
            enabled = config.enabled,
            template = config.template,
            cooldownMinutes = config.cooldownMinutes
        )

    fun addCallEntry(
        rawNumber: String,
        displayName: String,
        listType: CallListType,
        rejectInsteadOfSilence: Boolean = false,
        onResult: (AddCallEntryResult) -> Unit = {}
    ) {
        val defaultCountryCode = repository.resolveEffectiveCountryCode()
        val normalized = PhoneNormalizer.normalize(rawNumber, defaultCountryCode)
        if (normalized == null) {
            onResult(AddCallEntryResult.InvalidNumber)
            return
        }
        mutationScope.launch {
            val insertedId = repository.addEntry(
                rawNumber = normalized,
                displayName = displayName.trim(),
                listType = listType,
                rejectInsteadOfSilence = rejectInsteadOfSilence
            )
            val result = if (insertedId == null) {
                AddCallEntryResult.Duplicate(
                    normalizedNumber = normalized,
                    listType = listType
                )
            } else {
                val blockPrecedenceWarning = listType == CallListType.ALLOW &&
                    normalized in repository.refreshSnapshot().blockEntries
                AddCallEntryResult.Added(
                    id = insertedId,
                    normalizedNumber = normalized,
                    listType = listType,
                    blockPrecedenceWarning = blockPrecedenceWarning
                )
            }
            scope.launch { onResult(result) }
        }
    }

    fun removeCallEntry(id: Long) {
        mutationScope.launch {
            repository.deleteEntry(id)
        }
    }
}
