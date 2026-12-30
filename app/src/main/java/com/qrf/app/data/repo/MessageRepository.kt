package com.qrf.app.data.repo

import androidx.room.withTransaction
import com.qrf.app.data.db.ConversationEntity
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.data.db.MessageEntity
import com.qrf.app.data.db.MessageWithThread
import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.db.SourceAccountEntity
import com.qrf.app.data.db.TriageRuleEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.worker.FtsQuerySanitizer
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.domain.model.SourceAccount
import com.qrf.app.domain.model.TriageRule
import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.ParserRegistry
import com.qrf.app.domain.triage.ActiveMessageSnapshot
import com.qrf.app.domain.triage.DeletionDetector
import com.qrf.app.domain.triage.FocusDecisionEngine
import com.qrf.app.domain.triage.MessageFingerprinter
import com.qrf.app.domain.triage.OtpExtractor
import com.qrf.app.domain.triage.TriageRuleEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class IngestOutcome(
    val sourceAccountId: Long?,
    val threadKeys: Set<String>,
    val insertedCount: Int,
    val duplicateCount: Int,
    val cancelOriginalOsNotification: Boolean,
    val postQrfVipAlert: Boolean,
    val redactLockscreen: Boolean,
    val skipped: Boolean,
    val deletedCount: Int = 0,
    val vipConversationId: Long? = null,
    val vipTitle: String? = null,
    val vipBody: String? = null,
    val vipSourceBadge: String? = null,
    val threadTitles: Set<String> = emptySet(),
    val senders: Set<String> = emptySet(),
    val captureDisabled: Boolean = false
)

enum class QuickThreadRuleOutcome {
    RULE_APPLIED,
    LANE_ONLY_BLANK_TITLE,
    NOT_FOUND
}

