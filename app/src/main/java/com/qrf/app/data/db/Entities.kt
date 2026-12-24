package com.qrf.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType

@Entity(
    tableName = "source_account",
    indices = [
        Index(value = ["packageName", "profileId"], unique = true)
    ]
)
data class SourceAccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val packageName: String,
    val profileId: Int,
    val label: String,
    val badge: String,
    val captureEnabled: Boolean = true,
    val dismissOriginal: Boolean = false
)

@Entity(
    tableName = "conversation",
    foreignKeys = [
        ForeignKey(
            entity = SourceAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["sourceAccountId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["sourceAccountId", "threadKey"], unique = true),
        Index(value = ["lane", "pinned", "lastMessageAt"])
    ]
)
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sourceAccountId: Long,
    val threadKey: String,
    val title: String,
    val lane: Lane = Lane.DEFAULT,
    val laneOverridden: Boolean = false,
    val pinned: Boolean = false,
    val unreadCount: Int = 0,
    val snoozedUntil: Long? = null,
    val lastMessageAt: Long
)

@Entity(
    tableName = "message",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["fingerprint"], unique = true),
        Index(value = ["conversationId", "sentAt"]),
        Index(value = ["deletedAt"])
    ]
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val conversationId: Long,
    val sender: String,
    val text: String,
    val sentAt: Long,
    val capturedAt: Long,
    val fingerprint: String,
    val deletedAt: Long? = null,
    val detectedOtp: String? = null,
    val messageLane: Lane = Lane.DEFAULT
)

@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "message_fts")
data class MessageFtsEntity(
    val text: String,
    val sender: String
)

@Entity(
    tableName = "triage_rule",
    indices = [
        Index(value = ["enabled", "lane"])
    ]
)
data class TriageRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val lane: Lane,
    val matchType: MatchType,
    val pattern: String,
    val isVip: Boolean = false,
    val enabled: Boolean = true,
    val priority: Int = 0
)

@Entity(
    tableName = "call_entry",
    indices = [
        Index(value = ["normalizedNumber", "listType"], unique = true)
    ]
)
data class CallEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val normalizedNumber: String,
    val displayName: String,
    val listType: CallListType,
    val rejectInsteadOfSilence: Boolean = false,
    val createdAt: Long
)

@Entity(
    tableName = "call_log",
    indices = [
        Index(value = ["calledAt"]),
        Index(value = ["normalizedNumber", "calledAt"])
    ]
)
data class CallLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val normalizedNumber: String?,
    val rawNumber: String?,
    val contactName: String?,
    val calledAt: Long,
    val callMode: CallMode,
    val decision: CallDecision,
    val autoSmsSent: Boolean = false
)
