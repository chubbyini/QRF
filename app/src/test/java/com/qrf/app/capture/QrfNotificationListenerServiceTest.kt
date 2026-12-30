package com.qrf.app.capture

import com.qrf.app.domain.calls.WhatsAppCallInput
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.triage.DeletionDetector
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QrfNotificationListenerServiceTest {

    @After
    fun tearDown() {
        QrfNotificationListenerService.resetTelemetryForTest()
    }

    @Test
    fun `handleNotificationRemoved ignores user swipe-away, app cancel, and listener cancel reasons`() {
        assertEquals(2, DeletionDetector.REASON_CANCEL)
        assertEquals(3, DeletionDetector.REASON_CANCEL_ALL)
        assertEquals(8, DeletionDetector.REASON_APP_CANCEL)
        assertEquals(10, DeletionDetector.REASON_LISTENER_CANCEL)

        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_CANCEL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_CANCEL_ALL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_APP_CANCEL))
        assertTrue(QrfNotificationListenerService.handleNotificationRemoved(DeletionDetector.REASON_LISTENER_CANCEL))
        assertFalse(QrfNotificationListenerService.handleNotificationRemoved(999))
    }

    @Test
    fun `in-place update from incoming to ongoing or missed ends active call and skips ongoing ingestion`() {
        val activeKeys = ConcurrentHashMap.newKeySet<String>()
        val endedKeys = mutableListOf<String>()
        activeKeys.add("wa-key-1")

        val ongoingSkip = QrfNotificationListenerService.handleNonIncomingWhatsAppNotification(
            sbnKey = "wa-key-1",
            input = WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "call",
                title = "Ada Obi",
                text = "Ongoing voice call",
                actionLabels = listOf("Hang up")
            ),
            activeCallKeys = activeKeys,
            onCallEnded = { endedKeys += it }
        )
        assertTrue(ongoingSkip)
        assertFalse(activeKeys.contains("wa-key-1"))
        assertEquals(listOf("wa-key-1"), endedKeys)

        activeKeys.add("wa-key-2")
        val missedSkip = QrfNotificationListenerService.handleNonIncomingWhatsAppNotification(
            sbnKey = "wa-key-2",
            input = WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "call",
                title = "Ada Obi",
                text = "Missed voice call",
                actionLabels = listOf("Call back", "Message")
            ),
            activeCallKeys = activeKeys,
            onCallEnded = { endedKeys += it }
        )
        assertFalse(missedSkip)
        assertFalse(activeKeys.contains("wa-key-2"))
        assertEquals(listOf("wa-key-1", "wa-key-2"), endedKeys)

        // Regular chat notification from an untracked key leaves ingestion alone and does not end unrelated calls.
        activeKeys.add("wa-key-3")
        val chatSkip = QrfNotificationListenerService.handleNonIncomingWhatsAppNotification(
            sbnKey = "wa-chat-1",
            input = WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "msg",
                title = "Ada Obi",
                text = "On my way",
                actionLabels = listOf("Reply", "Mark as read")
            ),
            activeCallKeys = activeKeys,
            onCallEnded = { endedKeys += it }
        )
        assertFalse(chatSkip)
        assertTrue(activeKeys.contains("wa-key-3"))
        assertEquals(listOf("wa-key-1", "wa-key-2"), endedKeys)

        // Chat notifications with Mute action (including deleted messages or call-like text) must NOT be skipped.
        val chatInputsWithMute = listOf(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "msg",
                title = "Ada Obi",
                text = "On my way",
                actionLabels = listOf("Reply", "Mark as read", "Mute"),
                channelId = "individual_chat_1"
            ),
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "msg",
                title = "Ada Obi",
                text = "This message was deleted",
                actionLabels = listOf("Reply", "Mark as read", "Mute"),
                channelId = "group_chat_1"
            ),
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "msg",
                title = "Ada Obi",
                text = "Incoming voice call later?",
                actionLabels = listOf("Reply", "Mark as read", "Mute")
            ),
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = null,
                title = "Ada Obi",
                text = "Ongoing call",
                actionLabels = listOf("Reply", "Mark as read", "Mute")
            )
        )
        chatInputsWithMute.forEachIndexed { index, input ->
            assertFalse(
                "Chat input #$index must not be skipped as an ongoing call",
                QrfNotificationListenerService.handleNonIncomingWhatsAppNotification(
                    sbnKey = "wa-chat-mute-$index",
                    input = input,
                    activeCallKeys = activeKeys,
                    onCallEnded = { endedKeys += it }
                )
            )
        }
        assertTrue(activeKeys.contains("wa-key-3"))
        assertEquals(listOf("wa-key-1", "wa-key-2"), endedKeys)
    }

    @Test
    fun `applyScreenedCallDecision falls back to silenceCall when declineCall returns false`() {
        val activeKeys = ConcurrentHashMap.newKeySet<String>()
        activeKeys.add("k-reject-fail")
        val events = mutableListOf<String>()

        QrfNotificationListenerService.applyScreenedCallDecision(
            sbnKey = "k-reject-fail",
            decision = CallDecision.REJECTED,
            activeCallKeys = activeKeys,
            declineCall = {
                events += "decline:$it"
                false
            },
            silenceCall = { events += "silence:$it" },
            onCallEnded = { events += "end:$it" }
        )
        assertEquals(listOf("decline:k-reject-fail", "silence:k-reject-fail"), events)

        events.clear()
        activeKeys.add("k-reject-ok")
        QrfNotificationListenerService.applyScreenedCallDecision(
            sbnKey = "k-reject-ok",
            decision = CallDecision.REJECTED,
            activeCallKeys = activeKeys,
            declineCall = {
                events += "decline:$it"
                true
            },
            silenceCall = { events += "silence:$it" },
            onCallEnded = { events += "end:$it" }
        )
        assertEquals(listOf("decline:k-reject-ok"), events)
    }

    @Test
    fun `90-second safety timer clears stale keys from activeWhatsAppCallKeys so reused key re-screens`() =
        runTest(StandardTestDispatcher()) {
            val activeKeys = ConcurrentHashMap.newKeySet<String>()
            var filter = 1
            val silencer = WhatsAppCallSilencer(
                controller = object : CallAudioMuteController {
                    override fun isDndAccessGranted(): Boolean = true
                    override fun currentInterruptionFilter(): Int = filter
                    override fun setInterruptionFilter(value: Int): Boolean {
                        filter = value
                        return true
                    }
                    override fun currentRingerMode(): Int = 2
                    override fun setRingerMode(mode: Int): Boolean = true
                    override fun currentRingVolume(): Int = 5
                    override fun setRingVolume(volume: Int): Boolean = true
                },
                scope = backgroundScope,
                safetyTimeoutMs = 90_000L
            )
            silencer.setOnKeysExpiredListener { expired ->
                activeKeys.removeAll(expired)
            }

            assertTrue(activeKeys.add("reused-wa-key"))
            silencer.silenceCall("reused-wa-key")
            assertFalse(activeKeys.add("reused-wa-key"))

            advanceTimeBy(90_000L)
            runCurrent()

            assertFalse(silencer.isMuted)
            assertEquals(1, filter)
            assertFalse(activeKeys.contains("reused-wa-key"))
            // Reused sbn.key can now be screened again.
            assertTrue(activeKeys.add("reused-wa-key"))
        }

    @Test
    fun `telemetry state tracks listener binding, capture timestamp, and non-PII ingest error`() {
        QrfNotificationListenerService.resetTelemetryForTest()

        assertFalse(QrfNotificationListenerService.isListenerBound.value)
        assertNull(QrfNotificationListenerService.lastCapturedAtMs.value)
        assertNull(QrfNotificationListenerService.lastIngestError.value)

        QrfNotificationListenerService.recordListenerConnected()
        assertTrue(QrfNotificationListenerService.isListenerBound.value)

        QrfNotificationListenerService.recordIngestFailure(IllegalStateException("sensitive message body"))
        assertEquals("IllegalStateException", QrfNotificationListenerService.lastIngestError.value)
        assertNull(QrfNotificationListenerService.lastCapturedAtMs.value)

        QrfNotificationListenerService.recordIngestSuccess(9_876_543L)
        assertEquals(9_876_543L, QrfNotificationListenerService.lastCapturedAtMs.value)
        assertNull(QrfNotificationListenerService.lastIngestError.value)

        QrfNotificationListenerService.recordListenerDisconnected()
        assertFalse(QrfNotificationListenerService.isListenerBound.value)
    }

    @Test
    fun `stale instance disconnect or destroy does not clear newer boundInstance`() {
        QrfNotificationListenerService.resetTelemetryForTest()
        val firstInstance = QrfNotificationListenerService()
        val secondInstance = QrfNotificationListenerService()

        QrfNotificationListenerService.recordListenerConnected(firstInstance)
        assertTrue(QrfNotificationListenerService.isListenerBound.value)

        QrfNotificationListenerService.recordListenerConnected(secondInstance)
        assertTrue(QrfNotificationListenerService.isListenerBound.value)

        // Stale disconnect/onDestroy from firstInstance must not clear secondInstance's binding.
        QrfNotificationListenerService.recordListenerDisconnected(firstInstance)
        assertTrue(QrfNotificationListenerService.isListenerBound.value)

        // Current instance disconnect/onDestroy clears the binding.
        QrfNotificationListenerService.recordListenerDisconnected(secondInstance)
        assertFalse(QrfNotificationListenerService.isListenerBound.value)
    }

    @Test
    fun `listenerHintsForFocusMode disables notification effects in all focus modes except ALL`() {
        assertEquals(0, QrfNotificationListenerService.listenerHintsForFocusMode(com.qrf.app.domain.model.FocusMode.ALL))
        assertEquals(
            android.service.notification.NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS,
            QrfNotificationListenerService.listenerHintsForFocusMode(com.qrf.app.domain.model.FocusMode.WORK_ONLY)
        )
        assertEquals(
            android.service.notification.NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS,
            QrfNotificationListenerService.listenerHintsForFocusMode(com.qrf.app.domain.model.FocusMode.URGENT_ONLY)
        )
        assertEquals(
            android.service.notification.NotificationListenerService.HINT_HOST_DISABLE_NOTIFICATION_EFFECTS,
            QrfNotificationListenerService.listenerHintsForFocusMode(com.qrf.app.domain.model.FocusMode.SILENT)
        )
    }

    @Test
    fun `shouldCancelUnparsedNotification only cancels non-summary non-ongoing non-call unparsed notifications in SILENT when capture enabled`() {
        assertFalse(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.SILENT,
                captureDisabled = true,
                isGroupSummary = false,
                isOngoing = false,
                isCall = false
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.SILENT,
                captureDisabled = false,
                isGroupSummary = true,
                isOngoing = false,
                isCall = false
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.SILENT,
                captureDisabled = false,
                isGroupSummary = false,
                isOngoing = true,
                isCall = false
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.SILENT,
                captureDisabled = false,
                isGroupSummary = false,
                isOngoing = false,
                isCall = true
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.ALL,
                captureDisabled = false,
                isGroupSummary = false,
                isOngoing = false,
                isCall = false
            )
        )
        assertTrue(
            QrfNotificationListenerService.shouldCancelUnparsedNotification(
                focusMode = com.qrf.app.domain.model.FocusMode.SILENT,
                captureDisabled = false,
                isGroupSummary = false,
                isOngoing = false,
                isCall = false
            )
        )
    }

    @Test
    fun `findOrphanedGroupSummaryKeys returns summary only when last child in same package, profile, and group is cancelled and skips ongoing or call summaries`() {
        val summaryKey = "0|com.whatsapp|0|summary|1"
        val child1 = "0|com.whatsapp|1|child|1"
        val child2 = "0|com.whatsapp|2|child|1"
        val otherProfileSummary = "10|com.whatsapp|0|summary|1"

        val onlyOneChildLeft = listOf(
            QrfNotificationListenerService.ActiveGroupEntry(summaryKey, "com.whatsapp", 0, "grp_1", true),
            QrfNotificationListenerService.ActiveGroupEntry(child1, "com.whatsapp", 0, "grp_1", false),
            QrfNotificationListenerService.ActiveGroupEntry(otherProfileSummary, "com.whatsapp", 10, "grp_1", true)
        )
        assertEquals(
            listOf(summaryKey),
            QrfNotificationListenerService.findOrphanedGroupSummaryKeys(
                cancelledKey = child1,
                cancelledPackageName = "com.whatsapp",
                cancelledProfileId = 0,
                cancelledGroupKey = "grp_1",
                activeEntries = onlyOneChildLeft
            )
        )

        val siblingChildRemains = onlyOneChildLeft + QrfNotificationListenerService.ActiveGroupEntry(
            child2,
            "com.whatsapp",
            0,
            "grp_1",
            false
        )
        assertTrue(
            QrfNotificationListenerService.findOrphanedGroupSummaryKeys(
                cancelledKey = child1,
                cancelledPackageName = "com.whatsapp",
                cancelledProfileId = 0,
                cancelledGroupKey = "grp_1",
                activeEntries = siblingChildRemains
            ).isEmpty()
        )

        val ongoingSummary = listOf(
            QrfNotificationListenerService.ActiveGroupEntry(
                summaryKey,
                "com.whatsapp",
                0,
                "grp_1",
                isGroupSummary = true,
                isOngoing = true,
                isCall = false
            ),
            QrfNotificationListenerService.ActiveGroupEntry(child1, "com.whatsapp", 0, "grp_1", false)
        )
        assertTrue(
            QrfNotificationListenerService.findOrphanedGroupSummaryKeys(
                cancelledKey = child1,
                cancelledPackageName = "com.whatsapp",
                cancelledProfileId = 0,
                cancelledGroupKey = "grp_1",
                activeEntries = ongoingSummary
            ).isEmpty()
        )

        val callSummary = listOf(
            QrfNotificationListenerService.ActiveGroupEntry(
                summaryKey,
                "com.whatsapp",
                0,
                "grp_1",
                isGroupSummary = true,
                isOngoing = false,
                isCall = true
            ),
            QrfNotificationListenerService.ActiveGroupEntry(child1, "com.whatsapp", 0, "grp_1", false)
        )
        assertTrue(
            QrfNotificationListenerService.findOrphanedGroupSummaryKeys(
                cancelledKey = child1,
                cancelledPackageName = "com.whatsapp",
                cancelledProfileId = 0,
                cancelledGroupKey = "grp_1",
                activeEntries = callSummary
            ).isEmpty()
        )
    }

    @Test
    fun `tryRegisterActiveWhatsAppCall deduplicates summary and child notifications for the same caller identity`() {
        val activeKeys = ConcurrentHashMap.newKeySet<String>()
        val activeCallers = ConcurrentHashMap<String, String>()
        val callerIdentity = "com.whatsapp:0:+2348012345678"

        assertTrue(
            QrfNotificationListenerService.tryRegisterActiveWhatsAppCall(
                sbnKey = "wa-child-key",
                callerIdentity = callerIdentity,
                activeCallKeys = activeKeys,
                activeCallCallers = activeCallers
            )
        )
        // Summary notification for the same caller is tracked for lifecycle cleanup but does not re-screen.
        assertFalse(
            QrfNotificationListenerService.tryRegisterActiveWhatsAppCall(
                sbnKey = "wa-summary-key",
                callerIdentity = callerIdentity,
                activeCallKeys = activeKeys,
                activeCallCallers = activeCallers
            )
        )
        assertTrue(activeKeys.contains("wa-child-key"))
        assertTrue(activeKeys.contains("wa-summary-key"))

        assertTrue(QrfNotificationListenerService.unregisterActiveWhatsAppCall("wa-child-key", activeKeys, activeCallers))
        assertTrue(QrfNotificationListenerService.unregisterActiveWhatsAppCall("wa-summary-key", activeKeys, activeCallers))
        assertFalse(activeCallers.containsValue(callerIdentity))

        // After both keys are cleaned up, a new call from the same caller screens again.
        assertTrue(
            QrfNotificationListenerService.tryRegisterActiveWhatsAppCall(
                sbnKey = "wa-next-call-key",
                callerIdentity = callerIdentity,
                activeCallKeys = activeKeys,
                activeCallCallers = activeCallers
            )
        )
    }

    @Test
    fun `shouldCacheCallerReply only allows non-skipped non-summary 1to1 WhatsApp notifications with capture enabled`() {
        assertTrue(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = "false"
            )
        )
        assertTrue(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp.w4b",
                isGroupConversationExtra = null
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = "true"
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = true,
                packageName = "com.whatsapp",
                isGroupConversationExtra = "false"
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = true,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = "false"
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = true,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = "false"
            )
        )
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "org.telegram.messenger",
                isGroupConversationExtra = "false"
            )
        )
    }

    @Test
    fun `shouldCacheCallerReply rejects group chats across channelId, sbnTag, senders, conversationTitle, and flat title`() {
        // 1. Exact Galaxy J8 group-chat shape: channelId = "group_chat_defaults_2", isGroupConversationExtra = null
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = "group_chat_defaults_2",
                conversationTitle = "Ops Team (3 messages)",
                title = "Ops Team: Ada",
                messageSenders = listOf("Ada")
            )
        )

        // 2. Group chat with channelId = null and isGroupConversationExtra = null where conversationTitle != sender
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = "Family",
                title = "Bob",
                messageSenders = listOf("Bob")
            )
        )

        // 3. Group chat with non-blank conversationTitle and empty messageSenders (fail-closed)
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = "Family",
                title = "Family",
                messageSenders = emptyList()
            )
        )

        // 4. Multi-sender notification
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = "individual_chat_defaults_1",
                conversationTitle = "Ada",
                title = "Ada",
                messageSenders = listOf("Ada", "Bob")
            )
        )

        // 5. @g.us sbnTag
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = null,
                title = "Ada Obi",
                messageSenders = listOf("Ada Obi"),
                sbnTag = "120363012345678901@g.us"
            )
        )

        // 6. Flat "Family: Bob" title with empty messageSenders
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = null,
                title = "Family: Bob",
                messageSenders = emptyList()
            )
        )

        // 7a. Real 1:1 WhatsApp chat with null conversationTitle
        assertTrue(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = "individual_chat_defaults_1",
                conversationTitle = null,
                title = "Ada Obi",
                messageSenders = listOf("Ada Obi")
            )
        )

        // 7b. Real 1:1 WhatsApp chat where conversationTitle = "Ada Obi (2 messages)" and sender = "Ada Obi"
        assertTrue(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = "individual_chat_defaults_1",
                conversationTitle = "Ada Obi (2 messages)",
                title = "Ada Obi",
                messageSenders = listOf("Ada Obi")
            )
        )

        // 8a. Group chat with conversationTitle = null and title = "Ops Team: Ada" != sender "Ada"
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = null,
                title = "Ops Team: Ada",
                messageSenders = listOf("Ada")
            )
        )

        // 8b. Group chat with conversationTitle = null and title = "Family" != sender "Bob"
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = null,
                title = "Family",
                messageSenders = listOf("Bob")
            )
        )

        // 9. Mixed blank + named sender in messageSenders
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp",
                isGroupConversationExtra = null,
                channelId = "individual_chat_defaults_1",
                conversationTitle = "Ada Obi",
                title = "Ada Obi",
                messageSenders = listOf("Ada Obi", "")
            )
        )

        // 10. @g.us in shortcutId and WhatsApp Business group rejection
        assertFalse(
            QrfNotificationListenerService.shouldCacheCallerReply(
                outcomeSkipped = false,
                captureDisabled = false,
                isGroupSummary = false,
                packageName = "com.whatsapp.w4b",
                isGroupConversationExtra = null,
                channelId = null,
                conversationTitle = null,
                title = "Ada Obi",
                messageSenders = listOf("Ada Obi"),
                shortcutId = "120363012345678901@g.us"
            )
        )
    }
}
