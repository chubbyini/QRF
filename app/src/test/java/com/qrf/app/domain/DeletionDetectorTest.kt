package com.qrf.app.domain

import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.ParsedMessage
import com.qrf.app.domain.parser.StyleMessage
import com.qrf.app.domain.triage.ActiveMessageSnapshot
import com.qrf.app.domain.triage.DeletionDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeletionDetectorTest {

    private val waInput = NotificationInput(
        packageName = "com.whatsapp",
        profileId = 0,
        postTime = 1005L,
        isGroupSummary = false,
        title = "Ada",
        text = "This message was deleted",
        conversationTitle = null,
        messages = emptyList(),
        extras = mapOf("threadKey" to "t1")
    )

    @Test
    fun `whatsapp deletion placeholder flags matching recent message without erasing text`() {
        val active = listOf(ActiveMessageSnapshot("fp_1", "Ada", "Meet at 5", 1000L))
        val placeholder = ParsedMessage("t1", "Ada", "Ada", "This message was deleted", 1005L, isDeletionMarker = true)
        val retracted = DeletionDetector.detectRetractedFingerprints(waInput, listOf(placeholder), active)
        assertEquals(listOf("fp_1"), retracted)
    }

    @Test
    fun `user swipe away cancellation reasons never trigger deletion`() {
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(1)) // REASON_CLICK
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(2)) // REASON_CANCEL
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(3)) // REASON_CANCEL_ALL
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(8)) // REASON_APP_CANCEL (dismiss originals / read in-app)
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(9)) // REASON_APP_CANCEL_ALL
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(10)) // REASON_LISTENER_CANCEL
        assertTrue(DeletionDetector.shouldIgnoreRemovalReason(11)) // REASON_LISTENER_CANCEL_ALL
        assertFalse(DeletionDetector.shouldIgnoreRemovalReason(999))
    }

    @Test
    fun `deletion placeholder flags latest matching sender message and skips retained messages in same bundle`() {
        val active = listOf(
            ActiveMessageSnapshot("fp_1", "Ada", "Earlier hello", 1000L),
            ActiveMessageSnapshot("fp_2", "Ada", "Secret note", 2000L),
            ActiveMessageSnapshot("fp_3", "Ben", "Other message", 2500L)
        )
        val bundleInput = waInput.copy(
            postTime = 3000L,
            conversationTitle = "Project",
            messages = listOf(
                StyleMessage("Ada", "Earlier hello", 1000L),
                StyleMessage("Ada", "This message was deleted", 2005L),
                StyleMessage("Ben", "Other message", 2500L)
            )
        )
        val parsed = listOf(
            ParsedMessage("t1", "Project", "Ada", "Earlier hello", 1000L, isDeletionMarker = false),
            ParsedMessage("t1", "Project", "Ada", "This message was deleted", 2005L, isDeletionMarker = true),
            ParsedMessage("t1", "Project", "Ben", "Other message", 2500L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(bundleInput, parsed, active)
        assertEquals(listOf("fp_2"), retracted)
    }

    @Test
    fun `deletion placeholder does not falsely flag a different sender when original was never captured`() {
        val active = listOf(ActiveMessageSnapshot("fp_ada", "Ada", "Stay safe", 1000L))
        val placeholder = ParsedMessage("t1", "Project", "Ben", "This message was deleted", 2000L, isDeletionMarker = true)
        val retracted = DeletionDetector.detectRetractedFingerprints(waInput, listOf(placeholder), active)
        assertTrue(retracted.isEmpty())
    }

    @Test
    fun `reposted MessagingStyle bundle dropping a recent message flags its fingerprint`() {
        val active = listOf(
            ActiveMessageSnapshot("fp_1", "Ada", "First", 1000L),
            ActiveMessageSnapshot("fp_2", "Ada", "Retracted secret", 2000L),
            ActiveMessageSnapshot("fp_3", "Ben", "Third", 3000L)
        )
        val slackRepost = NotificationInput(
            packageName = "com.Slack",
            profileId = 0,
            postTime = 4000L,
            isGroupSummary = false,
            title = "#ops",
            text = null,
            conversationTitle = "#ops",
            messages = listOf(
                StyleMessage("Ada", "First", 1000L),
                StyleMessage("Ben", "Third", 3000L)
            ),
            extras = mapOf("threadKey" to "ops")
        )
        val parsed = listOf(
            ParsedMessage("ops", "#ops", "Ada", "First", 1000L, isDeletionMarker = false),
            ParsedMessage("ops", "#ops", "Ben", "Third", 3000L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(slackRepost, parsed, active)
        assertEquals(listOf("fp_2"), retracted)
    }

    @Test
    fun `reposted MessagingStyle bundle dropping newest message flags it while older pre-bundle messages remain intact`() {
        val active = listOf(
            ActiveMessageSnapshot("fp_old", "Ada", "Yesterday read", 500L),
            ActiveMessageSnapshot("fp_1", "Ada", "Still here", 1000L),
            ActiveMessageSnapshot("fp_2", "Ada", "Deleted latest", 2000L)
        )
        val waRepost = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 3000L,
            isGroupSummary = false,
            title = "Ada",
            text = null,
            conversationTitle = null,
            messages = listOf(StyleMessage("Ada", "Still here", 1000L)),
            extras = mapOf("threadKey" to "t1")
        )
        val parsed = listOf(
            ParsedMessage("t1", "Ada", "Ada", "Still here", 1000L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(waRepost, parsed, active)
        assertEquals(listOf("fp_2"), retracted)
    }

    @Test
    fun `new MessagingStyle notification after older messages were read does not flag older messages`() {
        val active = listOf(ActiveMessageSnapshot("fp_old", "Ada", "Read earlier", 1000L))
        val newNotification = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 5000L,
            isGroupSummary = false,
            title = "Ada",
            text = null,
            conversationTitle = null,
            messages = listOf(StyleMessage("Ada", "Fresh message", 5000L)),
            extras = mapOf("threadKey" to "t1")
        )
        val parsed = listOf(
            ParsedMessage("t1", "Ada", "Ada", "Fresh message", 5000L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(newNotification, parsed, active)
        assertTrue(retracted.isEmpty())
    }

    @Test
    fun `plain single notification without MessagingStyle bundle does not trigger bundle retraction`() {
        val active = listOf(ActiveMessageSnapshot("fp_1", "Ada", "Earlier", 1000L))
        val plainFollowup = waInput.copy(
            postTime = 2000L,
            text = "Normal followup",
            messages = emptyList()
        )
        val parsed = listOf(
            ParsedMessage("t1", "Ada", "Ada", "Normal followup", 2000L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(plainFollowup, parsed, active)
        assertTrue(retracted.isEmpty())
    }

    @Test
    fun `deletion placeholder with group title sender falls back to most recent active message in thread`() {
        val active = listOf(
            ActiveMessageSnapshot("fp_1", "Ada", "First note", 1000L),
            ActiveMessageSnapshot("fp_2", "Ben", "Second note", 2000L)
        )
        val groupTitlePlaceholder = ParsedMessage(
            threadKey = "t1",
            threadTitle = "Project",
            sender = "Project",
            text = "This message was deleted",
            sentAt = 2500L,
            isDeletionMarker = true
        )
        val retracted = DeletionDetector.detectRetractedFingerprints(
            waInput.copy(title = "Project", conversationTitle = "Project"),
            listOf(groupTitlePlaceholder),
            active
        )
        assertEquals(listOf("fp_2"), retracted)
    }

    @Test
    fun `previousBundleFingerprints detects deletion of oldest message in shrunk MessagingStyle bundle`() {
        val active = listOf(
            ActiveMessageSnapshot("fp_1", "Ada", "Oldest in bundle", 1000L),
            ActiveMessageSnapshot("fp_2", "Ben", "Still in bundle", 2000L)
        )
        val shrunkBundle = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 3000L,
            isGroupSummary = false,
            title = "Project",
            text = null,
            conversationTitle = "Project",
            messages = listOf(StyleMessage("Ben", "Still in bundle", 2000L)),
            extras = mapOf("threadKey" to "t1")
        )
        val parsed = listOf(
            ParsedMessage("t1", "Project", "Ben", "Still in bundle", 2000L, isDeletionMarker = false)
        )

        val retracted = DeletionDetector.detectRetractedFingerprints(
            input = shrunkBundle,
            parsed = parsed,
            activeThreadMessages = active,
            previousBundleFingerprints = setOf("fp_1", "fp_2")
        )
        assertEquals(listOf("fp_1"), retracted)
    }
}
