package com.qrf.app.capture

import android.content.pm.ApplicationInfo
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.TelecomManager
import android.util.Log
import com.qrf.app.QrfApplication
import com.qrf.app.domain.model.CallDecision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fail-open cellular call screening service.
 * Guarantees `respondToCall` fires exactly once within `< 200 ms`; on any timeout
 * or error the call rings normally (`FAIL_OPEN`) and no Auto-SMS is dispatched.
 */
class QrfCallScreeningService : CallScreeningService() {

    private val isDebuggable: Boolean
        get() = ((applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onScreenCall(callDetails: Call.Details) {
        if (callDetails.callDirection == Call.Details.DIRECTION_OUTGOING) {
            respondToCall(callDetails, buildAllowResponse())
            return
        }

        val app = application as? QrfApplication
        if (app == null) {
            respondToCall(callDetails, buildAllowResponse())
            return
        }

        val container = app.container
        val callRepository = container.callRepository
        val smsReplyGateway = container.smsReplyGateway
        val rawNumber = extractRawNumber(callDetails)
        val calledAtMs = System.currentTimeMillis()

        screenWithFailOpenGuard(
            scope = container.backgroundScope,
            timeoutMs = SCREEN_TIMEOUT_MS,
            evaluate = { callRepository.screenCall(rawNumber = rawNumber, nowMs = calledAtMs) },
            decisionOf = { it.result.decision },
            onRespond = { decision ->
                respondToCall(callDetails, toCallResponse(decision))
            },
            onAccepted = { outcome ->
                container.backgroundScope.launch {
                    var logged = false
                    try {
                        val logId = callRepository.recordScreenedCall(outcome)
                        logged = true
                        if (outcome.reservedAutoSms && outcome.normalizedNumber != null) {
                            smsReplyGateway.sendAsync(
                                normalizedNumber = outcome.normalizedNumber,
                                message = outcome.autoSmsTemplate
                            ) { sent ->
                                container.backgroundScope.launch {
                                    callRepository.completeAutoSmsAttempt(
                                        logId = logId,
                                        normalizedNumber = outcome.normalizedNumber,
                                        reservedAtMs = outcome.calledAtMs,
                                        sent = sent
                                    )
                                }
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        if (!logged) {
                            callRepository.releaseReservations(outcome)
                        } else if (outcome.reservedAutoSms && outcome.normalizedNumber != null) {
                            callRepository.completeAutoSmsAttempt(
                                logId = -1L,
                                normalizedNumber = outcome.normalizedNumber,
                                reservedAtMs = outcome.calledAtMs,
                                sent = false
                            )
                        }
                        if (isDebuggable) {
                            Log.w(TAG, "Post-screen logging/SMS failed: ${e.javaClass.simpleName}")
                        }
                    }
                }
            },
            onLateResult = { outcome ->
                callRepository.releaseReservations(outcome)
            },
            onFailOpen = { err ->
                if (isDebuggable && err != null) {
                    Log.w(TAG, "Call screening failed open: ${err.javaClass.simpleName}")
                }
                container.backgroundScope.launch {
                    runCatching {
                        callRepository.recordFailOpenCall(
                            rawNumber = rawNumber,
                            calledAtMs = calledAtMs
                        )
                    }
                }
            }
        )
    }

    private fun extractRawNumber(callDetails: Call.Details): String? =
        if (callDetails.handlePresentation == TelecomManager.PRESENTATION_ALLOWED) {
            callDetails.handle?.schemeSpecificPart
        } else {
            null
        }

    private fun toCallResponse(decision: CallDecision): CallResponse = when (decision) {
        CallDecision.ALLOWED_ALLOWLIST,
        CallDecision.ALLOWED_REPEAT,
        CallDecision.FAIL_OPEN -> buildAllowResponse()
        CallDecision.SILENCED -> CallResponse.Builder()
            .setDisallowCall(false)
            .setSilenceCall(true)
            .setSkipCallLog(false)
            .setSkipNotification(false)
            .build()
        CallDecision.REJECTED -> CallResponse.Builder()
            .setDisallowCall(true)
            .setRejectCall(true)
            .setSkipCallLog(false)
            .setSkipNotification(false)
            .build()
    }

    private fun buildAllowResponse(): CallResponse = CallResponse.Builder()
        .setDisallowCall(false)
        .setSilenceCall(false)
        .build()

    companion object {
        const val SCREEN_TIMEOUT_MS = 180L
        private const val TAG = "QrfCallScreening"

        /**
         * Races screening evaluation against a hard non-blocking watchdog so even a stalled
         * SQLCipher open or Contacts IPC responds with [CallDecision.FAIL_OPEN] within [timeoutMs].
         */
        internal fun <T> screenWithFailOpenGuard(
            scope: CoroutineScope,
            timeoutMs: Long,
            evaluate: suspend () -> T,
            decisionOf: (T) -> CallDecision,
            onRespond: (CallDecision) -> Unit,
            onAccepted: (T) -> Unit,
            onLateResult: (T) -> Unit,
            onFailOpen: (Throwable?) -> Unit
        ) {
            val responded = AtomicBoolean(false)

            val watchdogJob = scope.launch(Dispatchers.Default) {
                delay(timeoutMs)
                if (responded.compareAndSet(false, true)) {
                    onRespond(CallDecision.FAIL_OPEN)
                    onFailOpen(null)
                }
            }

            scope.launch(Dispatchers.IO) {
                try {
                    val outcome = evaluate()
                    if (responded.compareAndSet(false, true)) {
                        watchdogJob.cancel()
                        onRespond(decisionOf(outcome))
                        onAccepted(outcome)
                    } else {
                        onLateResult(outcome)
                    }
                } catch (ce: CancellationException) {
                    if (responded.compareAndSet(false, true)) {
                        watchdogJob.cancel()
                        onRespond(CallDecision.FAIL_OPEN)
                        onFailOpen(ce)
                    }
                    throw ce
                } catch (t: Throwable) {
                    if (responded.compareAndSet(false, true)) {
                        watchdogJob.cancel()
                        onRespond(CallDecision.FAIL_OPEN)
                        onFailOpen(t)
                    }
                }
            }
        }
    }
}
