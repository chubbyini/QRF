package com.qrf.app.capture

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal interface CallAudioMuteController {
    fun isDndAccessGranted(): Boolean
    fun currentInterruptionFilter(): Int
    fun setInterruptionFilter(filter: Int): Boolean
    fun currentRingerMode(): Int
    fun setRingerMode(mode: Int): Boolean
    fun currentRingVolume(): Int
    fun setRingVolume(volume: Int): Boolean
}

private class AndroidCallAudioMuteController(
    context: Context
) : CallAudioMuteController {
    private val appContext = context.applicationContext
    private val notificationManager: NotificationManager?
        get() = appContext.getSystemService(NotificationManager::class.java)
    private val audioManager: AudioManager?
        get() = appContext.getSystemService(AudioManager::class.java)

    override fun isDndAccessGranted(): Boolean =
        runCatching { notificationManager?.isNotificationPolicyAccessGranted == true }
            .getOrDefault(false)

    override fun currentInterruptionFilter(): Int =
        runCatching {
            notificationManager?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_ALL)

    override fun setInterruptionFilter(filter: Int): Boolean =
        runCatching {
            val manager = notificationManager ?: return false
            if (!manager.isNotificationPolicyAccessGranted) return false
            manager.setInterruptionFilter(filter)
            true
        }.getOrDefault(false)

    override fun currentRingerMode(): Int =
        runCatching { audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL }
            .getOrDefault(AudioManager.RINGER_MODE_NORMAL)

    override fun setRingerMode(mode: Int): Boolean =
        runCatching {
            val manager = audioManager ?: return false
            manager.ringerMode = mode
            true
        }.getOrDefault(false)

    override fun currentRingVolume(): Int =
        runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_RING) ?: 0 }
            .getOrDefault(0)

    override fun setRingVolume(volume: Int): Boolean =
        runCatching {
            val manager = audioManager ?: return false
            manager.setStreamVolume(AudioManager.STREAM_RING, volume, 0)
            true
        }.getOrDefault(false)
}

/**
 * Silences active incoming WhatsApp calls using temporary DND interruption filter
 * (when granted) or `AudioManager` ring volume/mode fallback, with a 90-second safety
 * auto-restore timer and guaranteed restoration when the last active call ends.
 */
