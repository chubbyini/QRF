package com.qrf.app.domain.calls

import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig

data class CallRuleEntry(
    val normalizedNumber: String,
    val displayName: String,
    val rejectInsteadOfSilence: Boolean = false
)

/**
 * Pure-Kotlin WhatsApp call screening evaluator.
 * Matches Allow/Block entries by either normalized phone number or case-insensitive
 * display name, enforces block precedence, and applies 5-in-15-min repeat breakthrough
 * for non-blocked callers.
 */
object WhatsAppCallScreener {
    private const val MILLIS_PER_MINUTE = 60_000L

    fun evaluate(
        call: DetectedWhatsAppCall,
        nowMs: Long,
        mode: CallMode,
        allowEntries: List<CallRuleEntry>,
        blockEntries: List<CallRuleEntry>,
        isSavedContact: Boolean,
        allowAllSavedContacts: Boolean,
        recentNonBlockedCallTimestampsMs: List<Long>,
        repeatConfig: RepeatCallerConfig,
        declineByDefault: Boolean,
        defaultCountryCode: String = "+234"
    ): CallDecision {
        val matchingBlocks = blockEntries.filter { entry ->
            matchesEntry(call, entry, defaultCountryCode)
        }
        if (matchingBlocks.isNotEmpty()) {
            return if (matchingBlocks.any { it.rejectInsteadOfSilence } || declineByDefault) {
                CallDecision.REJECTED
            } else {
                CallDecision.SILENCED
            }
        }

        val repeatBreakthrough = isRepeatBreakthrough(
            nowMs = nowMs,
            recentNonBlockedCallTimestampsMs = recentNonBlockedCallTimestampsMs,
            repeatConfig = repeatConfig
        )
        val screenedDecision = if (declineByDefault) CallDecision.REJECTED else CallDecision.SILENCED

        return when (mode) {
            CallMode.ALLOW_LIST_ONLY -> {
                val allowed = allowEntries.any { matchesEntry(call, it, defaultCountryCode) } ||
                    (allowAllSavedContacts && isSavedContact)
                when {
                    allowed -> CallDecision.ALLOWED_ALLOWLIST
                    repeatBreakthrough -> CallDecision.ALLOWED_REPEAT
                    else -> screenedDecision
                }
            }
            CallMode.BLOCK_LIST -> CallDecision.ALLOWED_ALLOWLIST
            CallMode.SILENCE_ALL -> {
                if (repeatBreakthrough) CallDecision.ALLOWED_REPEAT else screenedDecision
            }
        }
    }

    internal fun matchesEntry(
        call: DetectedWhatsAppCall,
        entry: CallRuleEntry,
        defaultCountryCode: String
    ): Boolean {
        val phoneMatch = call.normalizedPhone != null &&
            PhoneNormalizer.normalize(entry.normalizedNumber, defaultCountryCode) == call.normalizedPhone
        if (phoneMatch) return true

        val entryName = WhatsAppCallDetector.normalizeDisplayName(entry.displayName)
        val callerName = WhatsAppCallDetector.normalizeDisplayName(call.callerTitle)
        return entryName.isNotEmpty() && entryName == callerName
    }

    private fun isRepeatBreakthrough(
        nowMs: Long,
        recentNonBlockedCallTimestampsMs: List<Long>,
        repeatConfig: RepeatCallerConfig
    ): Boolean {
        if (!repeatConfig.enabled || repeatConfig.thresholdCalls < 1 || repeatConfig.windowMinutes < 1) {
            return false
        }
        val windowStartMs = nowMs - repeatConfig.windowMinutes.toLong() * MILLIS_PER_MINUTE
        val priorCallsInWindow = recentNonBlockedCallTimestampsMs.count { ts -> ts in windowStartMs..nowMs }
        return (priorCallsInWindow + 1) >= repeatConfig.thresholdCalls
    }
}