internal interface MessagePersistence {
    suspend fun <T> inTransaction(block: suspend () -> T): T
    suspend fun getSourceAccount(packageName: String, profileId: Int): SourceAccountEntity?
    suspend fun getSourceAccountById(id: Long): SourceAccountEntity?
    suspend fun upsertSourceAccountAndGet(
        packageName: String,
        profileId: Int,
        label: String,
        badge: String
    ): SourceAccountEntity
    suspend fun updateSourceAccount(entity: SourceAccountEntity)
    fun observeSourceAccounts(): Flow<List<SourceAccountEntity>>
    suspend fun getEnabledTriageRules(): List<TriageRuleEntity>
    fun observeTriageRules(): Flow<List<TriageRuleEntity>>
    suspend fun insertTriageRule(entity: TriageRuleEntity): Long
    suspend fun updateTriageRule(entity: TriageRuleEntity)
    suspend fun deleteTriageRule(id: Long)
    suspend fun getConversation(sourceAccountId: Long, threadKey: String): ConversationEntity?
    suspend fun upsertConversationAndReturnId(
        sourceAccountId: Long,
        threadKey: String,
        title: String,
        lane: Lane,
        lastMessageAt: Long
    ): Long
    suspend fun getConversationById(id: Long): ConversationEntity?
    fun observeConversations(): Flow<List<ConversationSummary>>
    fun observeConversationSummary(id: Long): Flow<ConversationSummary?>
    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>>
    fun observeDeletedWithThread(): Flow<List<MessageWithThread>>
    suspend fun getRecentActiveMessages(conversationId: Long, limit: Int): List<MessageEntity>
    suspend fun markMessagesDeleted(fingerprints: List<String>, deletedAt: Long): Int
    suspend fun insertMessageIgnore(entity: MessageEntity): Long
    suspend fun updateConversationAfterMessage(
        id: Long,
        title: String,
        lane: Lane,
        lastMessageAt: Long,
        incrementUnread: Int
    )
    suspend fun updateConversationPinned(id: Long, pinned: Boolean)
    suspend fun updateConversationLane(id: Long, lane: Lane, laneOverridden: Boolean)
    suspend fun clearConversationUnread(id: Long)
    fun observeSearchFts(
        matchQuery: String,
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>>
    fun observeFiltered(
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>>
    suspend fun getOldestMessageSentAtMs(): Long?
    suspend fun deleteMessagesOlderThan(cutoffMs: Long): Int
    suspend fun deleteMessagesBySourceAccount(sourceAccountId: Long): Int
    suspend fun deleteConversationsBySourceAccount(sourceAccountId: Long): Int
    suspend fun deleteAllMessages(): Int
    suspend fun deleteAllConversations(): Int
    suspend fun deleteAllCallLogs(): Int
    suspend fun deleteCallLogsOlderThan(cutoffMs: Long): Int
    suspend fun updateConversationSnooze(id: Long, snoozedUntil: Long?)
    suspend fun clearExpiredSnoozes(nowMs: Long): Int
    suspend fun clearExpiredSnoozeById(id: Long, nowMs: Long): Int
}

private class RoomMessagePersistence(
    private val database: QrfDatabase
) : MessagePersistence {
    private val sourceAccountDao = database.sourceAccountDao()
    private val conversationDao = database.conversationDao()
    private val messageDao = database.messageDao()
    private val triageRuleDao = database.triageRuleDao()
    private val callDao = database.callDao()

    override suspend fun <T> inTransaction(block: suspend () -> T): T =
        database.withTransaction(block)

    override suspend fun getSourceAccount(packageName: String, profileId: Int): SourceAccountEntity? =
        sourceAccountDao.getByPackageAndProfile(packageName, profileId)

    override suspend fun getSourceAccountById(id: Long): SourceAccountEntity? =
        sourceAccountDao.getById(id)

    override suspend fun upsertSourceAccountAndGet(
        packageName: String,
        profileId: Int,
        label: String,
        badge: String
    ): SourceAccountEntity {
        val id = sourceAccountDao.upsertAndReturnId(
            packageName = packageName,
            profileId = profileId,
            label = label,
            badge = badge
        )
        return checkNotNull(sourceAccountDao.getById(id)) {
            "Expected source_account id=$id after upsert"
        }
    }

    override suspend fun updateSourceAccount(entity: SourceAccountEntity) {
        sourceAccountDao.update(entity)
    }

    override fun observeSourceAccounts(): Flow<List<SourceAccountEntity>> =
        sourceAccountDao.observeAll()

    override suspend fun getEnabledTriageRules(): List<TriageRuleEntity> =
        triageRuleDao.getEnabled()

    override fun observeTriageRules(): Flow<List<TriageRuleEntity>> =
        triageRuleDao.observeAll()

    override suspend fun insertTriageRule(entity: TriageRuleEntity): Long =
        triageRuleDao.insert(entity)

    override suspend fun updateTriageRule(entity: TriageRuleEntity) {
        triageRuleDao.update(entity)
    }

    override suspend fun deleteTriageRule(id: Long) {
        triageRuleDao.deleteById(id)
    }

    override suspend fun getConversation(sourceAccountId: Long, threadKey: String): ConversationEntity? =
        conversationDao.getByAccountAndThread(sourceAccountId, threadKey)

    override suspend fun upsertConversationAndReturnId(
        sourceAccountId: Long,
        threadKey: String,
        title: String,
        lane: Lane,
        lastMessageAt: Long
    ): Long = conversationDao.upsertAndReturnId(
        sourceAccountId = sourceAccountId,
        threadKey = threadKey,
        title = title,
        lane = lane,
        lastMessageAt = lastMessageAt
    )

    override suspend fun getConversationById(id: Long): ConversationEntity? =
        conversationDao.getById(id)

    override fun observeConversations(): Flow<List<ConversationSummary>> =
        conversationDao.observeSummaries()

    override fun observeConversationSummary(id: Long): Flow<ConversationSummary?> =
        conversationDao.observeSummaryById(id)

    override fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
        messageDao.observeByConversation(conversationId)

    override fun observeDeletedWithThread(): Flow<List<MessageWithThread>> =
        messageDao.observeDeletedWithThread()

    override suspend fun getRecentActiveMessages(conversationId: Long, limit: Int): List<MessageEntity> =
        messageDao.getRecentActiveByConversation(conversationId = conversationId, limit = limit)

    override suspend fun markMessagesDeleted(fingerprints: List<String>, deletedAt: Long): Int =
        if (fingerprints.isEmpty()) 0 else messageDao.markDeletedByFingerprints(fingerprints, deletedAt)

    override suspend fun insertMessageIgnore(entity: MessageEntity): Long =
        messageDao.insertIgnore(entity)

    override suspend fun updateConversationAfterMessage(
        id: Long,
        title: String,
        lane: Lane,
        lastMessageAt: Long,
        incrementUnread: Int
    ) {
        conversationDao.updateAfterMessage(
            id = id,
            title = title,
            lane = lane,
            lastMessageAt = lastMessageAt,
            incrementUnread = incrementUnread
        )
    }

    override suspend fun updateConversationPinned(id: Long, pinned: Boolean) {
        conversationDao.updatePinned(id, pinned)
    }

    override suspend fun updateConversationLane(id: Long, lane: Lane, laneOverridden: Boolean) {
        conversationDao.updateLane(id, lane, laneOverridden)
    }

    override suspend fun clearConversationUnread(id: Long) {
        conversationDao.clearUnread(id)
    }

    override fun observeSearchFts(
        matchQuery: String,
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>> = messageDao.observeSearchFts(
        matchQuery = matchQuery,
        sourceAccountId = sourceAccountId,
        lane = lane,
        deletedOnly = deletedOnly
    )

    override fun observeFiltered(
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>> = messageDao.observeFiltered(
        sourceAccountId = sourceAccountId,
        lane = lane,
        deletedOnly = deletedOnly
    )

    override suspend fun getOldestMessageSentAtMs(): Long? =
        messageDao.getOldestMessageSentAtMs()

    override suspend fun deleteMessagesOlderThan(cutoffMs: Long): Int =
        messageDao.deleteOlderThan(cutoffMs)

    override suspend fun deleteMessagesBySourceAccount(sourceAccountId: Long): Int =
        messageDao.deleteBySourceAccount(sourceAccountId)

    override suspend fun deleteConversationsBySourceAccount(sourceAccountId: Long): Int =
        conversationDao.deleteBySourceAccount(sourceAccountId)

    override suspend fun deleteAllMessages(): Int =
        messageDao.deleteAll()

    override suspend fun deleteAllConversations(): Int =
        conversationDao.deleteAll()

    override suspend fun deleteAllCallLogs(): Int =
        callDao.deleteAllLogs()

    override suspend fun deleteCallLogsOlderThan(cutoffMs: Long): Int =
        callDao.deleteLogsOlderThan(cutoffMs)

    override suspend fun updateConversationSnooze(id: Long, snoozedUntil: Long?) {
        conversationDao.updateSnooze(id, snoozedUntil)
    }

    override suspend fun clearExpiredSnoozes(nowMs: Long): Int =
        conversationDao.clearExpiredSnoozes(nowMs)

    override suspend fun clearExpiredSnoozeById(id: Long, nowMs: Long): Int =
        conversationDao.clearExpiredSnoozeById(id, nowMs)
}

/**
 * Coordinates notification parsing, deduplication, triage, focus evaluation,
 * durable persistence, FTS search, retention pruning, and snooze resurfacing.
 */
class MessageRepository internal constructor(
    private val persistence: MessagePersistence,
    private val preferences: QrfPreferences,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onDataChanged: () -> Unit = {}
) {
    constructor(
        database: QrfDatabase,
        preferences: QrfPreferences,
        onDataChanged: () -> Unit = {}
    ) : this(
        persistence = RoomMessagePersistence(database),
        preferences = preferences,
        onDataChanged = onDataChanged
    )

    private val processedDeletionMarkersLock = Any()
    private val processedDeletionMarkers = object : LinkedHashMap<String, Unit>(
        MAX_PROCESSED_DELETION_MARKERS,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?): Boolean =
            size > MAX_PROCESSED_DELETION_MARKERS
    }

    private val activeBundleLock = Any()
    private val activeBundleFingerprints = object : LinkedHashMap<Pair<Long, String>, Set<String>>(
        MAX_ACTIVE_BUNDLES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<Pair<Long, String>, Set<String>>?
        ): Boolean = size > MAX_ACTIVE_BUNDLES
    }
    private val sbnKeyToBundleKeys = object : LinkedHashMap<String, MutableSet<Pair<Long, String>>>(
        MAX_ACTIVE_BUNDLES,
        0.75f,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, MutableSet<Pair<Long, String>>>?
        ): Boolean = size > MAX_ACTIVE_BUNDLES
    }

    suspend fun ingestNotification(input: NotificationInput): IngestOutcome {
        val settings = preferences.settings.value
        val existingAccount = persistence.getSourceAccount(input.packageName, input.profileId)
        if (existingAccount != null && !existingAccount.captureEnabled) {
            return IngestOutcome(
                sourceAccountId = existingAccount.id,
                threadKeys = emptySet(),
                insertedCount = 0,
                duplicateCount = 0,
                cancelOriginalOsNotification = false,
                postQrfVipAlert = false,
                redactLockscreen = settings.appLockEnabled,
                skipped = true,
                captureDisabled = true
            )
        }

        val parsedMessages = ParserRegistry.parse(input)
        if (parsedMessages.isEmpty()) {
            return IngestOutcome(
                sourceAccountId = existingAccount?.id,
                threadKeys = emptySet(),
                insertedCount = 0,
                duplicateCount = 0,
                cancelOriginalOsNotification = false,
                postQrfVipAlert = false,
                redactLockscreen = settings.appLockEnabled,
                skipped = true
            )
        }

        val (defaultLabel, defaultBadge) = defaultSourceAccountMeta(input.packageName, input.profileId)
        val nowMs = clockMs()
        val newlyProcessedDeletionMarkers = LinkedHashSet<String>()
        val pendingBundleUpdates = LinkedHashMap<Pair<Long, String>, Set<String>>()
        val sbnKey = input.extras["key"]?.trim()?.takeIf { it.isNotEmpty() }

        val outcome = persistence.inTransaction {
            newlyProcessedDeletionMarkers.clear()
            pendingBundleUpdates.clear()
            val accountEntity = existingAccount ?: persistence.upsertSourceAccountAndGet(
                packageName = input.packageName,
                profileId = input.profileId,
                label = defaultLabel,
                badge = defaultBadge
            )
            if (!accountEntity.captureEnabled) {
                return@inTransaction IngestOutcome(
                    sourceAccountId = accountEntity.id,
                    threadKeys = emptySet(),
                    insertedCount = 0,
                    duplicateCount = 0,
                    cancelOriginalOsNotification = false,
                    postQrfVipAlert = false,
                    redactLockscreen = settings.appLockEnabled,
                    skipped = true,
                    captureDisabled = true
                )
            }

            val account = accountEntity.toDomain()
            val rules = persistence.getEnabledTriageRules().map { it.toDomain() }
            val dismissOriginalSetting = settings.dismissOriginalsGlobal || accountEntity.dismissOriginal

            val threadKeys = LinkedHashSet<String>()
            var insertedCount = 0
            var duplicateCount = 0
            var deletedCount = 0
            var postQrfVipAlert = false
            var vipConversationId: Long? = null
            var vipTitle: String? = null
            var vipBody: String? = null
            var vipSourceBadge: String? = null
            var hasDeliverableMessages = false
            var allShouldCancel = true

            for ((threadKey, threadParsed) in parsedMessages.groupBy { it.threadKey }) {
                threadKeys += threadKey
                val effectiveParsed = threadParsed.filter { parsed ->
                    if (!parsed.isDeletionMarker) {
                        true
                    } else {
                        val markerFingerprint = MessageFingerprinter.fingerprint(
                            sourceAccountId = account.id,
                            threadKey = parsed.threadKey,
                            sender = parsed.sender,
                            text = parsed.text,
                            sentAt = parsed.sentAt
                        )
                        if (isDeletionMarkerProcessed(markerFingerprint)) {
                            false
                        } else {
                            newlyProcessedDeletionMarkers += markerFingerprint
                            true
                        }
                    }
                }

                val existingConv = persistence.getConversation(account.id, threadKey)
                val previousBundleFingerprints = if (input.messages.isNotEmpty()) {
                    getActiveBundleFingerprints(account.id, threadKey)
                } else {
                    emptySet()
                }
                if (existingConv != null && effectiveParsed.isNotEmpty()) {
                    val activeSnapshots = persistence.getRecentActiveMessages(
                        conversationId = existingConv.id,
                        limit = RECENT_ACTIVE_MESSAGE_LIMIT
                    ).map {
                        ActiveMessageSnapshot(
                            fingerprint = it.fingerprint,
                            sender = it.sender,
                            text = it.text,
                            sentAt = it.sentAt
                        )
                    }
                    val retracted = DeletionDetector.detectRetractedFingerprints(
                        input = input,
                        parsed = effectiveParsed,
                        activeThreadMessages = activeSnapshots,
                        previousBundleFingerprints = previousBundleFingerprints
                    )
                    if (retracted.isNotEmpty()) {
                        deletedCount += persistence.markMessagesDeleted(retracted, nowMs)
                    }
                }

                val deliverableMessages = effectiveParsed.filterNot { it.isDeletionMarker }
                if (input.messages.isNotEmpty() && deliverableMessages.isNotEmpty()) {
                    pendingBundleUpdates[account.id to threadKey] = deliverableMessages.mapTo(LinkedHashSet()) { parsed ->
                        MessageFingerprinter.fingerprint(
                            sourceAccountId = account.id,
                            threadKey = parsed.threadKey,
                            sender = parsed.sender,
                            text = parsed.text,
                            sentAt = parsed.sentAt
                        )
                    }
                }
                if (deliverableMessages.isEmpty()) {
                    continue
                }
                hasDeliverableMessages = true

                var currentConv = existingConv
                for (parsed in deliverableMessages) {
                    val triage = TriageRuleEngine.evaluate(
                        account = account,
                        message = parsed,
                        currentConversationLane = currentConv?.lane,
                        laneOverridden = currentConv?.laneOverridden ?: false,
                        rules = rules
                    )
                    val decision = FocusDecisionEngine.decide(
                        focusMode = settings.focusMode,
                        triage = triage,
                        dismissOriginalSetting = dismissOriginalSetting,
                        appLockEnabled = settings.appLockEnabled
                    )
                    if (!decision.cancelOriginalOsNotification) {
                        allShouldCancel = false
                    }

                    val conversationId = currentConv?.id ?: persistence.upsertConversationAndReturnId(
                        sourceAccountId = account.id,
                        threadKey = parsed.threadKey,
                        title = parsed.threadTitle,
                        lane = triage.conversationLane,
                        lastMessageAt = parsed.sentAt
                    )
                    if (currentConv == null) {
                        currentConv = persistence.getConversationById(conversationId)
                    }

                    val fingerprint = MessageFingerprinter.fingerprint(
                        sourceAccountId = account.id,
                        threadKey = parsed.threadKey,
                        sender = parsed.sender,
                        text = parsed.text,
                        sentAt = parsed.sentAt
                    )
                    val detectedOtp = OtpExtractor.extract(parsed.text)
                    val insertedRowId = persistence.insertMessageIgnore(
                        MessageEntity(
                            conversationId = conversationId,
                            sender = parsed.sender,
                            text = parsed.text,
                            sentAt = parsed.sentAt,
                            capturedAt = nowMs,
                            fingerprint = fingerprint,
                            deletedAt = null,
                            detectedOtp = detectedOtp,
                            messageLane = triage.messageLane
                        )
                    )

                    if (insertedRowId != -1L) {
                        insertedCount++
                        if (decision.postQrfVipAlert) {
                            postQrfVipAlert = true
                            if (vipTitle == null) {
                                vipConversationId = conversationId
                                vipTitle = parsed.threadTitle
                                vipBody = parsed.text
                                vipSourceBadge = account.badge
                            }
                        }
                        val nextLastMessageAt = maxOf(currentConv?.lastMessageAt ?: parsed.sentAt, parsed.sentAt)
                        persistence.updateConversationAfterMessage(
                            id = conversationId,
                            title = parsed.threadTitle,
                            lane = triage.conversationLane,
                            lastMessageAt = nextLastMessageAt,
                            incrementUnread = 1
                        )
                        currentConv = currentConv?.copy(
                            title = parsed.threadTitle,
                            lane = triage.conversationLane,
                            lastMessageAt = nextLastMessageAt,
                            unreadCount = currentConv.unreadCount + 1
                        )
                    } else {
                        duplicateCount++
                    }
                }
            }

            IngestOutcome(
                sourceAccountId = account.id,
                threadKeys = threadKeys,
                insertedCount = insertedCount,
                duplicateCount = duplicateCount,
                cancelOriginalOsNotification = dismissOriginalSetting || (hasDeliverableMessages && allShouldCancel),
                postQrfVipAlert = postQrfVipAlert,
                redactLockscreen = settings.appLockEnabled,
                skipped = false,
                deletedCount = deletedCount,
                vipConversationId = vipConversationId,
                vipTitle = vipTitle,
                vipBody = vipBody,
                vipSourceBadge = vipSourceBadge,
                threadTitles = parsedMessages.mapNotNullTo(LinkedHashSet()) { it.threadTitle.trim().takeIf(String::isNotEmpty) },
                senders = parsedMessages.mapNotNullTo(LinkedHashSet()) { it.sender.trim().takeIf(String::isNotEmpty) }
            )
        }
        recordProcessedDeletionMarkers(newlyProcessedDeletionMarkers)
        recordActiveBundles(sbnKey, pendingBundleUpdates)
        return outcome
    }

    fun clearActiveBundle(sbnKey: String) {
        val trimmed = sbnKey.trim()
        if (trimmed.isEmpty()) return
        synchronized(activeBundleLock) {
            val keys = sbnKeyToBundleKeys.remove(trimmed) ?: return
            for (bundleKey in keys) {
                activeBundleFingerprints.remove(bundleKey)
            }
        }
    }

    private fun getActiveBundleFingerprints(sourceAccountId: Long, threadKey: String): Set<String> =
        synchronized(activeBundleLock) {
            activeBundleFingerprints[sourceAccountId to threadKey] ?: emptySet()
        }

    private fun recordActiveBundles(
        sbnKey: String?,
        updates: Map<Pair<Long, String>, Set<String>>
    ) {
        if (updates.isEmpty()) return
        synchronized(activeBundleLock) {
            for ((bundleKey, fingerprints) in updates) {
                activeBundleFingerprints[bundleKey] = fingerprints
                if (sbnKey != null) {
                    val iterator = sbnKeyToBundleKeys.entries.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (entry.key != sbnKey && entry.value.remove(bundleKey) && entry.value.isEmpty()) {
                            iterator.remove()
                        }
                    }
                    sbnKeyToBundleKeys.getOrPut(sbnKey) { LinkedHashSet() }.add(bundleKey)
                }
            }
        }
    }

