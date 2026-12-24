package com.qrf.app.capture

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * Bounded in-memory cache holding the latest [Notification.Action] + [RemoteInput]
 * per `(sourceAccountId, threadKey)` so inline replies work while the source notification
 * token remains valid. Tokens are never persisted to disk.
 */
class InMemoryReplyCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private data class CacheKey(
        val sourceAccountId: Long,
        val threadKey: String
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<CacheKey, Notification.Action>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CacheKey, Notification.Action>?
        ): Boolean = size > maxEntries
    }

    fun put(sourceAccountId: Long, threadKey: String, action: Notification.Action) {
        if (action.actionIntent == null || action.remoteInputs.isNullOrEmpty()) return
        synchronized(lock) {
            entries[CacheKey(sourceAccountId, threadKey)] = action
        }
    }

    fun hasReply(sourceAccountId: Long, threadKey: String): Boolean = synchronized(lock) {
        entries.containsKey(CacheKey(sourceAccountId, threadKey))
    }

    fun remove(sourceAccountId: Long, threadKey: String) {
        synchronized(lock) {
            entries.remove(CacheKey(sourceAccountId, threadKey))
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun sendReply(
        context: Context,
        sourceAccountId: Long,
        threadKey: String,
        replyText: String
    ): Boolean {
        if (replyText.isBlank()) return false
        val key = CacheKey(sourceAccountId, threadKey)
        val action = synchronized(lock) { entries[key] } ?: return false
        val remoteInputs = action.remoteInputs ?: return false
        val targetInput = remoteInputs.firstOrNull { it.allowFreeFormInput }
            ?: remoteInputs.firstOrNull()
            ?: return false
        val pendingIntent = action.actionIntent ?: return false

        val intent = Intent()
        val results = Bundle().apply {
            putCharSequence(targetInput.resultKey, replyText)
        }
        RemoteInput.addResultsToIntent(arrayOf(targetInput), intent, results)

        return try {
            pendingIntent.send(context, 0, intent)
            true
        } catch (_: PendingIntent.CanceledException) {
            synchronized(lock) { entries.remove(key, action) }
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
    }
}
