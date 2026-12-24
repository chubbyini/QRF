package com.qrf.app.capture

import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.qrf.app.QrfApplication
import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.StyleMessage
import com.qrf.app.domain.triage.DeletionDetector
import com.qrf.app.ui.widget.SojournerWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Production notification capture service. Converts incoming OS notifications into
 * [NotificationInput], persists via [com.qrf.app.data.repo.MessageRepository], caches
 * reply tokens in [InMemoryReplyCache], and cancels the original OS notification only
 * after the DB commit completes.
 */
class QrfNotificationListenerService : NotificationListenerService() {

    @OptIn(ExperimentalCoroutinesApi::class)
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val ingestMutex = Mutex()

    private val isDebuggable: Boolean
        get() = ((applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        val sbnKey = sbn.key ?: return

        val profileId = resolveProfileId(sbn.user)
        val input = toNotificationInput(sbn, notification, profileId)
        val replyAction = findReplyAction(notification)

        if (isDebuggable) {
            Log.d(
                TAG,
                "POST pkg=${input.packageName} profileId=$profileId " +
                    "summary=${input.isGroupSummary} msgs=${input.messages.size} " +
                    "hasReply=${replyAction != null}"
            )
        }

        val app = application as? QrfApplication ?: return
        val container = app.container

        serviceScope.launch {
            try {
                ingestMutex.withLock {
                    val outcome = container.messageRepository.ingestNotification(input)
                    if (replyAction != null && outcome.sourceAccountId != null) {
                        for (threadKey in outcome.threadKeys) {
                            container.replyCache.put(outcome.sourceAccountId, threadKey, replyAction)
                        }
                    }
                    // Hard invariant: only dismiss the original OS notification after DB commit succeeds.
                    if (outcome.cancelOriginalOsNotification) {
                        cancelNotification(sbnKey)
                    }
                    if (outcome.postQrfVipAlert) {
                        container.alertNotifier.postVipAlert(
                            conversationId = outcome.vipConversationId,
                            title = outcome.vipTitle.orEmpty(),
                            body = outcome.vipBody.orEmpty(),
                            sourceBadge = outcome.vipSourceBadge
                        )
                    }
                    if (outcome.insertedCount > 0 && !container.preferences.settings.value.appLockEnabled) {
                        SojournerWidgetProvider.refreshAll(applicationContext)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (isDebuggable) {
                    Log.w(TAG, "Failed to ingest notification pkg=${input.packageName}", e)
                }
            }
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        // Swipe-away, app cancel, and QRF's own Dismiss Originals callbacks never delete or flag saved messages.
        if (handleNotificationRemoved(reason)) return
        if (sbn != null && isDebuggable) {
            Log.d(
                TAG,
                "REMOVE pkg=${sbn.packageName.orEmpty()} profileId=${resolveProfileId(sbn.user)} reason=$reason"
            )
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveProfileId(userHandle: UserHandle?): Int {
        if (userHandle == null) return 0
        val userManager = getSystemService(Context.USER_SERVICE) as? UserManager
        val serial = try {
            userManager?.getSerialNumberForUser(userHandle) ?: -1L
        } catch (_: Throwable) {
            -1L
        }
        return if (serial >= 0L) serial.toInt() else userHandle.hashCode()
    }

    private fun toNotificationInput(
        sbn: StatusBarNotification,
        notification: Notification,
        profileId: Int
    ): NotificationInput {
        val extras = notification.extras
        val isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
        val conversationTitle = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val styleMessages = extractStyleMessages(extras)

        val extraMap = buildMap<String, String> {
            notification.shortcutId?.takeIf { it.isNotBlank() }?.let { put("shortcutId", it) }
            extras?.getCharSequence("conversationId")?.toString()?.takeIf { it.isNotBlank() }
                ?.let { put("conversationId", it) }
            if (extras?.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION) == true) {
                put(
                    "isGroupConversation",
                    extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION).toString()
                )
            }
            sbn.key?.takeIf { it.isNotBlank() }?.let { put("key", it) }
        }

        return NotificationInput(
            packageName = sbn.packageName.orEmpty(),
            profileId = profileId,
            postTime = sbn.postTime,
            isGroupSummary = isGroupSummary,
            title = title,
            text = text,
            conversationTitle = conversationTitle,
            messages = styleMessages,
            extras = extraMap
        )
    }

    private fun extractStyleMessages(extras: Bundle?): List<StyleMessage> {
        extras ?: return emptyList()
        @Suppress("DEPRECATION")
        val rawItems = extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return emptyList()
        return rawItems.mapNotNull { item ->
            val bundle = item as? Bundle ?: return@mapNotNull null
            val personName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bundle.getParcelable("sender_person", Person::class.java)?.name
            } else {
                @Suppress("DEPRECATION")
                bundle.getParcelable<Person>("sender_person")?.name
            }
            val sender = (personName ?: bundle.getCharSequence("sender"))?.toString().orEmpty()
            val text = bundle.getCharSequence("text")?.toString().orEmpty()
            if (text.isBlank()) return@mapNotNull null
            val timestamp = bundle.getLong("time", 0L)
            StyleMessage(
                sender = sender,
                text = text,
                timestamp = timestamp
            )
        }
    }

    private fun findReplyAction(notification: Notification): Notification.Action? {
        val actions = notification.actions ?: return null
        val candidates = actions.filter {
            it.actionIntent != null && !it.remoteInputs.isNullOrEmpty()
        }
        return candidates.firstOrNull {
            it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
        } ?: candidates.firstOrNull()
    }

    companion object {
        const val TAG = "QrfListener"

        internal fun handleNotificationRemoved(reason: Int): Boolean =
            DeletionDetector.shouldIgnoreRemovalReason(reason)
    }
}
