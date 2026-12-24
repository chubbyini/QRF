package com.qrf.app.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.Lane
import kotlinx.coroutines.flow.Flow

@Dao
interface SourceAccountDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: SourceAccountEntity): Long

    @Query("SELECT * FROM source_account WHERE packageName = :packageName AND profileId = :profileId LIMIT 1")
    suspend fun getByPackageAndProfile(packageName: String, profileId: Int): SourceAccountEntity?

    @Query("SELECT * FROM source_account WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SourceAccountEntity?

    @Query("SELECT * FROM source_account ORDER BY label ASC, profileId ASC")
    suspend fun getAll(): List<SourceAccountEntity>

    @Query("SELECT * FROM source_account ORDER BY label ASC, profileId ASC")
    fun observeAll(): Flow<List<SourceAccountEntity>>

    @Update
    suspend fun update(entity: SourceAccountEntity)

    @Transaction
    suspend fun upsertAndReturnId(
        packageName: String,
        profileId: Int,
        label: String,
        badge: String,
        captureEnabled: Boolean = true,
        dismissOriginal: Boolean = false
    ): Long {
        val insertedId = insertIgnore(
            SourceAccountEntity(
                packageName = packageName,
                profileId = profileId,
                label = label,
                badge = badge,
                captureEnabled = captureEnabled,
                dismissOriginal = dismissOriginal
            )
        )
        if (insertedId != -1L) return insertedId
        return checkNotNull(getByPackageAndProfile(packageName, profileId)) {
            "Expected existing source_account for ($packageName, $profileId) after IGNORE conflict"
        }.id
    }
}

data class LaneUnreadCount(
    val lane: Lane,
    val unread: Int
)

data class ConversationSummary(
    @Embedded val conversation: ConversationEntity,
    val sourceLabel: String,
    val sourceBadge: String,
    val packageName: String,
    val profileId: Int,
    val lastMessageText: String?,
    val lastMessageSender: String?,
    val lastMessageDeleted: Boolean,
    val hasOtp: Boolean,
    val hasDeleted: Boolean,
    val hasUrgentMessage: Boolean
)

