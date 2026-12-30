package com.qrf.app.domain

import com.qrf.app.domain.calls.CallRuleEntry
import com.qrf.app.domain.calls.WhatsAppCallDetector
import com.qrf.app.domain.calls.WhatsAppCallInput
import com.qrf.app.domain.calls.WhatsAppCallScreener
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppCallScreenerTest {

    private val nowMs = 1_000_000_000L
    private val minuteMs = 60_000L
    private val defaultRepeat = RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15)

    @Test
    fun `detects incoming call notifications across WhatsApp, Dual WhatsApp, and WhatsApp Business`() {
        val mainWa = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "call",
                title = "Ada Obi",
                text = "Incoming voice call",
                actionLabels = listOf("Decline", "Answer")
            )
        )
        assertNotNull(mainWa)
        assertEquals("WA", mainWa!!.sourceBadge)
        assertEquals("Ada Obi", mainWa.callerTitle)
        assertNull(mainWa.normalizedPhone)
        assertEquals("ada obi", mainWa.callerKey)
        assertEquals("wa:0:ada obi", mainWa.normalizedCallLogKey)
        assertFalse(mainWa.isVideoCall)
        assertEquals(0, mainWa.declineActionIndex)

        val dualWa = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 95,
                category = null,
                title = "0801 234 5678",
                text = "Incoming video call",
                actionLabels = listOf("Accept", "Reject")
            )
        )
        assertNotNull(dualWa)
        assertEquals("WA Dual", dualWa!!.sourceBadge)
        assertEquals("+2348012345678", dualWa.normalizedPhone)
        assertEquals("+2348012345678", dualWa.callerKey)
        assertEquals("wa:95:+2348012345678", dualWa.normalizedCallLogKey)
        assertTrue(dualWa.isVideoCall)
        assertEquals(1, dualWa.declineActionIndex)

        val bizWa = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp.w4b",
                profileId = 0,
                category = null,
                title = "Client Desk",
                text = "WhatsApp Business call",
                actionLabels = emptyList()
            )
        )
        assertNotNull(bizWa)
        assertEquals("WA Biz", bizWa!!.sourceBadge)
        assertEquals("wa:0:client desk", bizWa.normalizedCallLogKey)
        assertNull(bizWa.declineActionIndex)

        val bizDualWa = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp.w4b",
                profileId = 10,
                category = null,
                title = "Support Line",
                text = "WhatsApp call",
                actionLabels = listOf("Dismiss", "Answer")
            )
        )
        assertNotNull(bizDualWa)
        assertEquals("WA Biz Dual", bizDualWa!!.sourceBadge)
        assertEquals(0, bizDualWa.declineActionIndex)
    }

    @Test
    fun `detects incoming call via action labels even without call category or standard copy`() {
        val detected = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = null,
                title = "Chidi",
                text = "Voice",
                actionLabels = listOf("Answer", "Decline")
            )
        )
        assertNotNull(detected)
        assertEquals("Chidi", detected!!.callerTitle)
        assertEquals(1, detected.declineActionIndex)
    }

    @Test
    fun `ignores non-WhatsApp packages, group summaries, ongoing calls, and missed calls`() {
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "org.telegram.messenger",
                    profileId = 0,
                    category = "call",
                    title = "Ada",
                    text = "Incoming voice call",
                    actionLabels = listOf("Decline", "Answer")
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "msg",
                    title = "2 messages",
                    text = "Incoming voice call",
                    actionLabels = emptyList(),
                    isGroupSummary = true,
                    channelId = "group_chat_1"
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = null,
                    title = "WhatsApp",
                    text = "3 messages from 2 chats",
                    actionLabels = emptyList(),
                    isGroupSummary = true
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "call",
                    title = "Ada",
                    text = "Ongoing voice call",
                    actionLabels = listOf("Hang up")
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "call",
                    title = "Ada",
                    text = "Missed voice call",
                    actionLabels = listOf("Call back", "Message")
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "call",
                    title = "Ada",
                    text = "Tap to return to call",
                    actionLabels = listOf("End call")
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "msg",
                    title = "Ada",
                    text = "Let's talk later",
                    actionLabels = listOf("Reply", "Mark as read")
                )
            )
        )
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "call",
                    title = "Ada",
                    text = "Video call",
                    actionLabels = listOf("Hang up")
                )
            )
        )
    }

    @Test
    fun `detects FLAG_GROUP_SUMMARY call notifications and ongoing call summaries while ignoring chat summaries`() {
        val summaryCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "call",
                title = "Ada Obi",
                text = "Incoming voice call",
                actionLabels = listOf("Decline", "Answer"),
                isGroupSummary = true
            )
        )
        assertNotNull(summaryCall)
        assertEquals("Ada Obi", summaryCall!!.callerTitle)

        val voipSummaryCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = null,
                title = "+2348012345678",
                text = "Ringing",
                actionLabels = emptyList(),
                isGroupSummary = true,
                channelId = "voip_notification_1"
            )
        )
        assertNotNull(voipSummaryCall)
        assertEquals("+2348012345678", voipSummaryCall!!.normalizedPhone)

        val actionSummaryCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp.w4b",
                profileId = 0,
                category = null,
                title = "Client",
                text = null,
                actionLabels = listOf("Decline", "Answer"),
                isGroupSummary = true
            )
        )
        assertNotNull(actionSummaryCall)

        assertTrue(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "call",
                    title = "Ada Obi",
                    text = "Ongoing voice call",
                    actionLabels = listOf("Hang up"),
                    isGroupSummary = true
                )
            )
        )
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = "msg",
                    title = "WhatsApp",
                    text = "Ongoing voice call",
                    actionLabels = listOf("Reply", "Mark as read"),
                    isGroupSummary = true
                )
            )
        )

        // Combined Galaxy J8 shape: voip_notification_6 + category="call" + isGroupSummary=true + no actions
        val galaxyJ8SummaryCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "call",
                title = "Ada Obi",
                text = "Incoming voice call",
                actionLabels = emptyList(),
                isGroupSummary = true,
                channelId = "voip_notification_6"
            )
        )
        assertNotNull(galaxyJ8SummaryCall)
        assertEquals("Ada Obi", galaxyJ8SummaryCall!!.callerTitle)

        // individual_chat_* summary must be rejected even if text mentions a call.
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = null,
                    title = "Ada Obi",
                    text = "Incoming voice call",
                    actionLabels = emptyList(),
                    isGroupSummary = true,
                    channelId = "individual_chat_1"
                )
            )
        )

        // isOngoingCall returns false for isGroupSummary=true with "Ongoing call" text when category=null & channelId=null.
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = null,
                    title = "Ada Obi",
                    text = "Ongoing call",
                    actionLabels = emptyList(),
                    isGroupSummary = true,
                    channelId = null
                )
            )
        )
    }

    @Test
    fun `matches Allow and Block entries by case-insensitive displayName or normalized phone`() {
        val namedCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput("com.whatsapp", 0, "call", "  ADA OBI  ", "Incoming voice call", actionLabels = listOf("Decline", "Answer"))
        )!!
        val phoneCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput("com.whatsapp", 0, "call", "+234 801 234 5678", "Incoming voice call", actionLabels = listOf("Decline", "Answer"))
        )!!

        val allowEntries = listOf(
            CallRuleEntry(normalizedNumber = "+2348012345678", displayName = "Ada Obi", rejectInsteadOfSilence = false)
        )

        assertEquals(
            CallDecision.ALLOWED_ALLOWLIST,
            WhatsAppCallScreener.evaluate(
                call = namedCall,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = allowEntries,
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )
        assertEquals(
            CallDecision.ALLOWED_ALLOWLIST,
            WhatsAppCallScreener.evaluate(
                call = phoneCall,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = allowEntries,
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )

        // Block entry takes precedence over Allow entry and chooses REJECTED when rejectInsteadOfSilence = true.
        val blockEntries = listOf(
            CallRuleEntry(normalizedNumber = "+2348099999999", displayName = "ada obi", rejectInsteadOfSilence = true)
        )
        assertEquals(
            CallDecision.REJECTED,
            WhatsAppCallScreener.evaluate(
                call = namedCall,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = allowEntries,
                blockEntries = blockEntries,
                isSavedContact = true,
                allowAllSavedContacts = true,
                recentNonBlockedCallTimestampsMs = List(6) { nowMs - minuteMs },
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )
    }

    @Test
    fun `respects ALLOW_LIST_ONLY, BLOCK_LIST, SILENCE_ALL, allowAllSavedContacts, and declineByDefault`() {
        val stranger = WhatsAppCallDetector.detect(
            WhatsAppCallInput("com.whatsapp", 0, "call", "Unknown Caller", "Incoming voice call")
        )!!
        val blockedSilent = listOf(
            CallRuleEntry(normalizedNumber = "+2348077777777", displayName = "Unknown Caller", rejectInsteadOfSilence = false)
        )

        // ALLOW_LIST_ONLY: saved contact allowed when allowAllSavedContacts = true, otherwise silenced or declined.
        assertEquals(
            CallDecision.ALLOWED_ALLOWLIST,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = true,
                allowAllSavedContacts = true,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = true
            )
        )
        assertEquals(
            CallDecision.SILENCED,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = true,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )
        assertEquals(
            CallDecision.REJECTED,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = true
            )
        )

        // BLOCK_LIST: unblocked rings; blocked obeys rejectInsteadOfSilence / declineByDefault.
        assertEquals(
            CallDecision.ALLOWED_ALLOWLIST,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.BLOCK_LIST,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = true
            )
        )
        assertEquals(
            CallDecision.SILENCED,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.BLOCK_LIST,
                allowEntries = emptyList(),
                blockEntries = blockedSilent,
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )
        assertEquals(
            CallDecision.REJECTED,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.BLOCK_LIST,
                allowEntries = emptyList(),
                blockEntries = blockedSilent,
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = true
            )
        )

        // SILENCE_ALL: silences or declines even allow-listed callers unless repeat breakthrough hits.
        assertEquals(
            CallDecision.SILENCED,
            WhatsAppCallScreener.evaluate(
                call = stranger,
                nowMs = nowMs,
                mode = CallMode.SILENCE_ALL,
                allowEntries = listOf(CallRuleEntry("+2348011111111", "Unknown Caller")),
                blockEntries = emptyList(),
                isSavedContact = true,
                allowAllSavedContacts = true,
                recentNonBlockedCallTimestampsMs = emptyList(),
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )
    }

    @Test
    fun `5-in-15-min repeat-caller breakthrough lets 5th call ring in ALLOW_LIST_ONLY and SILENCE_ALL`() {
        val caller = WhatsAppCallDetector.detect(
            WhatsAppCallInput("com.whatsapp", 0, "call", "Emergency Contact", "Incoming voice call")
        )!!
        val threeRecent = listOf(nowMs - 2 * minuteMs, nowMs - 5 * minuteMs, nowMs - 14 * minuteMs)
        val fourRecent = threeRecent + (nowMs - 15 * minuteMs)
        val threeRecentPlusExpired = threeRecent + (nowMs - 16 * minuteMs)

        // 4th call (3 prior) stays silenced.
        assertEquals(
            CallDecision.SILENCED,
            WhatsAppCallScreener.evaluate(
                call = caller,
                nowMs = nowMs,
                mode = CallMode.ALLOW_LIST_ONLY,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = threeRecent,
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )

        // Call outside 15-min window does not count toward breakthrough.
        assertEquals(
            CallDecision.SILENCED,
            WhatsAppCallScreener.evaluate(
                call = caller,
                nowMs = nowMs,
                mode = CallMode.SILENCE_ALL,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = threeRecentPlusExpired,
                repeatConfig = defaultRepeat,
                declineByDefault = false
            )
        )

        // 5th call (4 prior inside 15-min window inclusive) breaks through!
        assertEquals(
            CallDecision.ALLOWED_REPEAT,
            WhatsAppCallScreener.evaluate(
                call = caller,
                nowMs = nowMs,
                mode = CallMode.SILENCE_ALL,
                allowEntries = emptyList(),
                blockEntries = emptyList(),
                isSavedContact = false,
                allowAllSavedContacts = false,
                recentNonBlockedCallTimestampsMs = fourRecent,
                repeatConfig = defaultRepeat,
                declineByDefault = true
            )
        )
    }

    @Test
    fun `domain WhatsApp call files contain zero android imports`() {
        val detectorFile = File("src/main/java/com/qrf/app/domain/calls/WhatsAppCallDetector.kt")
        val screenerFile = File("src/main/java/com/qrf/app/domain/calls/WhatsAppCallScreener.kt")
        assertTrue("Missing ${detectorFile.path}", detectorFile.exists())
        assertTrue("Missing ${screenerFile.path}", screenerFile.exists())
        assertFalse(
            "WhatsAppCallDetector.kt must not import android.*",
            detectorFile.readText().contains("import android.")
        )
        assertFalse(
            "WhatsAppCallScreener.kt must not import android.*",
            screenerFile.readText().contains("import android.")
        )
    }

    @Test
    fun `isOngoingCall identifies ongoing WhatsApp calls without matching incoming or missed calls`() {
        assertTrue(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("com.whatsapp", 0, "call", "Ada Obi", "Ongoing voice call", actionLabels = listOf("Hang up"))
            )
        )
        assertTrue(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("com.whatsapp.w4b", 0, null, "Client", "Tap to return to call")
            )
        )
        assertTrue(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("com.whatsapp", 0, "call", "Ada Obi", "Video call", actionLabels = listOf("Mute", "Hang up"))
            )
        )
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("com.whatsapp", 0, "call", "Ada Obi", "Incoming voice call", actionLabels = listOf("Decline", "Answer"))
            )
        )
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("com.whatsapp", 0, "call", "Ada Obi", "Missed voice call", actionLabels = listOf("Call back"))
            )
        )
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput("org.telegram.messenger", 0, "call", "Ada Obi", "Ongoing voice call")
            )
        )
    }

    @Test
    fun `detects incoming WhatsApp call via VoIP channelId even without call category or standard copy`() {
        val voipCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = null,
                title = "Ada Obi",
                text = "Ringing",
                channelId = "voip_notification_2"
            )
        )
        assertNotNull(voipCall)
        assertEquals("Ada Obi", voipCall!!.callerTitle)

        val voiceChatCall = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp.w4b",
                profileId = 0,
                category = null,
                title = "Ops Room",
                text = "Audio chat",
                channelId = "VOIP_VOICE_CHAT_NOTIFICATION_1"
            )
        )
        assertNotNull(voiceChatCall)
        assertEquals("Ops Room", voiceChatCall!!.callerTitle)

        // Missed/ongoing copy is still ignored even on VoIP channels
        assertNull(
            WhatsAppCallDetector.detect(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = null,
                    title = "Ada Obi",
                    text = "Missed voice call",
                    channelId = "voip_notification_2"
                )
            )
        )
    }

    @Test
    fun `chat messages with Mute action or call-like text are never treated as calls`() {
        val chatInputs = listOf(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = "msg",
                title = "Ada Obi",
                text = "See you at 5pm",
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
                channelId = "group_chat_2"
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

        chatInputs.forEach { input ->
            assertNull(WhatsAppCallDetector.detect(input))
            assertFalse(WhatsAppCallDetector.isOngoingCall(input))
        }

        // Mute action alone (without Hang up / End call) is not an ongoing call.
        assertFalse(
            WhatsAppCallDetector.isOngoingCall(
                WhatsAppCallInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    category = null,
                    title = "Ada Obi",
                    text = "Hello",
                    actionLabels = listOf("Mute")
                )
            )
        )

        // Real ongoing call still detected as ongoing and ignored by detect().
        val ongoingWithMuteAndSpeaker = WhatsAppCallInput(
            packageName = "com.whatsapp",
            profileId = 0,
            category = "call",
            title = "Ada Obi",
            text = "00:42",
            actionLabels = listOf("Hang up", "Mute", "Speaker")
        )
        assertTrue(WhatsAppCallDetector.isOngoingCall(ongoingWithMuteAndSpeaker))
        assertNull(WhatsAppCallDetector.detect(ongoingWithMuteAndSpeaker))

        // Real incoming call via VoIP channel with Decline/Answer still detected.
        val incomingVoip = WhatsAppCallDetector.detect(
            WhatsAppCallInput(
                packageName = "com.whatsapp",
                profileId = 0,
                category = null,
                title = "Ada Obi",
                text = "Ringing",
                actionLabels = listOf("Decline", "Answer"),
                channelId = "voip_notification_8"
            )
        )
        assertNotNull(incomingVoip)
    }
}
