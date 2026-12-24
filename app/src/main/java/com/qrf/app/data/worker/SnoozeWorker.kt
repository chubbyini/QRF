package com.qrf.app.data.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.qrf.app.QrfApplication
import java.util.concurrent.TimeUnit

/**
 * Resurfaces snoozed conversations once their `snoozedUntil` timestamp expires.
 */
class SnoozeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? QrfApplication ?: return Result.failure()
        val repository = app.container.messageRepository
        val nowMs = System.currentTimeMillis()

        val conversationId = inputData.getLong(KEY_CONVERSATION_ID, -1L)
        val conversationBeforeClear = if (conversationId > 0L) {
            repository.getConversationById(conversationId)
        } else {
            null
        }
        val snoozedUntilBeforeClear = conversationBeforeClear?.snoozedUntil
        if (snoozedUntilBeforeClear != null && snoozedUntilBeforeClear > nowMs) {
            schedule(applicationContext, conversationId, snoozedUntilBeforeClear, nowMs)
            return Result.success()
        }

        repository.clearExpiredSnoozes(nowMs)

        if (conversationBeforeClear != null &&
            snoozedUntilBeforeClear != null &&
            snoozedUntilBeforeClear <= nowMs
        ) {
            app.container.alertNotifier.postSnooze(
                conversationId = conversationId,
                title = conversationBeforeClear.title
            )
        }

        return Result.success()
    }

    companion object {
        const val KEY_CONVERSATION_ID = "conversation_id"
        private const val UNIQUE_WORK_PREFIX = "qrf_snooze_"

        fun schedule(
            context: Context,
            conversationId: Long,
            snoozedUntilMs: Long,
            nowMs: Long = System.currentTimeMillis()
        ) {
            val delayMs = (snoozedUntilMs - nowMs).coerceAtLeast(0L)
            val data = Data.Builder()
                .putLong(KEY_CONVERSATION_ID, conversationId)
                .build()
            val request = OneTimeWorkRequestBuilder<SnoozeWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(data)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                "$UNIQUE_WORK_PREFIX$conversationId",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