class WhatsAppCallSilencer internal constructor(
    private val controller: CallAudioMuteController,
    private val scope: CoroutineScope,
    private val safetyTimeoutMs: Long = SAFETY_RESTORE_TIMEOUT_MS
) {
    constructor(
        context: Context,
        scope: CoroutineScope
    ) : this(
        controller = AndroidCallAudioMuteController(context),
        scope = scope
    )

    private data class SavedAudioState(
        val previousInterruptionFilter: Int? = null,
        val previousRingerMode: Int? = null,
        val previousRingVolume: Int? = null
    )

    private val lock = Any()
    private val activeCallKeys = LinkedHashSet<String>()
    private var savedState: SavedAudioState? = null
    private var safetyTimerJob: Job? = null
    @Volatile
    private var onKeysExpiredListener: ((Set<String>) -> Unit)? = null

    val isMuted: Boolean
        get() = synchronized(lock) { activeCallKeys.isNotEmpty() }

    fun setOnKeysExpiredListener(listener: ((Set<String>) -> Unit)?) {
        onKeysExpiredListener = listener
    }

    fun clearOnKeysExpiredListener(listener: (Set<String>) -> Unit) {
        synchronized(lock) {
            if (onKeysExpiredListener === listener) {
                onKeysExpiredListener = null
            }
        }
    }

    fun restoreAll() {
        synchronized(lock) {
            activeCallKeys.clear()
            restoreAndResetLocked()
        }
    }

    fun silenceCall(sbnKey: String) {
        synchronized(lock) {
            val wasEmpty = activeCallKeys.isEmpty()
            activeCallKeys.add(sbnKey)
            if (wasEmpty) {
                savedState = captureAndMute()
            }
            scheduleSafetyRestoreLocked()
        }
    }

    fun declineCall(sbnKey: String, declineAction: Notification.Action?): Boolean {
        val pendingIntent = declineAction?.actionIntent ?: return run {
            onCallEnded(sbnKey)
            false
        }
        return declineCall(sbnKey) {
            pendingIntent.send()
        }
    }

    internal fun declineCall(sbnKey: String, triggerDecline: () -> Unit): Boolean {
        val invoked = runCatching { triggerDecline() }.isSuccess
        onCallEnded(sbnKey)
        return invoked
    }

    fun onCallEnded(sbnKey: String) {
        synchronized(lock) {
            if (!activeCallKeys.remove(sbnKey)) return
            if (activeCallKeys.isEmpty()) {
                restoreAndResetLocked()
            }
        }
    }

    private fun captureAndMute(): SavedAudioState {
        if (controller.isDndAccessGranted()) {
            val previousFilter = controller.currentInterruptionFilter()
            val alreadyMuted = previousFilter == INTERRUPTION_FILTER_NONE ||
                previousFilter == INTERRUPTION_FILTER_ALARMS
            if (alreadyMuted) {
                return SavedAudioState()
            }
            val previousRingerMode = controller.currentRingerMode()
            val previousRingVolume = controller.currentRingVolume()
            if (controller.setInterruptionFilter(INTERRUPTION_FILTER_ALARMS)) {
                val changedRingVolume = if (
                    previousRingVolume > 0 &&
                    previousRingerMode == RINGER_MODE_NORMAL &&
                    controller.setRingVolume(0)
                ) {
                    previousRingVolume
                } else {
                    null
                }
                val changedRingerMode = if (
                    previousRingerMode != RINGER_MODE_SILENT &&
                    controller.setRingerMode(RINGER_MODE_SILENT)
                ) {
                    previousRingerMode
                } else {
                    null
                }
                return SavedAudioState(
                    previousInterruptionFilter = previousFilter,
                    previousRingerMode = changedRingerMode,
                    previousRingVolume = changedRingVolume
                )
            }
        }

        val previousRingerMode = controller.currentRingerMode()
        val previousRingVolume = controller.currentRingVolume()
        val changedRingVolume = if (
            previousRingerMode == RINGER_MODE_NORMAL &&
            previousRingVolume > 0 &&
            controller.setRingVolume(0)
        ) {
            previousRingVolume
        } else {
            null
        }
        val changedRingerMode = if (
            previousRingerMode != RINGER_MODE_SILENT &&
            controller.setRingerMode(RINGER_MODE_SILENT)
        ) {
            previousRingerMode
        } else {
            null
        }
        return SavedAudioState(
            previousRingerMode = changedRingerMode,
            previousRingVolume = changedRingVolume
        )
    }

    private fun scheduleSafetyRestoreLocked() {
        safetyTimerJob?.cancel()
        safetyTimerJob = scope.launch {
            delay(safetyTimeoutMs)
            val expiredKeys: Set<String>
            val listener: ((Set<String>) -> Unit)?
            synchronized(lock) {
                if (activeCallKeys.isEmpty() && savedState == null) return@launch
                expiredKeys = activeCallKeys.toSet()
                activeCallKeys.clear()
                restoreAndResetLocked()
                listener = onKeysExpiredListener
            }
            if (expiredKeys.isNotEmpty()) {
                listener?.invoke(expiredKeys)
            }
        }
    }

    private fun restoreAndResetLocked() {
        safetyTimerJob?.cancel()
        safetyTimerJob = null
        val state = savedState ?: return
        savedState = null
        state.previousInterruptionFilter?.let { controller.setInterruptionFilter(it) }
        state.previousRingVolume?.let { controller.setRingVolume(it) }
        state.previousRingerMode?.let { controller.setRingerMode(it) }
    }

    companion object {
        const val SAFETY_RESTORE_TIMEOUT_MS = 90_000L

        // Mirrors NotificationManager / AudioManager constants so unit tests run on pure JVM.
        private const val INTERRUPTION_FILTER_NONE = 3
        private const val INTERRUPTION_FILTER_ALARMS = 4
        private const val RINGER_MODE_SILENT = 0
        private const val RINGER_MODE_NORMAL = 2
    }
}
