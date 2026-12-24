package com.qrf.app.domain.triage

import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane

data class FocusDecision(
    val postQrfVipAlert: Boolean,
    val cancelOriginalOsNotification: Boolean,
    val redactLockscreen: Boolean
)

/**
 * Resolves notification alerting, OS cancellation, and lockscreen redaction behavior
 * for a triaged message under the active [FocusMode].
 */
object FocusDecisionEngine {

    fun decide(
        focusMode: FocusMode,
        triage: TriageResult,
        dismissOriginalSetting: Boolean,
        appLockEnabled: Boolean
    ): FocusDecision {
        val isAllowedByFocusMode = when (focusMode) {
            FocusMode.ALL -> true
            FocusMode.WORK_ONLY -> triage.messageLane == Lane.URGENT || triage.messageLane == Lane.WORK
            FocusMode.URGENT_ONLY -> triage.messageLane == Lane.URGENT
            FocusMode.SILENT -> false
        }

        val postQrfVipAlert = triage.isVipAlert
        val cancelOriginalOsNotification = dismissOriginalSetting || !isAllowedByFocusMode

        return FocusDecision(
            postQrfVipAlert = postQrfVipAlert,
            cancelOriginalOsNotification = cancelOriginalOsNotification,
            redactLockscreen = appLockEnabled
        )
    }
}
