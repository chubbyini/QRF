package com.qrf.app.domain.calls

import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig

data class ScreenResult(
    val decision: CallDecision,
    val shouldSendAutoSms: Boolean
)

/**
 * Pure-Kotlin call screening evaluator.
 * Enforces explicit block precedence, Repeat-Caller Breakthrough for non-blocked callers,
 * and Auto-SMS cooldown/exclusion rules.
 */
object CallScreener {
    private const val MILLIS_PER_MINUTE = 60_000L

    fun evaluate(
        rawNumber: String?,
        nowMs: Long,
        mode: CallMode,
        allowEntries: Set<String>,
        blockEntries: Map<String, Boolean>,
        isSavedContact: Boolean,
        allowAllSavedContacts: Boolean,
        recentNonBlockedCallTimestampsMs: List<Long>,
        lastAutoSmsSentAtMs: Long?,
        repeatConfig: RepeatCallerConfig,
        autoSmsConfig: AutoSmsConfig,
        defaultCountryCode: String = "+234",
        defaultRejectInsteadOfSilence: Boolean = false
    ): ScreenResult {
        val normalized = PhoneNormalizer.normalize(rawNumber, defaultCountryCode)

        val blockRejectFlag = if (normalized != null) {
            findBlockRejectFlag(normalized, blockEntries, defaultCountryCode)
        } else {
            null
        }
        if (blockRejectFlag != null) {
            val decision = if (blockRejectFlag || defaultRejectInsteadOfSilence) {
                CallDecision.REJECTED
            } else {
                CallDecision.SILENCED
            }
            return ScreenResult(decision = decision, shouldSendAutoSms = false)
        }

        val repeatBreakthrough = isRepeatBreakthrough(
            normalizedNumber = normalized,
            nowMs = nowMs,
            recentNonBlockedCallTimestampsMs = recentNonBlockedCallTimestampsMs,
            repeatConfig = repeatConfig
        )

        val screenedResult = {
            val decision = if (defaultRejectInsteadOfSilence) {
                CallDecision.REJECTED
            } else {
                CallDecision.SILENCED
            }
            val shouldSendAutoSms = isAutoSmsEligible(
                rawNumber = rawNumber,
                normalizedNumber = normalized,
                nowMs = nowMs,
                lastAutoSmsSentAtMs = lastAutoSmsSentAtMs,
                autoSmsConfig = autoSmsConfig
            )
            ScreenResult(decision = decision, shouldSendAutoSms = shouldSendAutoSms)
        }

        return when (mode) {
            CallMode.ALLOW_LIST_ONLY -> {
                val allowed = (normalized != null && isInAllowList(normalized, allowEntries, defaultCountryCode)) ||
                    (allowAllSavedContacts && isSavedContact)
                when {
                    allowed -> ScreenResult(CallDecision.ALLOWED_ALLOWLIST, shouldSendAutoSms = false)
                    repeatBreakthrough -> ScreenResult(CallDecision.ALLOWED_REPEAT, shouldSendAutoSms = false)
                    else -> screenedResult()
                }
            }
            CallMode.BLOCK_LIST -> ScreenResult(CallDecision.ALLOWED_ALLOWLIST, shouldSendAutoSms = false)
            CallMode.SILENCE_ALL -> {
                if (repeatBreakthrough) {
                    ScreenResult(CallDecision.ALLOWED_REPEAT, shouldSendAutoSms = false)
                } else {
                    screenedResult()
                }
            }
        }
    }

    private fun isRepeatBreakthrough(
        normalizedNumber: String?,
        nowMs: Long,
        recentNonBlockedCallTimestampsMs: List<Long>,
        repeatConfig: RepeatCallerConfig
    ): Boolean {
        if (!repeatConfig.enabled || normalizedNumber == null) return false
        if (repeatConfig.thresholdCalls < 1 || repeatConfig.windowMinutes < 1) return false

        val windowStartMs = nowMs - repeatConfig.windowMinutes.toLong() * MILLIS_PER_MINUTE
        val priorCallsInWindow = recentNonBlockedCallTimestampsMs.count { ts -> ts in windowStartMs..nowMs }
        return (priorCallsInWindow + 1) >= repeatConfig.thresholdCalls
    }

    private fun isAutoSmsEligible(
        rawNumber: String?,
        normalizedNumber: String?,
        nowMs: Long,
        lastAutoSmsSentAtMs: Long?,
        autoSmsConfig: AutoSmsConfig
    ): Boolean {
        if (!autoSmsConfig.enabled || autoSmsConfig.template.isBlank()) return false
        if (normalizedNumber == null || PhoneNormalizer.isShortcodeOrPrivate(rawNumber)) return false
        if (lastAutoSmsSentAtMs == null) return true

        val cooldownMs = autoSmsConfig.cooldownMinutes.coerceAtLeast(0).toLong() * MILLIS_PER_MINUTE
        if (cooldownMs == 0L) return true
        return (nowMs - lastAutoSmsSentAtMs) >= cooldownMs
    }

    private fun isInAllowList(
        normalizedNumber: String,
        allowEntries: Set<String>,
        defaultCountryCode: String
    ): Boolean {
        if (normalizedNumber in allowEntries) return true
        return allowEntries.any { entry ->
            PhoneNormalizer.normalize(entry, defaultCountryCode) == normalizedNumber
        }
    }

    private fun findBlockRejectFlag(
        normalizedNumber: String,
        blockEntries: Map<String, Boolean>,
        defaultCountryCode: String
    ): Boolean? {
        var matched = false
        var reject = false
        val direct = blockEntries[normalizedNumber]
        if (direct != null) {
            matched = true
            reject = direct
        }
        for ((entry, entryReject) in blockEntries) {
            if (entry == normalizedNumber) continue
            if (PhoneNormalizer.normalize(entry, defaultCountryCode) == normalizedNumber) {
                matched = true
                reject = reject || entryReject
            }
        }
        return if (matched) reject else null
    }
}