    private fun isDeletionMarkerProcessed(fingerprint: String): Boolean =
        synchronized(processedDeletionMarkersLock) {
            processedDeletionMarkers.containsKey(fingerprint)
        }

    private fun recordProcessedDeletionMarkers(fingerprints: Collection<String>) {
        if (fingerprints.isEmpty()) return
        synchronized(processedDeletionMarkersLock) {
            for (fingerprint in fingerprints) {
                processedDeletionMarkers[fingerprint] = Unit
            }
        }
    }

    fun searchMessages(
        query: String,
        sourceAccountId: Long? = null,
        lane: Lane? = null,
        deletedOnly: Boolean = false
    ): Flow<List<MessageWithThread>> {
        if (query.isBlank()) {
            return persistence.observeFiltered(
                sourceAccountId = sourceAccountId,
                lane = lane,
                deletedOnly = deletedOnly
            )
        }
        val safeMatchQuery = FtsQuerySanitizer.toSafeMatchQuery(query)
        if (safeMatchQuery.isEmpty()) {
            return flowOf(emptyList())
        }
        return persistence.observeSearchFts(
            matchQuery = safeMatchQuery,
            sourceAccountId = sourceAccountId,
            lane = lane,
            deletedOnly = deletedOnly
        )
    }

    suspend fun getOldestMessageSentAtMs(): Long? =
        persistence.getOldestMessageSentAtMs()

