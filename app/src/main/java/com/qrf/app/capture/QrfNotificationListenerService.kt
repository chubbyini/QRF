package com.qrf.app.capture

import android.app.Notification
import android.app.Person
import android.content.ComponentName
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
import com.qrf.app.domain.calls.PhoneNormalizer
import com.qrf.app.domain.calls.WhatsAppCallDetector
import com.qrf.app.domain.calls.WhatsAppCallInput
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.NotificationParseSupport
import com.qrf.app.domain.parser.StyleMessage
import com.qrf.app.domain.triage.DeletionDetector
import com.qrf.app.ui.widget.SojournerWidgetProvider
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    private val activeWhatsAppCallKeys = ConcurrentHashMap.newKeySet<String>()
    private val activeWhatsAppCallCallers = ConcurrentHashMap<String, String>()
    private var focusHintsJob: Job? = null
    private val onWhatsAppKeysExpired: (Set<String>) -> Unit = { expired ->
        synchronized(activeWhatsAppCallCallers) {
            activeWhatsAppCallKeys.removeAll(expired)
            for (key in expired) {
                activeWhatsAppCallCallers.remove(key)
            }
        }
    }

    private val isDebuggable: Boolean
        get() = ((applicationInfo?.flags ?: 0) and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onCreate() {
        super.onCreate()
        (application as? QrfApplication)?.container?.whatsAppCallSilencer
            ?.setOnKeysExpiredListener(onWhatsAppKeysExpired)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        recordListenerConnected(this)
        val container = (application as? QrfApplication)?.container
        container?.whatsAppCallSilencer?.setOnKeysExpiredListener(onWhatsAppKeysExpired)
        if (container != null) {
            focusHintsJob?.cancel()
            focusHintsJob = serviceScope.launch {
                container.preferences.settings
                    .map { it.focusMode }
                    .distinctUntilChanged()
                    .collect { focusMode ->
                        runCatching { requestListenerHints(listenerHintsForFocusMode(focusMode)) }
                    }
            }
            QrfKeepAliveService.syncServiceState(
                applicationContext,
                container.preferences.settings.value.backgroundKeepAliveEnabled
            )
            if (getSystemService(UserManager::class.java)?.isUserUnlocked != false) {
                serviceScope.launch {
                    runCatching { container.callRepository.refreshSnapshot() }
                }
            }
            val currentActive = runCatching { activeNotifications }.getOrNull()
            currentActive?.forEach { sbn ->
                onNotificationPosted(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        focusHintsJob?.cancel()
        focusHintsJob = null
        runCatching { requestListenerHints(0) }
        recordListenerDisconnected(this)
        clearAllActiveWhatsAppCalls()
        requestRebindIfEnabled(this)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == packageName) return
        val notification = sbn.notification ?: return
        val sbnKey = sbn.key ?: return

        val profileId = resolveProfileId(sbn.user)
        val app = application as? QrfApplication ?: return
        val container = app.container

        val callInput = toWhatsAppCallInput(sbn, notification, profileId)
        val detectedCall = WhatsAppCallDetector.detect(callInput)
        if (detectedCall != null) {
            val declineAction = detectedCall.declineActionIndex?.let { idx ->
                notification.actions?.getOrNull(idx)
            }
            if (isDebuggable) {
                Log.d(
                    TAG,
                    "CALL pkg=${detectedCall.packageName} profileId=$profileId " +
                        "badge=${detectedCall.sourceBadge} video=${detectedCall.isVideoCall}"
                )
            }
            // Intercept incoming WhatsApp calls before message ingestion so call banners never pollute Inbox.
            if (!container.preferences.settings.value.whatsappCallScreeningEnabled) {
                return
            }
            container.whatsAppCallSilencer.setOnKeysExpiredListener(onWhatsAppKeysExpired)
            val callerIdentity = "${detectedCall.packageName}:${detectedCall.profileId}:${detectedCall.callerKey}"
            if (!tryRegisterActiveWhatsAppCall(
                    sbnKey = sbnKey,
                    callerIdentity = callerIdentity,
                    activeCallKeys = activeWhatsAppCallKeys,
                    activeCallCallers = activeWhatsAppCallCallers
                )
            ) {
                return
            }
            serviceScope.launch {
                try {
                    val outcome = container.callRepository.screenAndLogWhatsAppCallWithOutcome(
                        call = detectedCall,
                        nowMs = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                    applyScreenedCallDecision(
                        sbnKey = sbnKey,
                        decision = outcome.decision,
                        activeCallKeys = activeWhatsAppCallKeys,
                        declineCall = { key -> container.whatsAppCallSilencer.declineCall(key, declineAction) },
                        silenceCall = { key -> container.whatsAppCallSilencer.silenceCall(key) },
                        onCallEnded = { key -> container.whatsAppCallSilencer.onCallEnded(key) }
                    )
                    if (outcome.shouldAutoReply) {
                        val replied = container.replyCache.sendReplyForCaller(
                            context = applicationContext,
                            packageName = outcome.resolvedCall.packageName,
                            profileId = outcome.resolvedCall.profileId,
                            callerTitle = outcome.resolvedCall.callerTitle,
                            normalizedPhone = outcome.resolvedCall.normalizedPhone,
                            replyText = outcome.replyTemplate
                        )
                        if (replied) {
                            container.callRepository.markWhatsAppAutoReplySent(outcome.logId)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    unregisterActiveWhatsAppCall(sbnKey, activeWhatsAppCallKeys, activeWhatsAppCallCallers)
                    container.whatsAppCallSilencer.onCallEnded(sbnKey)
                    if (isDebuggable) {
                        Log.w(TAG, "Failed to screen WhatsApp call pkg=${detectedCall.packageName}", e)
                    }
                }
            }
            return
        }

        // If an active incoming call updates in-place to ongoing/missed/other, unmute immediately.
        val skipOngoingIngestion = handleNonIncomingWhatsAppNotification(
            sbnKey = sbnKey,
            input = callInput,
            activeCallKeys = activeWhatsAppCallKeys,
            onCallEnded = { key -> container.whatsAppCallSilencer.onCallEnded(key) },
            activeCallCallers = activeWhatsAppCallCallers
        )
        if (skipOngoingIngestion) {
            return
        }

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

        serviceScope.launch {
            try {
                ingestMutex.withLock {
                    val outcome = container.messageRepository.ingestNotification(input)
                    if (replyAction != null && outcome.sourceAccountId != null) {
                        for (threadKey in outcome.threadKeys) {
                            container.replyCache.put(outcome.sourceAccountId, threadKey, replyAction)
                        }
                        if (shouldCacheCallerReply(
                                outcomeSkipped = outcome.skipped,
                                captureDisabled = outcome.captureDisabled,
                                isGroupSummary = input.isGroupSummary,
                                packageName = input.packageName,
                                isGroupConversationExtra = input.extras["isGroupConversation"],
                                channelId = input.extras["channelId"],
                                conversationTitle = input.conversationTitle,
                                title = input.title,
                                messageSenders = input.messages.map { it.sender },
                                sbnTag = input.extras["sbnTag"],
                                shortcutId = input.extras["shortcutId"],
                                conversationId = input.extras["conversationId"]
                            )
                        ) {
                            val defaultCountryCode = container.callRepository.resolveEffectiveCountryCode()
                            val peerKeys = (outcome.threadTitles + listOfNotNull(input.title))
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .distinct()
                            for (peerKey in peerKeys) {
                                container.replyCache.putForCaller(
                                    packageName = input.packageName,
                                    profileId = input.profileId,
                                    threadTitle = peerKey,
                                    sender = null,
                                    normalizedPhone = PhoneNormalizer.normalize(peerKey, defaultCountryCode),
                                    action = replyAction
                                )
                            }
                        }
                    }
                    val currentSettings = container.preferences.settings.value
                    val isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0
                    val isCall = notification.category == Notification.CATEGORY_CALL ||
                        WhatsAppCallDetector.isVoipChannelId(notification.channelId)
                    // Hard invariant: only dismiss the original OS notification after DB commit succeeds,
                    // and never cancel notifications when capture is disabled for the source account.
                    val shouldCancelOriginal = !outcome.captureDisabled && (
                        outcome.cancelOriginalOsNotification ||
                            (outcome.skipped && shouldCancelUnparsedNotification(
                                focusMode = currentSettings.focusMode,
                                captureDisabled = outcome.captureDisabled,
                                isGroupSummary = input.isGroupSummary,
                                isOngoing = isOngoing,
                                isCall = isCall
                            ))
                        )
                    if (shouldCancelOriginal) {
                        cancelNotification(sbnKey)
                        if (outcome.cancelOriginalOsNotification && !input.isGroupSummary) {
                            val groupKey = sbn.groupKey
                            if (!groupKey.isNullOrBlank()) {
                                val activeEntries = runCatching { activeNotifications }
                                    .getOrNull()
                                    ?.mapNotNull { activeSbn ->
                                        val key = activeSbn.key ?: return@mapNotNull null
                                        val activeNotif = activeSbn.notification
                                        val activeFlags = activeNotif?.flags ?: 0
                                        ActiveGroupEntry(
                                            key = key,
                                            packageName = activeSbn.packageName.orEmpty(),
                                            profileId = resolveProfileId(activeSbn.user),
                                            groupKey = activeSbn.groupKey,
                                            isGroupSummary = (activeFlags and Notification.FLAG_GROUP_SUMMARY) != 0,
                                            isOngoing = (activeFlags and Notification.FLAG_ONGOING_EVENT) != 0,
                                            isCall = activeNotif?.category == Notification.CATEGORY_CALL ||
                                                WhatsAppCallDetector.isVoipChannelId(activeNotif?.channelId)
                                        )
                                    }
                                    .orEmpty()
                                val orphanedSummaries = findOrphanedGroupSummaryKeys(
                                    cancelledKey = sbnKey,
                                    cancelledPackageName = sbn.packageName.orEmpty(),
                                    cancelledProfileId = profileId,
                                    cancelledGroupKey = groupKey,
                                    activeEntries = activeEntries
                                )
                                for (summaryKey in orphanedSummaries) {
                                    cancelNotification(summaryKey)
                                }
                            }
                        }
                    }
                    if (outcome.postQrfVipAlert) {
                        container.alertNotifier.postVipAlert(
                            conversationId = outcome.vipConversationId,
                            title = outcome.vipTitle.orEmpty(),
                            body = outcome.vipBody.orEmpty(),
                            sourceBadge = outcome.vipSourceBadge
                        )
                    }
                    if (outcome.insertedCount > 0) {
                        recordIngestSuccess(System.currentTimeMillis())
                        if (!container.preferences.settings.value.appLockEnabled) {
                            SojournerWidgetProvider.refreshAll(applicationContext)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                recordIngestFailure(e)
                Log.e(TAG, "Ingest failed: ${e.javaClass.simpleName}")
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
        // Restore temporary WhatsApp call mute and clear tracked bundle before ignoring removal reasons.
        val removedKey = sbn?.key
        if (removedKey != null) {
            val container = (application as? QrfApplication)?.container
            if (unregisterActiveWhatsAppCall(removedKey, activeWhatsAppCallKeys, activeWhatsAppCallCallers)) {
                container?.whatsAppCallSilencer?.onCallEnded(removedKey)
            }
            if (container != null) {
                serviceScope.launch {
                    ingestMutex.withLock {
                        container.messageRepository.clearActiveBundle(removedKey)
                    }
                }
            }
        }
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
        focusHintsJob?.cancel()
        focusHintsJob = null
        runCatching { requestListenerHints(0) }
        recordListenerDisconnected(this)
        clearAllActiveWhatsAppCalls()
        (application as? QrfApplication)?.container?.whatsAppCallSilencer
            ?.clearOnKeysExpiredListener(onWhatsAppKeysExpired)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun clearAllActiveWhatsAppCalls() {
        synchronized(activeWhatsAppCallCallers) {
            activeWhatsAppCallKeys.clear()
            activeWhatsAppCallCallers.clear()
        }
        (application as? QrfApplication)?.container?.whatsAppCallSilencer?.restoreAll()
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

    private fun toWhatsAppCallInput(
        sbn: StatusBarNotification,
        notification: Notification,
        profileId: Int
    ): WhatsAppCallInput {
        val extras = notification.extras
        val actionLabels = notification.actions?.map { it.title?.toString().orEmpty() }.orEmpty()
        return WhatsAppCallInput(
            packageName = sbn.packageName.orEmpty(),
            profileId = profileId,
            category = notification.category,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.takeIf { it.isNotBlank() }
                ?: extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            conversationTitle = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString(),
            actionLabels = actionLabels,
            isGroupSummary = (notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
            channelId = notification.channelId
        )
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
            sbn.tag?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sbnTag", it) }
            notification.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("channelId", it) }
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

    internal data class ActiveGroupEntry(
        val key: String,
        val packageName: String,
        val profileId: Int,
        val groupKey: String?,
        val isGroupSummary: Boolean,
        val isOngoing: Boolean = false,
        val isCall: Boolean = false
    )

    companion object {
        const val TAG = "QrfListener"

        @Volatile
        private var boundInstance: QrfNotificationListenerService? = null

        private val _isListenerBound = MutableStateFlow(false)
        val isListenerBound: StateFlow<Boolean> = _isListenerBound.asStateFlow()

        private val _lastCapturedAtMs = MutableStateFlow<Long?>(null)
        val lastCapturedAtMs: StateFlow<Long?> = _lastCapturedAtMs.asStateFlow()

        private val _lastIngestError = MutableStateFlow<String?>(null)
        val lastIngestError: StateFlow<String?> = _lastIngestError.asStateFlow()

        internal fun recordListenerConnected(instance: QrfNotificationListenerService? = null) {
            boundInstance = instance
            _isListenerBound.value = true
        }

        internal fun recordListenerDisconnected(instance: QrfNotificationListenerService? = null) {
            if (instance == null || boundInstance === instance) {
                boundInstance = null
                _isListenerBound.value = false
            }
        }

        internal fun recordIngestSuccess(timestampMs: Long) {
            _lastCapturedAtMs.value = timestampMs
            _lastIngestError.value = null
        }

        internal fun recordIngestFailure(error: Throwable) {
            _lastIngestError.value = error.javaClass.simpleName.ifBlank { "Exception" }
        }

        internal fun resetTelemetryForTest() {
            boundInstance = null
            _isListenerBound.value = false
            _lastCapturedAtMs.value = null
            _lastIngestError.value = null
        }

        fun requestRebindIfEnabled(context: Context) {
            val appContext = context.applicationContext
            if (NotificationHealthMonitor.isNotificationListenerEnabled(appContext)) {
                runCatching {
                    requestRebind(ComponentName(appContext, QrfNotificationListenerService::class.java))
                }
            }
        }

        internal fun listenerHintsForFocusMode(focusMode: FocusMode): Int =
            when (focusMode) {
                FocusMode.ALL -> 0
                FocusMode.WORK_ONLY,
                FocusMode.URGENT_ONLY,
                FocusMode.SILENT -> HINT_HOST_DISABLE_NOTIFICATION_EFFECTS
            }

        internal fun handleNotificationRemoved(reason: Int): Boolean =
            DeletionDetector.shouldIgnoreRemovalReason(reason)

        internal fun shouldCacheCallerReply(
            outcomeSkipped: Boolean,
            captureDisabled: Boolean,
            isGroupSummary: Boolean,
            packageName: String,
            isGroupConversationExtra: String?,
            channelId: String? = null,
            conversationTitle: String? = null,
            title: String? = null,
            messageSenders: List<String> = emptyList(),
            sbnTag: String? = null,
            shortcutId: String? = null,
            conversationId: String? = null
        ): Boolean {
            if (outcomeSkipped ||
                captureDisabled ||
                isGroupSummary ||
                !WhatsAppCallDetector.isSupportedPackage(packageName)
            ) {
                return false
            }
            if (isGroupConversationExtra == "true") return false
            if (channelId?.lowercase(Locale.ROOT)?.contains("group") == true) return false
            if (listOfNotNull(sbnTag, shortcutId, conversationId).any {
                    it.trim().lowercase(Locale.ROOT).contains("@g.us")
                }
            ) {
                return false
            }

            if (messageSenders.any { it.isBlank() }) return false
            val normalizedSenders = messageSenders
                .map { it.trim().lowercase(Locale.ROOT) }
            if (normalizedSenders.distinct().size > 1) return false

            val cleanedTitle = NotificationParseSupport.stripTrailingMessageCount(title)
            val cleanedConversationTitle = NotificationParseSupport.stripTrailingMessageCount(conversationTitle)
            if (cleanedConversationTitle.isNotEmpty()) {
                if (normalizedSenders.isEmpty()) return false
                val normalizedConversationTitle = cleanedConversationTitle.lowercase(Locale.ROOT)
                if (normalizedSenders.any { it != normalizedConversationTitle }) return false
                if (cleanedTitle.startsWith("$cleanedConversationTitle:", ignoreCase = true)) return false
            } else if (normalizedSenders.isNotEmpty() && cleanedTitle.isNotEmpty()) {
                val normalizedTitle = cleanedTitle.lowercase(Locale.ROOT)
                if (normalizedSenders.any { it != normalizedTitle }) return false
            }

            if (normalizedSenders.isEmpty() && title?.contains(": ") == true) return false

            return true
        }

        internal fun shouldCancelUnparsedNotification(
            focusMode: FocusMode,
            captureDisabled: Boolean,
            isGroupSummary: Boolean,
            isOngoing: Boolean,
            isCall: Boolean
        ): Boolean =
            !captureDisabled && !isGroupSummary && !isOngoing && !isCall && focusMode == FocusMode.SILENT

        internal fun findOrphanedGroupSummaryKeys(
            cancelledKey: String,
            cancelledPackageName: String,
            cancelledProfileId: Int,
            cancelledGroupKey: String?,
            activeEntries: List<ActiveGroupEntry>
        ): List<String> {
            if (cancelledGroupKey.isNullOrBlank()) return emptyList()
            val sameGroup = activeEntries.filter {
                it.packageName == cancelledPackageName &&
                    it.profileId == cancelledProfileId &&
                    it.groupKey == cancelledGroupKey
            }
            val hasRemainingNonSummaryChild = sameGroup.any {
                !it.isGroupSummary && it.key != cancelledKey
            }
            if (hasRemainingNonSummaryChild) return emptyList()
            return sameGroup
                .filter { it.isGroupSummary && it.key != cancelledKey && !it.isOngoing && !it.isCall }
                .map { it.key }
        }

        internal fun tryRegisterActiveWhatsAppCall(
            sbnKey: String,
            callerIdentity: String,
            activeCallKeys: MutableSet<String>,
            activeCallCallers: MutableMap<String, String>
        ): Boolean = synchronized(activeCallCallers) {
            if (activeCallKeys.contains(sbnKey)) return@synchronized false
            val callerAlreadyActive = activeCallCallers.values.contains(callerIdentity)
            activeCallKeys.add(sbnKey)
            activeCallCallers[sbnKey] = callerIdentity
            !callerAlreadyActive
        }

        internal fun unregisterActiveWhatsAppCall(
            sbnKey: String,
            activeCallKeys: MutableSet<String>,
            activeCallCallers: MutableMap<String, String>
        ): Boolean = synchronized(activeCallCallers) {
            activeCallCallers.remove(sbnKey)
            activeCallKeys.remove(sbnKey)
        }

        internal fun handleNonIncomingWhatsAppNotification(
            sbnKey: String,
            input: WhatsAppCallInput,
            activeCallKeys: MutableSet<String>,
            onCallEnded: (String) -> Unit,
            activeCallCallers: MutableMap<String, String>? = null
        ): Boolean {
            val removed = if (activeCallCallers != null) {
                unregisterActiveWhatsAppCall(sbnKey, activeCallKeys, activeCallCallers)
            } else {
                activeCallKeys.remove(sbnKey)
            }
            if (removed) {
                onCallEnded(sbnKey)
            }
            return WhatsAppCallDetector.isOngoingCall(input)
        }

        internal fun applyScreenedCallDecision(
            sbnKey: String,
            decision: CallDecision,
            activeCallKeys: Set<String>,
            declineCall: (String) -> Boolean,
            silenceCall: (String) -> Unit,
            onCallEnded: (String) -> Unit
        ) {
            if (!activeCallKeys.contains(sbnKey)) return
            when (decision) {
                CallDecision.SILENCED -> {
                    silenceCall(sbnKey)
                    if (!activeCallKeys.contains(sbnKey)) {
                        onCallEnded(sbnKey)
                    }
                }
                CallDecision.REJECTED -> {
                    val declined = declineCall(sbnKey)
                    if (!declined && activeCallKeys.contains(sbnKey)) {
                        silenceCall(sbnKey)
                        if (!activeCallKeys.contains(sbnKey)) {
                            onCallEnded(sbnKey)
                        }
                    }
                }
                CallDecision.ALLOWED_ALLOWLIST,
                CallDecision.ALLOWED_REPEAT,
                CallDecision.FAIL_OPEN -> Unit
            }
        }
    }
}
