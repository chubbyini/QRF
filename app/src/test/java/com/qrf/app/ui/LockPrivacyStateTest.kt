package com.qrf.app.ui

import androidx.core.app.NotificationCompat
import com.qrf.app.capture.QrfAlertNotifier
import com.qrf.app.data.db.ConversationEntity
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.ui.edge.EdgePanelState
import com.qrf.app.ui.lock.AppLockPolicy
import com.qrf.app.ui.lock.PinAttemptTracker
import com.qrf.app.ui.lock.PinHasher
import com.qrf.app.ui.tile.FocusQuickSettingsTile
import com.qrf.app.ui.widget.WidgetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LockPrivacyStateTest {

    private fun sampleConversation(
        id: Long = 1L,
        title: String = "Ops Team",
        lane: Lane = Lane.URGENT,
        unreadCount: Int = 4,
        preview: String = "Server down right now"
    ): ConversationSummary = ConversationSummary(
        conversation = ConversationEntity(
            id = id,
            sourceAccountId = 10L,
            threadKey = "thread-$id",
            title = title,
            lane = lane,
            lastMessageAt = 1_700_000_000_000L,
            unreadCount = unreadCount
        ),
        sourceLabel = "WhatsApp",
        sourceBadge = "WA",
        packageName = "com.whatsapp",
        profileId = 0,
        lastMessageText = preview,
        lastMessageSender = "Ada",
        lastMessageDeleted = false,
        hasOtp = false,
        hasDeleted = false,
        hasUrgentMessage = lane == Lane.URGENT
    )

    @Test
    fun `EdgePanelState returns BlankLocked when App Lock is enabled`() {
        val state = EdgePanelState.fromLock(
            appLockEnabled = true,
            conversations = listOf(sampleConversation()),
            focusMode = FocusMode.WORK_ONLY
        )
        assertEquals(EdgePanelState.BlankLocked, state)
    }

    @Test
    fun `EdgePanelState returns Unlocked with conversations when App Lock is disabled`() {
        val conversations = listOf(
            sampleConversation(id = 1L, title = "On-Call", lane = Lane.URGENT),
            sampleConversation(id = 2L, title = "Design", lane = Lane.WORK)
        )
        val state = EdgePanelState.fromLock(
            appLockEnabled = false,
            conversations = conversations,
            focusMode = FocusMode.URGENT_ONLY
        )
        assertEquals(
            EdgePanelState.Unlocked(
                conversations = conversations,
                focusMode = FocusMode.URGENT_ONLY
            ),
            state
        )
    }

    @Test
    fun `WidgetState returns MarkOnly when App Lock is enabled`() {
        val state = WidgetState.fromLock(
            appLockEnabled = true,
            urgentUnread = 5,
            workUnread = 3,
            noiseUnread = 9
        )
        assertEquals(WidgetState.MarkOnly, state)
    }

    @Test
    fun `WidgetState returns UnlockedCounts when App Lock is disabled`() {
        val state = WidgetState.fromLock(
            appLockEnabled = false,
            urgentUnread = 5,
            workUnread = 3,
            noiseUnread = -1
        )
        assertEquals(
            WidgetState.UnlockedCounts(
                urgentUnread = 5,
                workUnread = 3,
                noiseUnread = 0
            ),
            state
        )
    }

    @Test
    fun `QrfAlertNotifier uses VISIBILITY_PRIVATE when App Lock is enabled and VISIBILITY_PUBLIC when disabled`() {
        assertEquals(
            NotificationCompat.VISIBILITY_PRIVATE,
            QrfAlertNotifier.notificationVisibility(appLockEnabled = true)
        )
        assertEquals(
            NotificationCompat.VISIBILITY_PUBLIC,
            QrfAlertNotifier.notificationVisibility(appLockEnabled = false)
        )
    }

    @Test
    fun `QrfAlertNotifier public lockscreen copy never leaks sender, body, or counts`() {
        val vipPublic = QrfAlertNotifier.publicCopyForVipAlert()
        assertEquals("QRF", vipPublic.first)
        assertEquals("New QRF alert", vipPublic.second)

        val snoozePublic = QrfAlertNotifier.publicCopyForSnooze()
        assertEquals("QRF", snoozePublic.first)
        assertEquals("Reminder ready", snoozePublic.second)

        val sitrepPublic = QrfAlertNotifier.publicCopyForSitrep()
        assertEquals("QRF", sitrepPublic.first)
        assertEquals("Daily summary ready", sitrepPublic.second)
    }

    @Test
    fun `AppLockPolicy enables FLAG_SECURE only when both App Lock and flagSecureEnabled are true`() {
        assertTrue(AppLockPolicy.shouldEnableFlagSecure(appLockEnabled = true, flagSecureEnabled = true))
        assertFalse(AppLockPolicy.shouldEnableFlagSecure(appLockEnabled = true, flagSecureEnabled = false))
        assertFalse(AppLockPolicy.shouldEnableFlagSecure(appLockEnabled = false, flagSecureEnabled = true))
        assertFalse(AppLockPolicy.shouldEnableFlagSecure(appLockEnabled = false, flagSecureEnabled = false))
    }

    @Test
    fun `PinHasher salts hashes and verifies matching PIN without storing plaintext`() {
        val hashA = PinHasher.hash("4829")
        val hashB = PinHasher.hash("4829")
        assertFalse(hashA.contains("4829"))
        assertNotEquals(hashA, hashB)
        assertTrue(PinHasher.verify("4829", hashA))
        assertTrue(PinHasher.verify("4829", hashB))
        assertFalse(PinHasher.verify("0000", hashA))
        assertFalse(PinHasher.verify("4829", "malformed-hash"))
    }

    @Test
    fun `FocusQuickSettingsTile cycles FocusMode and CallMode predictably`() {
        assertEquals(FocusMode.WORK_ONLY, FocusQuickSettingsTile.nextFocusMode(FocusMode.ALL))
        assertEquals(FocusMode.URGENT_ONLY, FocusQuickSettingsTile.nextFocusMode(FocusMode.WORK_ONLY))
        assertEquals(FocusMode.SILENT, FocusQuickSettingsTile.nextFocusMode(FocusMode.URGENT_ONLY))
        assertEquals(FocusMode.ALL, FocusQuickSettingsTile.nextFocusMode(FocusMode.SILENT))

        assertEquals(CallMode.BLOCK_LIST, FocusQuickSettingsTile.nextCallMode(CallMode.ALLOW_LIST_ONLY))
        assertEquals(CallMode.SILENCE_ALL, FocusQuickSettingsTile.nextCallMode(CallMode.BLOCK_LIST))
        assertEquals(CallMode.ALLOW_LIST_ONLY, FocusQuickSettingsTile.nextCallMode(CallMode.SILENCE_ALL))
    }

    @Test
    fun `PinAttemptTracker enforces 30s cooldown after 5 wrong attempts and resets after expiry or success`() {
        val tracker = PinAttemptTracker(maxAttempts = 5, cooldownMs = 30_000L)
        val t0 = 1_000_000L

        repeat(4) { attempt ->
            assertEquals(0L, tracker.recordFailure(t0 + attempt * 1_000L))
            assertFalse(tracker.isLockedOut(t0 + attempt * 1_000L))
        }

        // 5th failure triggers 30s cooldown.
        assertEquals(30_000L, tracker.recordFailure(t0 + 4_000L))
        assertTrue(tracker.isLockedOut(t0 + 4_000L))
        assertEquals(30_000L, tracker.remainingCooldownMs(t0 + 4_000L))
        assertEquals(15_000L, tracker.remainingCooldownMs(t0 + 19_000L))

        // Cooldown expires cleanly at +34s.
        assertFalse(tracker.isLockedOut(t0 + 34_000L))
        assertEquals(0L, tracker.remainingCooldownMs(t0 + 34_000L))

        // Fresh failures after expiry start counting from zero again.
        assertEquals(0L, tracker.recordFailure(t0 + 35_000L))
        assertFalse(tracker.isLockedOut(t0 + 35_000L))

        // Success clears counter immediately.
        tracker.recordFailure(t0 + 36_000L)
        tracker.recordFailure(t0 + 37_000L)
        tracker.recordFailure(t0 + 38_000L)
        tracker.reset()
        assertEquals(0L, tracker.recordFailure(t0 + 39_000L))
        assertFalse(tracker.isLockedOut(t0 + 39_000L))
    }
}