    suspend fun pruneOlderThan(cutoffMs: Long): Int = persistence.inTransaction {
        val prunedMessages = persistence.deleteMessagesOlderThan(cutoffMs)
        val prunedLogs = persistence.deleteCallLogsOlderThan(cutoffMs)
        prunedMessages + prunedLogs
    }

    suspend fun getConversationById(id: Long): ConversationEntity? =
        persistence.getConversationById(id)

    fun observeConversations(): Flow<List<ConversationSummary>> =
        persistence.observeConversations()

    fun observeConversationSummary(id: Long): Flow<ConversationSummary?> =
        persistence.observeConversationSummary(id)

    fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
        persistence.observeMessages(conversationId)

    fun observeDeletedMessages(): Flow<List<MessageWithThread>> =
        persistence.observeDeletedWithThread()

    fun observeSourceAccounts(): Flow<List<SourceAccountEntity>> =
        persistence.observeSourceAccounts()

    suspend fun upsertSourceAccount(
        packageName: String,
        profileId: Int,
        label: String,
        badge: String,
        captureEnabled: Boolean = true,
        dismissOriginal: Boolean = false
    ): Long = persistence.inTransaction {
        val pkg = packageName.trim()
        val resolvedLabel = label.trim().ifBlank { defaultSourceAccountMeta(pkg, profileId).first }
        val resolvedBadge = badge.trim().ifBlank { defaultSourceAccountMeta(pkg, profileId).second }
        val existing = persistence.getSourceAccount(pkg, profileId)
        if (existing != null) {
            persistence.updateSourceAccount(
                existing.copy(
                    label = resolvedLabel,
                    badge = resolvedBadge,
                    captureEnabled = captureEnabled,
                    dismissOriginal = dismissOriginal
                )
            )
            existing.id
        } else {
            val inserted = persistence.upsertSourceAccountAndGet(
                packageName = pkg,
                profileId = profileId,
                label = resolvedLabel,
                badge = resolvedBadge
            )
            if (!captureEnabled || dismissOriginal) {
                persistence.updateSourceAccount(
                    inserted.copy(
                        captureEnabled = captureEnabled,
                        dismissOriginal = dismissOriginal
                    )
                )
            }
            inserted.id
        }
    }

