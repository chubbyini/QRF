package com.qrf.app.domain

import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.domain.model.SourceAccount
import com.qrf.app.domain.model.TriageRule
import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.ParserRegistry
import com.qrf.app.domain.parser.StyleMessage
import com.qrf.app.domain.triage.MessageFingerprinter
import com.qrf.app.domain.triage.OtpExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ParserAndTriagePrimitivesTest {

    @Test
    fun `domain package has zero android imports`() {
        val domainDir = File("src/main/java/com/qrf/app/domain")
        assertTrue("domain directory should exist", domainDir.exists())
        val offenders = domainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readLines().any { line -> line.trimStart().startsWith("import android.") }
            }
            .map { it.path }
            .toList()
        assertTrue("Domain files must not import android.*: $offenders", offenders.isEmpty())
    }

    @Test
    fun `source account and triage domain models hold expected fields and enum values`() {
        val mainWa = SourceAccount(
            id = 1L,
            packageName = "com.whatsapp",
            profileId = 0,
            label = "Main WhatsApp",
            badge = "WA",
            captureEnabled = true,
            dismissOriginal = false
        )
        val dualWa = mainWa.copy(id = 2L, profileId = 95, label = "Dual WhatsApp", badge = "WA Dual")
        assertNotEquals(mainWa.profileId, dualWa.profileId)
        assertEquals(listOf(Lane.URGENT, Lane.WORK, Lane.NOISE, Lane.DEFAULT), Lane.entries)
        assertEquals(listOf(FocusMode.ALL, FocusMode.WORK_ONLY, FocusMode.URGENT_ONLY, FocusMode.SILENT), FocusMode.entries)
        assertEquals(listOf(MatchType.APP_SOURCE, MatchType.SENDER_OR_TITLE, MatchType.KEYWORD), MatchType.entries)

        val rule = TriageRule(
            id = 10L,
            lane = Lane.WORK,
            matchType = MatchType.KEYWORD,
            pattern = "deploy",
            isVip = false,
            enabled = true,
            priority = 5
        )
        assertTrue(rule.enabled)
        assertEquals(Lane.WORK, rule.lane)
    }

    @Test
    fun `main whatsapp profile 0 and dual whatsapp profile 95 produce distinct source keys and fingerprints`() {
        val fpMain = MessageFingerprinter.fingerprint(1L, "thread_boss", "Boss", "On my way", 1700000000123L)
        val fpDual = MessageFingerprinter.fingerprint(2L, "thread_boss", "Boss", "On my way", 1700000000123L)
        assertNotEquals(fpMain, fpDual)
        assertEquals(64, fpMain.length)

        // Same second bucket and normalized whitespace produce identical fingerprint
        val fpSameBucket = MessageFingerprinter.fingerprint(1L, "thread_boss", "Boss", "  On   my way  ", 1700000000999L)
        assertEquals(fpMain, fpSameBucket)

        // Different second bucket produces distinct fingerprint
        val fpNextSecond = MessageFingerprinter.fingerprint(1L, "thread_boss", "Boss", "On my way", 1700000001000L)
        assertNotEquals(fpMain, fpNextSecond)
    }

    @Test
    fun `whatsapp group summary notification is ignored while individual messages parse`() {
        val summary = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1700000000000L,
            isGroupSummary = true,
            title = "3 new messages",
            text = "3 messages from 2 chats",
            conversationTitle = null,
            messages = emptyList(),
            extras = emptyMap()
        )
        assertTrue(ParserRegistry.parse(summary).isEmpty())

        val individual = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1700000005000L,
            isGroupSummary = false,
            title = "Ops Team",
            text = "Server restarted",
            conversationTitle = "Ops Team",
            messages = listOf(
                StyleMessage(sender = "Ada", text = "Server restarted", timestamp = 1700000004500L),
                StyleMessage(sender = "Tunde", text = "Checking logs now", timestamp = 1700000005000L)
            ),
            extras = mapOf("shortcutId" to "wa_grp_ops")
        )
        val parsed = ParserRegistry.parse(individual)
        assertEquals(2, parsed.size)
        assertEquals("wa_grp_ops", parsed[0].threadKey)
        assertEquals("Ops Team", parsed[0].threadTitle)
        assertEquals("Ada", parsed[0].sender)
        assertEquals("Server restarted", parsed[0].text)
        assertEquals(1700000004500L, parsed[0].sentAt)
        assertFalse(parsed[0].isDeletionMarker)
        assertEquals("Tunde", parsed[1].sender)
    }

    @Test
    fun `whatsapp business and deletion placeholder messages parse cleanly`() {
        val w4bInput = NotificationInput(
            packageName = "com.whatsapp.w4b",
            profileId = 0,
            postTime = 1700000010000L,
            isGroupSummary = false,
            title = "Vendor Support",
            text = "Invoice attached",
            conversationTitle = null,
            messages = emptyList(),
            extras = emptyMap()
        )
        val parsedW4b = ParserRegistry.parse(w4bInput)
        assertEquals(1, parsedW4b.size)
        assertEquals("Vendor Support", parsedW4b[0].threadTitle)
        assertEquals("Vendor Support", parsedW4b[0].sender)
        assertEquals("Invoice attached", parsedW4b[0].text)
        assertFalse(parsedW4b[0].isDeletionMarker)

        val deletedInput = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 95,
            postTime = 1700000020000L,
            isGroupSummary = false,
            title = "Boss",
            text = "This message was deleted",
            conversationTitle = null,
            messages = listOf(StyleMessage("Boss", "This message was deleted", 1700000020000L)),
            extras = emptyMap()
        )
        val parsedDeleted = ParserRegistry.parse(deletedInput)
        assertEquals(1, parsedDeleted.size)
        assertTrue(parsedDeleted[0].isDeletionMarker)

        val normalMention = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1700000025000L,
            isGroupSummary = false,
            title = "Boss",
            text = "I deleted the old draft",
            conversationTitle = null,
            messages = emptyList(),
            extras = emptyMap()
        )
        assertFalse(ParserRegistry.parse(normalMention)[0].isDeletionMarker)

        val colonGroupTitle = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1700000026000L,
            isGroupSummary = false,
            title = "Ops: Prod: Ada",
            text = "Restarting worker",
            conversationTitle = "Ops: Prod",
            messages = emptyList(),
            extras = emptyMap()
        )
        val parsedColonGroup = ParserRegistry.parse(colonGroupTitle)
        assertEquals(1, parsedColonGroup.size)
        assertEquals("Ops: Prod", parsedColonGroup[0].threadTitle)
        assertEquals("Ada", parsedColonGroup[0].sender)
    }

    @Test
    fun `slack parser handles channels, DMs, summaries, and deletions`() {
        val slackChannel = NotificationInput(
            packageName = "com.Slack",
            profileId = 0,
            postTime = 1700000030000L,
            isGroupSummary = false,
            title = "#eng-incidents",
            text = "Latency spike on EU cluster",
            conversationTitle = "#eng-incidents",
            messages = listOf(
                StyleMessage("Chidi", "Latency spike on EU cluster", 1700000029000L)
            ),
            extras = mapOf("threadKey" to "slack_C12345")
        )
        val parsed = ParserRegistry.parse(slackChannel)
        assertEquals(1, parsed.size)
        assertEquals("slack_C12345", parsed[0].threadKey)
        assertEquals("#eng-incidents", parsed[0].threadTitle)
        assertEquals("Chidi", parsed[0].sender)
        assertFalse(parsed[0].isDeletionMarker)

        val slackSummary = slackChannel.copy(isGroupSummary = true)
        assertTrue(ParserRegistry.parse(slackSummary).isEmpty())

        val slackDeleted = NotificationInput(
            packageName = "com.Slack",
            profileId = 0,
            postTime = 1700000031000L,
            isGroupSummary = false,
            title = "Chidi",
            text = "This message was deleted.",
            conversationTitle = null,
            messages = emptyList(),
            extras = emptyMap()
        )
        val parsedDeleted = ParserRegistry.parse(slackDeleted)
        assertEquals(1, parsedDeleted.size)
        assertTrue(parsedDeleted[0].isDeletionMarker)
    }

    @Test
    fun `generic parser acts as fallback for non-specialized packages`() {
        val smsInput = NotificationInput(
            packageName = "com.google.android.apps.messaging",
            profileId = 0,
            postTime = 1700000040000L,
            isGroupSummary = false,
            title = "Acme Bank",
            text = "Your verification code is 482910.",
            conversationTitle = null,
            messages = emptyList(),
            extras = emptyMap()
        )
        val parsed = ParserRegistry.parse(smsInput)
        assertEquals(1, parsed.size)
        assertEquals("Acme Bank", parsed[0].threadTitle)
        assertEquals("Acme Bank", parsed[0].sender)
        assertEquals("Your verification code is 482910.", parsed[0].text)
        assertFalse(parsed[0].isDeletionMarker)

        val blankInput = smsInput.copy(text = "   ")
        assertTrue(ParserRegistry.parse(blankInput).isEmpty())
    }

    @Test
    fun `otp extractor extracts 6-digit code from bank and slack alerts and ignores phone numbers`() {
        assertEquals("482910", OtpExtractor.extract("Your verification code is 482910. Do not share."))
        assertEquals("482910", OtpExtractor.extract("Code: 482910"))
        assertEquals("8492", OtpExtractor.extract("PIN: 8492"))
        assertEquals("739104", OtpExtractor.extract("Slack confirmation code: 739104"))
        assertEquals("591024", OtpExtractor.extract("G-591024 is your verification code."))
        assertEquals("482910", OtpExtractor.extract("Use code 482-910 to finish signing in."))
        assertEquals("8492", OtpExtractor.extract("Your login PIN is 8492. Valid for 5 minutes."))
        assertEquals(
            "482910",
            OtpExtractor.extract("Your OTP is 482910. For help call (0801) 234-5678 or +234 801 234 5678.")
        )

        // Phone numbers (contiguous, hyphenated, spaced, parenthesized)
        assertNull(OtpExtractor.extract("Call me on +2348012345678 later"))
        assertNull(OtpExtractor.extract("Call me on 08012345678 later"))
        assertNull(OtpExtractor.extract("For support code issues call 0801-234-5678"))
        assertNull(OtpExtractor.extract("For support code issues call 0801 234 5678"))
        assertNull(OtpExtractor.extract("Verify your number (0801) 234-5678"))
        assertNull(OtpExtractor.extract("Your verification code helpline is 0801 234 5678"))
        assertNull(OtpExtractor.extract("Your verification code helpline is (0801) 234-5678"))

        // Ordinary Slack/WhatsApp chats & standalone numbers
        assertNull(OtpExtractor.extract("2026"))
        assertNull(OtpExtractor.extract("5000"))
        assertNull(OtpExtractor.extract("Push the auth code to port 8080"))
        assertNull(OtpExtractor.extract("Verify PR 1420 before merge"))
        assertNull(OtpExtractor.extract("Paid NGN 50000, please confirm"))

        // Lookbehinds/prefix disqualifiers exercised even when OTP context words appear
        assertNull(OtpExtractor.extract("Please confirm payment $120000 for invoice #9910"))
        assertNull(
            OtpExtractor.extract(
                "Your verification code is pending; confirm payment $120000 for invoice #9910 and NGN 50000"
            )
        )
    }

    @Test
    fun `whatsapp strips trailing message-count suffixes and uses sbnTag fallback for threadKey`() {
        val groupedTitle = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1700000030000L,
            isGroupSummary = false,
            title = "Ops Team (2 messages)",
            text = "Deploy done",
            conversationTitle = "Ops Team (8 new messages)",
            messages = emptyList(),
            extras = mapOf("sbnTag" to "12345@g.us")
        )
        val parsedWa = ParserRegistry.parse(groupedTitle)
        assertEquals(1, parsedWa.size)
        assertEquals("Ops Team", parsedWa[0].threadTitle)
        assertEquals("12345@g.us", parsedWa[0].threadKey)

        // Non-WhatsApp parser does not use sbnTag fallback
        val slackInput = groupedTitle.copy(
            packageName = "com.Slack",
            title = "eng-ops (1 message)",
            conversationTitle = "eng-ops (1 message)"
        )
        val parsedSlack = ParserRegistry.parse(slackInput)
        assertEquals(1, parsedSlack.size)
        assertEquals("eng-ops", parsedSlack[0].threadTitle)
        assertEquals("eng-ops", parsedSlack[0].threadKey)
    }

    @Test
    fun `whatsapp deletion placeholder handles invisible unicode chars, sender prefix, and emoji`() {
        val samples = listOf(
            "\u200EThis message was deleted",
            "\u200F\uFE0F🚫 This message was deleted.",
            "Bob: This message was deleted",
            "Alice: \u200E🚫 You deleted this message!",
            "Vendor: \"This message was removed\""
        )
        for (sample in samples) {
            val parsed = ParserRegistry.parse(
                NotificationInput(
                    packageName = "com.whatsapp",
                    profileId = 0,
                    postTime = 1700000040000L,
                    isGroupSummary = false,
                    title = "Group",
                    text = sample,
                    conversationTitle = "Group",
                    messages = emptyList(),
                    extras = mapOf("sbnTag" to "grp@g.us")
                )
            )
            assertEquals("Expected 1 parsed message for '$sample'", 1, parsed.size)
            assertTrue("Expected deletion marker for '$sample'", parsed[0].isDeletionMarker)
        }
    }
}
