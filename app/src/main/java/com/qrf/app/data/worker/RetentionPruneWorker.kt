package com.qrf.app.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.qrf.app.QrfApplication
import com.qrf.app.domain.backup.BackupReminderPolicy
import java.util.concurrent.TimeUnit

/**
 * Daily WorkManager job that prunes messages and call logs older than
 * [com.qrf.app.data.prefs.QrfPreferences.retentionDays].
 */
class RetentionPruneWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? QrfApplication ?: return Result.failure()
        val container = app.container
        val retentionDays = container.preferences.retentionDays.coerceAtLeast(1)
        val nowMs = System.currentTimeMillis()
        val settings = container.preferences.settings.value
        val oldestMessageAtMs = container.messageRepository.getOldestMessageSentAtMs()
        if (BackupReminderPolicy.shouldRemind(
                nowMs = nowMs,
                retentionDays = retentionDays,
                oldestMessageAtMs = oldestMessageAtMs,
                lastBackupExportAtMs = settings.lastBackupExportAtMs,
                lastBackupReminderAtMs = settings.lastBackupReminderAtMs
            )
        ) {
            if (container.alertNotifier.postBackupReminder()) {
                runCatching { container.preferences.lastBackupReminderAtMs = nowMs }
            }
        }

        val cutoffMs = nowMs - TimeUnit.DAYS.toMillis(retentionDays.toLong())
        container.messageRepository.pruneOlderThan(cutoffMs)
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "qrf_retention_prune_daily"

        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<RetentionPruneWorker>(1, TimeUnit.DAYS)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