    suspend fun updateSourceAccount(entity: SourceAccountEntity) {
        persistence.updateSourceAccount(entity)
    }

    suspend fun setSourceAccountCapture(
        sourceAccountId: Long,
        enabled: Boolean,
        wipeHistory: Boolean = false
    ): Boolean {
        val updated = persistence.inTransaction {
            val account = persistence.getSourceAccountById(sourceAccountId) ?: return@inTransaction false
            persistence.updateSourceAccount(account.copy(captureEnabled = enabled))
            if (!enabled && wipeHistory) {
                persistence.deleteMessagesBySourceAccount(account.id)
                persistence.deleteConversationsBySourceAccount(account.id)
            }
            true
        }
        if (updated && !enabled) {
            onDataChanged()
        }
        return updated
    }

    suspend fun setSourceAccountCapture(
        account: SourceAccountEntity,
        enabled: Boolean,
        wipeHistory: Boolean = false
    ) {
        persistence.inTransaction {
            persistence.updateSourceAccount(account.copy(captureEnabled = enabled))
            if (!enabled && wipeHistory) {
                persistence.deleteMessagesBySourceAccount(account.id)
                persistence.deleteConversationsBySourceAccount(account.id)
            }
        }
        if (!enabled) {
            onDataChanged()
        }
    }

