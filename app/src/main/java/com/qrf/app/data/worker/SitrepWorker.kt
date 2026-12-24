package com.qrf.app.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.qrf.app.QrfApplication
import com.qrf.app.data.prefs.PreferenceCipher
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.security.KeystoreKeyManager
import com.qrf.app.domain.model.Lane
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SitrepSummary(
    val generatedAtMs: Long,
    val unreadUrgent: Int,
    val unreadWork: Int,
    val unreadNoise: Int,
    val unreadDefault: Int,
    val deletedLast24h: Int,
    val screenedCallsLast24h: Int
) {
    val totalUnread: Int
        get() = unreadUrgent + unreadWork + unreadNoise + unreadDefault

    fun formatNotificationText(): String {
        val parts = buildList {
            if (unreadUrgent > 0) add("$unreadUrgent Urgent")
            if (unreadWork > 0) add("$unreadWork Work")
            if (unreadNoise > 0) add("$unreadNoise Noise")
            if (unreadDefault > 0) add("$unreadDefault General")
        }
        val unreadPart = if (parts.isEmpty()) {
            "0 unread"
        } else {
            "$totalUnread unread (${parts.joinToString(", ")})"
        }
        val deletedLabel = if (deletedLast24h == 1) "1 Deleted Message" else "$deletedLast24h Deleted Messages"
        val callsLabel = if (screenedCallsLast24h == 1) "1 Screened Call" else "$screenedCallsLast24h Screened Calls"
        return "$unreadPart · $deletedLabel · $callsLabel"
    }

    internal fun serialize(): String =
        listOf(
            generatedAtMs,
            unreadUrgent,
            unreadWork,
            unreadNoise,
            unreadDefault,
            deletedLast24h,
            screenedCallsLast24h
        ).joinToString(",")

    companion object {
        internal fun deserialize(raw: String?): SitrepSummary? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(',')
            if (parts.size != 7) return null
            val generatedAtMs = parts[0].toLongOrNull() ?: return null
            val urgent = parts[1].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val work = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val noise = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val default = parts[4].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val deleted = parts[5].toIntOrNull()?.coerceAtLeast(0) ?: return null
            val calls = parts[6].toIntOrNull()?.coerceAtLeast(0) ?: return null
            return SitrepSummary(
                generatedAtMs = generatedAtMs,
                unreadUrgent = urgent,
                unreadWork = work,
                unreadNoise = noise,
                unreadDefault = default,
                deletedLast24h = deleted,
                screenedCallsLast24h = calls
            )
        }
    }
}

fun computeSitrepInitialDelayMs(
    sitrepTime: String,
    now: LocalDateTime = LocalDateTime.now()
): Long {
    val safeTime = if (QrfPreferences.isValidSitrepTime(sitrepTime)) {
        sitrepTime
    } else {
        QrfPreferences.DEFAULT_SITREP_TIME
    }
    val (hourStr, minuteStr) = safeTime.split(':')
    val targetTime = LocalTime.of(hourStr.toInt(), minuteStr.toInt())
    var nextRun = now.toLocalDate().atTime(targetTime)
    if (!nextRun.isAfter(now)) {
        nextRun = nextRun.plusDays(1)
    }
    return Duration.between(now, nextRun).toMillis().coerceAtLeast(0L)
}

/**
 * Persists the latest [SitrepSummary] encrypted via Keystore so counts stay private at rest
 * and survive process restarts for [com.qrf.app.ui.screens.InboxScreen].
 */
class SitrepStore internal constructor(
    context: Context,
    private val cipher: PreferenceCipher
) {
    constructor(context: Context, keyManager: KeystoreKeyManager) : this(
        context = context,
        cipher = keyManager as PreferenceCipher
    )
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _latest = MutableStateFlow(load())
    val latest: StateFlow<SitrepSummary?> = _latest.asStateFlow()

    fun save(summary: SitrepSummary) {
        val encrypted = cipher.encryptString(summary.serialize())
        check(prefs.edit().putString(KEY_LATEST_SITREP, encrypted).commit()) {
            "Failed to persist Daily SITREP summary"
        }
        _latest.value = summary
    }

    fun clear() {
        check(prefs.edit().remove(KEY_LATEST_SITREP).commit()) {
            "Failed to clear Daily SITREP summary"
        }
        _latest.value = null
    }

    private fun load(): SitrepSummary? {
        val encoded = prefs.getString(KEY_LATEST_SITREP, null) ?: return null
        val decoded = runCatching { cipher.decryptString(encoded) }.getOrNull() ?: return null
        return SitrepSummary.deserialize(decoded)
    }

    private companion object {
        const val PREFS_NAME = "qrf_sitrep_prefs"
        const val KEY_LATEST_SITREP = "latest_sitrep_v1"
    }
}

/**
 * Daily WorkManager job computing unread counts by [Lane], [Deleted Message]s caught in the
 * last 24h, and [Screened Call]s in the last 24h. Posts via [com.qrf.app.capture.QrfAlertNotifier.postSitrep]
 * and saves the summary for [com.qrf.app.ui.screens.InboxScreen].
 */
class SitrepWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? QrfApplication ?: return Result.failure()
        generateAndPostNow(app)
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "qrf_daily_sitrep"
        private const val WINDOW_24H_MS = 24L * 60L * 60L * 1_000L

        suspend fun generateAndPostNow(
            app: QrfApplication,
            nowMs: Long = System.currentTimeMillis()
        ): SitrepSummary {
            val container = app.container
            val sinceMs = nowMs - WINDOW_24H_MS
            val unreadByLane = container.conversationDao.getUnreadCountsByLane()
                .associate { it.lane to it.unread }
            val deletedCount = container.messageDao.countDeletedSince(sinceMs)
            val screenedCount = container.callDao.countScreenedSince(sinceMs)

            val summary = SitrepSummary(
                generatedAtMs = nowMs,
                unreadUrgent = unreadByLane[Lane.URGENT] ?: 0,
                unreadWork = unreadByLane[Lane.WORK] ?: 0,
                unreadNoise = unreadByLane[Lane.NOISE] ?: 0,
                unreadDefault = unreadByLane[Lane.DEFAULT] ?: 0,
                deletedLast24h = deletedCount,
                screenedCallsLast24h = screenedCount
            )
            container.sitrepStore.save(summary)
            container.alertNotifier.postSitrep(summary.formatNotificationText())
            return summary
        }

        fun scheduleDaily(
            context: Context,
            sitrepTime: String,
            replaceExisting: Boolean = false
        ) {
            val delayMs = computeSitrepInitialDelayMs(sitrepTime)
            val request = PeriodicWorkRequestBuilder<SitrepWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            val policy = if (replaceExisting) {
                ExistingPeriodicWorkPolicy.UPDATE
            } else {
                ExistingPeriodicWorkPolicy.KEEP
            }
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                policy,
                request
            )
        }
    }
}
