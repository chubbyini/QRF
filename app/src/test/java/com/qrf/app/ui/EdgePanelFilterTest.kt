package com.qrf.app.ui

import com.qrf.app.data.db.ConversationEntity
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.edge.EdgePanelFilter
import com.qrf.app.ui.edge.EdgePanelState
import org.junit.Assert.assertEquals
import org.junit.Test

class EdgePanelFilterTest {

    private fun sampleConversation(
        id: Long,
        title: String = "Thread $id",
        lane: Lane = Lane.DEFAULT,
        laneOverridden: Boolean = false,
        pinned: Boolean = false,
        snoozedUntil: Long? = null,
        lastMessageAt: Long = 1_700_000_000_000L + id,
        hasUrgentMessage: Boolean = false
    ): ConversationSummary = ConversationSummary(
        conversation = ConversationEntity(
            id = id,
            sourceAccountId = 10L,
            threadKey = "thread-$id",
            title = title,
            lane = lane,
            laneOverridden = laneOverridden,
            pinned = pinned,
            unreadCount = 1,
            snoozedUntil = snoozedUntil,
            lastMessageAt = lastMessageAt
        ),
        sourceLabel = "WhatsApp",
        sourceBadge = "WA",
        packageName = "com.whatsapp",
        profileId = 0,
        lastMessageText = "Message $id",
        lastMessageSender = "Sender $id",
        lastMessageDeleted = false,
        hasOtp = false,
        hasDeleted = false,
        hasUrgentMessage = hasUrgentMessage
    )

    @Test
    fun `ALL returns all non-snoozed conversations across all lanes sorted pinned DESC then lastMessageAt DESC without 6-item cap`() {
        val nowMs = 2_000_000_000_000L
        val conversations = listOf(
            sampleConversation(id = 1L, lane = Lane.URGENT, lastMessageAt = 100L),
            sampleConversation(id = 2L, lane = Lane.DEFAULT, lastMessageAt = 900L),
            sampleConversation(id = 3L, lane = Lane.NOISE, lastMessageAt = 800L),
            sampleConversation(id = 4L, lane = Lane.WORK, lastMessageAt = 700L),
            sampleConversation(id = 5L, lane = Lane.DEFAULT, pinned = true, lastMessageAt = 50L),
            sampleConversation(id = 6L, lane = Lane.NOISE, lastMessageAt = 600L),
            sampleConversation(id = 7L, lane = Lane.WORK, lastMessageAt = 500L),
            sampleConversation(id = 8L, lane = Lane.DEFAULT, lastMessageAt = 400L)
        )

        val result = EdgePanelState.filterConversations(
            conversations = conversations,
            filter = EdgePanelFilter.ALL,
            nowMs = nowMs
        )

        assertEquals(8, result.size)
        assertEquals(
            listOf(5L, 2L, 3L, 4L, 6L, 7L, 8L, 1L),
            result.map { it.conversation.id }
        )
    }

    @Test
    fun `URGENT includes Lane URGENT and non-overridden hasUrgentMessage sorted pinned DESC then lastMessageAt DESC`() {
        val nowMs = 2_000_000_000_000L
        val conversations = listOf(
            sampleConversation(id = 1L, lane = Lane.URGENT, lastMessageAt = 100L),
            sampleConversation(id = 2L, lane = Lane.DEFAULT, laneOverridden = false, hasUrgentMessage = true, lastMessageAt = 500L),
            sampleConversation(id = 3L, lane = Lane.WORK, laneOverridden = true, hasUrgentMessage = true, lastMessageAt = 900L),
            sampleConversation(id = 4L, lane = Lane.DEFAULT, pinned = true, laneOverridden = false, hasUrgentMessage = true, lastMessageAt = 50L),
            sampleConversation(id = 5L, lane = Lane.WORK, lastMessageAt = 800L)
        )

        val result = EdgePanelState.filterConversations(
            conversations = conversations,
            filter = EdgePanelFilter.URGENT,
            nowMs = nowMs
        )

        assertEquals(
            listOf(4L, 2L, 1L),
            result.map { it.conversation.id }
        )
    }

    @Test
    fun `WORK includes only Lane WORK sorted pinned DESC then lastMessageAt DESC`() {
        val nowMs = 2_000_000_000_000L
        val conversations = listOf(
            sampleConversation(id = 1L, lane = Lane.WORK, lastMessageAt = 300L),
            sampleConversation(id = 2L, lane = Lane.URGENT, lastMessageAt = 900L),
            sampleConversation(id = 3L, lane = Lane.WORK, pinned = true, lastMessageAt = 100L),
            sampleConversation(id = 4L, lane = Lane.DEFAULT, lastMessageAt = 800L),
            sampleConversation(id = 5L, lane = Lane.WORK, lastMessageAt = 600L)
        )

        val result = EdgePanelState.filterConversations(
            conversations = conversations,
            filter = EdgePanelFilter.WORK,
            nowMs = nowMs
        )

        assertEquals(
            listOf(3L, 5L, 1L),
            result.map { it.conversation.id }
        )
    }

    @Test
    fun `actively snoozed conversations are excluded while expired snoozes reappear`() {
        val nowMs = 2_000_000_000_000L
        val conversations = listOf(
            sampleConversation(id = 1L, lane = Lane.URGENT, snoozedUntil = nowMs + 60_000L, lastMessageAt = 900L),
            sampleConversation(id = 2L, lane = Lane.DEFAULT, snoozedUntil = nowMs - 1L, lastMessageAt = 500L),
            sampleConversation(id = 3L, lane = Lane.WORK, snoozedUntil = nowMs, lastMessageAt = 400L),
            sampleConversation(id = 4L, lane = Lane.DEFAULT, snoozedUntil = null, lastMessageAt = 300L)
        )

        val result = EdgePanelState.filterConversations(
            conversations = conversations,
            filter = EdgePanelFilter.ALL,
            nowMs = nowMs
        )

        assertEquals(
            listOf(2L, 3L, 4L),
            result.map { it.conversation.id }
        )
    }

    @Test
    fun `EdgePanelState fromLock preserves BlankLocked when App Lock is enabled`() {
        val state = EdgePanelState.fromLock(
            appLockEnabled = true,
            conversations = listOf(sampleConversation(id = 1L, lane = Lane.URGENT)),
            focusMode = FocusMode.ALL
        )
        assertEquals(EdgePanelState.BlankLocked, state)
    }
}