    suspend fun createQuickThreadRule(
        conversationId: Long,
        lane: Lane,
        isVip: Boolean
    ): QuickThreadRuleOutcome {
        var dataChanged = false
        val outcome = persistence.inTransaction {
            val conversation = persistence.getConversationById(conversationId)
                ?: return@inTransaction QuickThreadRuleOutcome.NOT_FOUND
            val pattern = conversation.title.trim()
            if (pattern.isEmpty()) {
                if (!isVip) {
                    persistence.updateConversationLane(
                        id = conversationId,
                        lane = lane,
                        laneOverridden = true
                    )
                    dataChanged = true
                }
                return@inTransaction QuickThreadRuleOutcome.LANE_ONLY_BLANK_TITLE
            }
            val matchingRules = persistence.getEnabledTriageRules().filter { rule ->
                rule.enabled &&
                    rule.matchType == MatchType.SENDER_OR_TITLE &&
                    rule.pattern.trim().equals(pattern, ignoreCase = true)
            }
            val hasExactMatch = matchingRules.any { rule ->
                rule.lane == lane && rule.isVip == isVip
            }
            for (rule in matchingRules) {
                if (rule.lane != lane || rule.isVip != isVip) {
                    persistence.updateTriageRule(rule.copy(enabled = false))
                }
            }
            if (!hasExactMatch) {
                persistence.insertTriageRule(
                    TriageRuleEntity(
                        lane = lane,
                        matchType = MatchType.SENDER_OR_TITLE,
                        pattern = pattern,
                        isVip = isVip,
                        enabled = true,
                        priority = if (isVip) 20 else 10
                    )
                )
            }
            persistence.updateConversationLane(
                id = conversationId,
                lane = lane,
                laneOverridden = true
            )
            dataChanged = true
            QuickThreadRuleOutcome.RULE_APPLIED
        }
        if (dataChanged) {
            onDataChanged()
        }
        return outcome
    }