@Dao
interface ConversationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: ConversationEntity): Long

    @Query("SELECT * FROM conversation WHERE sourceAccountId = :sourceAccountId AND threadKey = :threadKey LIMIT 1")
    suspend fun getByAccountAndThread(sourceAccountId: Long, threadKey: String): ConversationEntity?

    @Query("SELECT * FROM conversation WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ConversationEntity?

    @Query("SELECT * FROM conversation ORDER BY pinned DESC, lastMessageAt DESC")
    fun observeAll(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversation WHERE lane = :lane ORDER BY pinned DESC, lastMessageAt DESC")
    fun observeByLane(lane: Lane): Flow<List<ConversationEntity>>

    @Query(
        "SELECT c.*, " +
            "s.label AS sourceLabel, " +
            "s.badge AS sourceBadge, " +
            "s.packageName AS packageName, " +
            "s.profileId AS profileId, " +
            "(SELECT m.text FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1) AS lastMessageText, " +
            "(SELECT m.sender FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1) AS lastMessageSender, " +
            "COALESCE((SELECT CASE WHEN m.deletedAt IS NOT NULL THEN 1 ELSE 0 END FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1), 0) AS lastMessageDeleted, " +
            "EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.detectedOtp IS NOT NULL AND m.deletedAt IS NULL) AS hasOtp, " +
            "EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.deletedAt IS NOT NULL) AS hasDeleted, " +
            "(c.laneOverridden = 0 AND c.unreadCount > 0 AND EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.messageLane = :urgentLane AND m.deletedAt IS NULL)) AS hasUrgentMessage " +
            "FROM conversation c " +
            "INNER JOIN source_account s ON c.sourceAccountId = s.id " +
            "ORDER BY c.pinned DESC, c.lastMessageAt DESC"
    )
    fun observeSummaries(urgentLane: Lane = Lane.URGENT): Flow<List<ConversationSummary>>

    @Query(
        "SELECT c.*, " +
            "s.label AS sourceLabel, " +
            "s.badge AS sourceBadge, " +
            "s.packageName AS packageName, " +
            "s.profileId AS profileId, " +
            "(SELECT m.text FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1) AS lastMessageText, " +
            "(SELECT m.sender FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1) AS lastMessageSender, " +
            "COALESCE((SELECT CASE WHEN m.deletedAt IS NOT NULL THEN 1 ELSE 0 END FROM message m WHERE m.conversationId = c.id ORDER BY m.sentAt DESC, m.id DESC LIMIT 1), 0) AS lastMessageDeleted, " +
            "EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.detectedOtp IS NOT NULL AND m.deletedAt IS NULL) AS hasOtp, " +
            "EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.deletedAt IS NOT NULL) AS hasDeleted, " +
            "(c.laneOverridden = 0 AND c.unreadCount > 0 AND EXISTS(SELECT 1 FROM message m WHERE m.conversationId = c.id AND m.messageLane = :urgentLane AND m.deletedAt IS NULL)) AS hasUrgentMessage " +
            "FROM conversation c " +
            "INNER JOIN source_account s ON c.sourceAccountId = s.id " +
            "WHERE c.id = :id " +
            "LIMIT 1"
    )
    fun observeSummaryById(id: Long, urgentLane: Lane = Lane.URGENT): Flow<ConversationSummary?>

    @Update
    suspend fun update(entity: ConversationEntity)

    @Query("UPDATE conversation SET pinned = :pinned WHERE id = :id")
    suspend fun updatePinned(id: Long, pinned: Boolean)

    @Query("UPDATE conversation SET lane = :lane, laneOverridden = :laneOverridden WHERE id = :id")
    suspend fun updateLane(id: Long, lane: Lane, laneOverridden: Boolean)

    @Query("UPDATE conversation SET unreadCount = 0 WHERE id = :id")
    suspend fun clearUnread(id: Long)

    @Query("DELETE FROM conversation WHERE sourceAccountId = :sourceAccountId")
    suspend fun deleteBySourceAccount(sourceAccountId: Long): Int

    @Query("SELECT lane, COALESCE(SUM(unreadCount), 0) AS unread FROM conversation GROUP BY lane")
    suspend fun getUnreadCountsByLane(): List<LaneUnreadCount>

    @Query("DELETE FROM conversation")
    suspend fun deleteAll(): Int

    @Query("UPDATE conversation SET snoozedUntil = :snoozedUntil WHERE id = :id")
    suspend fun updateSnooze(id: Long, snoozedUntil: Long?)

    @Query("UPDATE conversation SET snoozedUntil = NULL WHERE snoozedUntil IS NOT NULL AND snoozedUntil <= :nowMs")
    suspend fun clearExpiredSnoozes(nowMs: Long): Int

    @Query("UPDATE conversation SET snoozedUntil = NULL WHERE id = :id AND snoozedUntil IS NOT NULL AND snoozedUntil <= :nowMs")
    suspend fun clearExpiredSnoozeById(id: Long, nowMs: Long): Int

    @Query(
        "UPDATE conversation SET title = :title, lane = :lane, lastMessageAt = :lastMessageAt, " +
            "unreadCount = unreadCount + :incrementUnread WHERE id = :id"
    )
    suspend fun updateAfterMessage(
        id: Long,
        title: String,
        lane: Lane,
        lastMessageAt: Long,
        incrementUnread: Int
    )

    @Transaction
    suspend fun upsertAndReturnId(
        sourceAccountId: Long,
        threadKey: String,
        title: String,
        lane: Lane = Lane.DEFAULT,
        lastMessageAt: Long
    ): Long {
        val insertedId = insertIgnore(
            ConversationEntity(
                sourceAccountId = sourceAccountId,
                threadKey = threadKey,
                title = title,
                lane = lane,
                lastMessageAt = lastMessageAt
            )
        )
        if (insertedId != -1L) return insertedId
        return checkNotNull(getByAccountAndThread(sourceAccountId, threadKey)) {
            "Expected existing conversation for ($sourceAccountId, $threadKey) after IGNORE conflict"
        }.id
    }
}

data class MessageWithThread(
    @Embedded val message: MessageEntity,
    val sourceAccountId: Long,
    val threadKey: String,
    val threadTitle: String,
    val conversationLane: Lane,
    val sourceLabel: String,
    val sourceBadge: String,
    val packageName: String,
    val profileId: Int
)

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: MessageEntity): Long

    @Query("SELECT * FROM message WHERE conversationId = :conversationId ORDER BY sentAt ASC, id ASC")
    suspend fun getByConversation(conversationId: Long): List<MessageEntity>

    @Query(
        "SELECT * FROM message " +
            "WHERE conversationId = :conversationId AND deletedAt IS NULL " +
            "ORDER BY sentAt DESC, id DESC LIMIT :limit"
    )
    suspend fun getRecentActiveByConversation(conversationId: Long, limit: Int = 50): List<MessageEntity>

    @Query("SELECT * FROM message WHERE conversationId = :conversationId ORDER BY sentAt ASC, id ASC")
    fun observeByConversation(conversationId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM message WHERE fingerprint = :fingerprint LIMIT 1")
    suspend fun getByFingerprint(fingerprint: String): MessageEntity?

    @Query("SELECT * FROM message WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC, id DESC")
    fun observeDeleted(): Flow<List<MessageEntity>>

    @Query(
        "SELECT m.*, " +
            "c.sourceAccountId AS sourceAccountId, " +
            "c.threadKey AS threadKey, " +
            "c.title AS threadTitle, " +
            "c.lane AS conversationLane, " +
            "s.label AS sourceLabel, " +
            "s.badge AS sourceBadge, " +
            "s.packageName AS packageName, " +
            "s.profileId AS profileId " +
            "FROM message m " +
            "INNER JOIN conversation c ON m.conversationId = c.id " +
            "INNER JOIN source_account s ON c.sourceAccountId = s.id " +
            "WHERE m.deletedAt IS NOT NULL " +
            "ORDER BY m.deletedAt DESC, m.id DESC"
    )
    fun observeDeletedWithThread(): Flow<List<MessageWithThread>>

    @Query("UPDATE message SET deletedAt = :deletedAt WHERE fingerprint IN (:fingerprints) AND deletedAt IS NULL")
    suspend fun markDeletedByFingerprints(fingerprints: List<String>, deletedAt: Long): Int

    @Query(
        "SELECT m.* FROM message m " +
            "INNER JOIN message_fts f ON m.id = f.rowid " +
            "WHERE message_fts MATCH :matchQuery " +
            "ORDER BY m.sentAt DESC, m.id DESC"
    )
    suspend fun searchFts(matchQuery: String): List<MessageEntity>

    @Query(
        "SELECT m.*, " +
            "c.sourceAccountId AS sourceAccountId, " +
            "c.threadKey AS threadKey, " +
            "c.title AS threadTitle, " +
            "c.lane AS conversationLane, " +
            "s.label AS sourceLabel, " +
            "s.badge AS sourceBadge, " +
            "s.packageName AS packageName, " +
            "s.profileId AS profileId " +
            "FROM message m " +
            "INNER JOIN message_fts f ON m.id = f.rowid " +
            "INNER JOIN conversation c ON m.conversationId = c.id " +
            "INNER JOIN source_account s ON c.sourceAccountId = s.id " +
            "WHERE message_fts MATCH :matchQuery " +
            "AND (:sourceAccountId IS NULL OR c.sourceAccountId = :sourceAccountId) " +
            "AND (:lane IS NULL OR m.messageLane = :lane OR c.lane = :lane) " +
            "AND (:deletedOnly = 0 OR m.deletedAt IS NOT NULL) " +
            "ORDER BY m.sentAt DESC, m.id DESC"
    )
    fun observeSearchFts(
        matchQuery: String,
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>>

    @Query(
        "SELECT m.*, " +
            "c.sourceAccountId AS sourceAccountId, " +
            "c.threadKey AS threadKey, " +
            "c.title AS threadTitle, " +
            "c.lane AS conversationLane, " +
            "s.label AS sourceLabel, " +
            "s.badge AS sourceBadge, " +
            "s.packageName AS packageName, " +
            "s.profileId AS profileId " +
            "FROM message m " +
            "INNER JOIN conversation c ON m.conversationId = c.id " +
            "INNER JOIN source_account s ON c.sourceAccountId = s.id " +
            "WHERE (:sourceAccountId IS NULL OR c.sourceAccountId = :sourceAccountId) " +
            "AND (:lane IS NULL OR m.messageLane = :lane OR c.lane = :lane) " +
            "AND (:deletedOnly = 0 OR m.deletedAt IS NOT NULL) " +
            "ORDER BY m.sentAt DESC, m.id DESC"
    )
    fun observeFiltered(
        sourceAccountId: Long?,
        lane: Lane?,
        deletedOnly: Boolean
    ): Flow<List<MessageWithThread>>

    @Query("SELECT COUNT(*) FROM message WHERE deletedAt IS NOT NULL AND deletedAt >= :sinceMs")
    suspend fun countDeletedSince(sinceMs: Long): Int

    @Query("SELECT MIN(sentAt) FROM message")
    suspend fun getOldestMessageSentAtMs(): Long?

    @Query("DELETE FROM message WHERE sentAt < :cutoffMs")
    suspend fun deleteOlderThan(cutoffMs: Long): Int

    @Query(
        "DELETE FROM message WHERE conversationId IN " +
            "(SELECT id FROM conversation WHERE sourceAccountId = :sourceAccountId)"
    )
    suspend fun deleteBySourceAccount(sourceAccountId: Long): Int

    @Query("DELETE FROM message")
    suspend fun deleteAll(): Int
}

@Dao
interface TriageRuleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TriageRuleEntity): Long

    @Update
    suspend fun update(entity: TriageRuleEntity)

    @Query("DELETE FROM triage_rule WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM triage_rule WHERE enabled = 1 ORDER BY priority DESC, id ASC")
    suspend fun getEnabled(): List<TriageRuleEntity>

    @Query("SELECT * FROM triage_rule ORDER BY lane ASC, priority DESC, id ASC")
    fun observeAll(): Flow<List<TriageRuleEntity>>
}

