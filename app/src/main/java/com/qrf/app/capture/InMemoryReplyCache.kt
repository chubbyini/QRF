package com.qrf.app.capture

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.Locale

/**
 * Bounded in-memory cache holding the latest [Notification.Action] + [RemoteInput]
 * per `(sourceAccountId, threadKey)` and `(packageName, profileId, normalizedKey)`
 * so inline replies and WhatsApp call auto-replies work while the source notification
 * token remains valid. Tokens are never persisted to disk.
 */
class InMemoryReplyCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private data class CacheKey(
        val sourceAccountId: Long,
        val threadKey: String
    )

    private data class CallerCacheKey(
        val packageName: String,
        val profileId: Int,
        val normalizedKey: String
    )

    private val lock = Any()
    private val entries = object : LinkedHashMap<CacheKey, Notification.Action>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CacheKey, Notification.Action>?
        ): Boolean = size > maxEntries
    }
    private val callerEntries = object : LinkedHashMap<CallerCacheKey, Notification.Action>(64, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<CallerCacheKey, Notification.Action>?
        ): Boolean = size > maxEntries
    }

    fun put(sourceAccountId: Long, threadKey: String, action: Notification.Action) {
        if (action.actionIntent == null || action.remoteInputs.isNullOrEmpty()) return
        synchronized(lock) {
            entries[CacheKey(sourceAccountId, threadKey)] = action
        }
    }

    fun putForCaller(
        packageName: String,
        profileId: Int,
        threadTitle: String?,
        sender: String?,
        normalizedPhone: String?,
        action: Notification.Action
    ) {
        if (packageName.isBlank() || action.actionIntent == null || action.remoteInputs.isNullOrEmpty()) return
        val keys = buildCallerKeys(threadTitle, sender, normalizedPhone)
        if (keys.isEmpty()) return
        synchronized(lock) {
            for (key in keys) {
                callerEntries[CallerCacheKey(packageName, profileId, key)] = action
            }
        }
    }

    fun hasReply(sourceAccountId: Long, threadKey: String): Boolean = synchronized(lock) {
        entries.containsKey(CacheKey(sourceAccountId, threadKey))
    }

    fun hasCallerReply(packageName: String, profileId: Int, key: String): Boolean {
        val normalized = normalizeCallerKey(key)
        if (normalized.isEmpty()) return false
        return synchronized(lock) {
            callerEntries.containsKey(CallerCacheKey(packageName, profileId, normalized))
        }
    }

    fun remove(sourceAccountId: Long, threadKey: String) {
        synchronized(lock) {
            entries.remove(CacheKey(sourceAccountId, threadKey))
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            callerEntries.clear()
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
        return sendActionReply(context, action, replyText) {
            synchronized(lock) { entries.remove(key, action) }
        }
    }

    fun sendReplyForCaller(
        context: Context,
        packageName: String,
        profileId: Int,
        callerTitle: String?,
        normalizedPhone: String?,
        replyText: String
    ): Boolean {
        if (packageName.isBlank() || replyText.isBlank()) return false
        val candidateKeys = buildCandidateCallerKeys(callerTitle, normalizedPhone)
            .map { CallerCacheKey(packageName, profileId, it) }
        if (candidateKeys.isEmpty()) return false

        val matched = synchronized(lock) {
            candidateKeys.firstNotNullOfOrNull { key ->
                callerEntries[key]?.let { action -> key to action }
            }
        } ?: return false

        val (matchedKey, action) = matched
        return sendActionReply(context, action, replyText) {
            synchronized(lock) { callerEntries.remove(matchedKey, action) }
        }
    }

    private fun sendActionReply(
        context: Context,
        action: Notification.Action,
        replyText: String,
        onCanceled: () -> Unit
    ): Boolean {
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
            onCanceled()
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun normalizeCallerKey(raw: String): String =
            raw.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)

        internal fun buildCallerKeys(
            threadTitle: String?,
            sender: String?,
            normalizedPhone: String?
        ): Set<String> = buildSet {
            threadTitle?.let { normalizeCallerKey(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
            sender?.let { normalizeCallerKey(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
            normalizedPhone?.let { normalizeCallerKey(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
        }

        internal fun buildCandidateCallerKeys(
            callerTitle: String?,
            normalizedPhone: String?
        ): List<String> = buildList {
            normalizedPhone?.let { normalizeCallerKey(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
            callerTitle?.let { normalizeCallerKey(it) }?.takeIf { it.isNotEmpty() }?.let(::add)
        }.distinct()
    }
}