    fun observeTriageRules(): Flow<List<TriageRuleEntity>> =
        persistence.observeTriageRules()

    suspend fun saveTriageRule(entity: TriageRuleEntity): Long {
        val normalized = entity.copy(pattern = entity.pattern.trim())
        return if (normalized.id == 0L) {
            persistence.insertTriageRule(normalized)
        } else {
            persistence.updateTriageRule(normalized)
            normalized.id
        }
    }

    suspend fun deleteTriageRule(id: Long) {
        persistence.deleteTriageRule(id)
    }

    suspend fun setConversationPinned(id: Long, pinned: Boolean) {
        persistence.updateConversationPinned(id, pinned)
    }

    suspend fun setConversationLaneOverride(id: Long, lane: Lane, overridden: Boolean) {
        persistence.updateConversationLane(id, lane, overridden)
        onDataChanged()
    }

    suspend fun markConversationRead(id: Long) {
        persistence.clearConversationUnread(id)
        onDataChanged()
    }

    suspend fun eraseAllHistory() {
        persistence.inTransaction {
            persistence.deleteAllMessages()
            persistence.deleteAllConversations()
            persistence.deleteAllCallLogs()
        }
        onDataChanged()
    }

    suspend fun updateConversationSnooze(id: Long, snoozedUntil: Long?) {
        persistence.updateConversationSnooze(id, snoozedUntil)
    }