@Dao
interface CallDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntryIgnore(entry: CallEntryEntity): Long

    @Query("DELETE FROM call_entry WHERE id = :id")
    suspend fun deleteEntryById(id: Long)

    @Query("SELECT * FROM call_entry WHERE listType = :listType ORDER BY displayName ASC, normalizedNumber ASC")
    suspend fun getEntriesByType(listType: CallListType): List<CallEntryEntity>

    @Query("SELECT * FROM call_entry ORDER BY listType ASC, displayName ASC, normalizedNumber ASC")
    suspend fun getAllEntries(): List<CallEntryEntity>

    @Query("SELECT * FROM call_entry ORDER BY listType ASC, displayName ASC, normalizedNumber ASC")
    fun observeEntries(): Flow<List<CallEntryEntity>>

    @Insert
    suspend fun insertLog(entry: CallLogEntity): Long

    @Query("UPDATE call_log SET autoSmsSent = :autoSmsSent WHERE id = :id")
    suspend fun updateLogAutoSmsSent(id: Long, autoSmsSent: Boolean)

    @Query(
        "SELECT * FROM call_log WHERE normalizedNumber = :normalizedNumber AND calledAt >= :sinceMs " +
            "ORDER BY calledAt DESC"
    )
    suspend fun getRecentCallsForNumber(normalizedNumber: String, sinceMs: Long): List<CallLogEntity>

    @Query(
        "SELECT calledAt FROM call_log " +
            "WHERE normalizedNumber = :normalizedNumber " +
            "AND calledAt >= :sinceMs " +
            "AND NOT (callMode = :blockListMode AND decision IN (:silenced, :rejected)) " +
            "ORDER BY calledAt DESC"
    )
    suspend fun getRecentNonBlockedCallTimestamps(
        normalizedNumber: String,
        sinceMs: Long,
        blockListMode: CallMode = CallMode.BLOCK_LIST,
        silenced: CallDecision = CallDecision.SILENCED,
        rejected: CallDecision = CallDecision.REJECTED
    ): List<Long>

    @Query(
        "SELECT MAX(calledAt) FROM call_log " +
            "WHERE normalizedNumber = :normalizedNumber AND autoSmsSent = 1"
    )
    suspend fun getLastAutoSmsSentAt(normalizedNumber: String): Long?

    @Query("SELECT * FROM call_log ORDER BY calledAt DESC, id DESC")
    fun observeCallLog(): Flow<List<CallLogEntity>>

    @Query("SELECT COUNT(*) FROM call_log WHERE calledAt >= :sinceMs")
    suspend fun countScreenedSince(sinceMs: Long): Int

    @Query("DELETE FROM call_log WHERE calledAt < :cutoffMs")
    suspend fun deleteLogsOlderThan(cutoffMs: Long): Int

    @Query("DELETE FROM call_log")
    suspend fun deleteAllLogs(): Int
}