    suspend fun clearExpiredSnoozes(nowMs: Long = clockMs()): Int =
        persistence.clearExpiredSnoozes(nowMs)

    suspend fun clearExpiredSnoozeForConversation(id: Long, nowMs: Long = clockMs()): Boolean =
        persistence.clearExpiredSnoozeById(id, nowMs) > 0

    private fun SourceAccountEntity.toDomain(): SourceAccount = SourceAccount(
        id = id,
        packageName = packageName,
        profileId = profileId,
        label = label,
        badge = badge,
        captureEnabled = captureEnabled,
        dismissOriginal = dismissOriginal
    )

    private fun TriageRuleEntity.toDomain(): TriageRule = TriageRule(
        id = id,
        lane = lane,
        matchType = matchType,
        pattern = pattern,
        isVip = isVip,
        enabled = enabled,
        priority = priority
    )

    companion object {
        const val PKG_WHATSAPP = "com.whatsapp"
        const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        const val PKG_SLACK = "com.Slack"
        private const val RECENT_ACTIVE_MESSAGE_LIMIT = 50
        private const val MAX_PROCESSED_DELETION_MARKERS = 1_000
        private const val MAX_ACTIVE_BUNDLES = 256

        internal fun defaultSourceAccountMeta(packageName: String, profileId: Int): Pair<String, String> =
            when (packageName) {
                PKG_WHATSAPP -> {
                    if (profileId == 0) "WhatsApp" to "WA" else "WhatsApp Dual" to "WA Dual"
                }
                PKG_WHATSAPP_BUSINESS -> {
                    if (profileId == 0) "WhatsApp Business" to "WA Biz" else "WhatsApp Business Dual" to "WA Biz Dual"
                }
                PKG_SLACK -> {
                    if (profileId == 0) "Slack" to "Slack" else "Slack Dual" to "Slack $profileId"
                }
                else -> {
                    val base = packageName
                        .substringAfterLast('.')
                        .replaceFirstChar { it.uppercaseChar() }
                        .ifBlank { packageName }
                    val label = if (profileId == 0) base else "$base ($profileId)"
                    val badge = if (profileId == 0) base.take(10) else "${base.take(7)} $profileId"
                    label to badge
                }
            }
    }
}
