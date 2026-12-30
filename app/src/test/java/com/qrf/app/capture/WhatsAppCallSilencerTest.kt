package com.qrf.app.capture

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WhatsAppCallSilencerTest {

    private class FakeAudioMuteController(
        var dndGranted: Boolean = true,
        var interruptionFilter: Int = FILTER_ALL,
        var ringerMode: Int = RINGER_NORMAL,
        var ringVolume: Int = 5
    ) : CallAudioMuteController {
        val appliedFilters = mutableListOf<Int>()
        val appliedRingerModes = mutableListOf<Int>()
        val appliedRingVolumes = mutableListOf<Int>()

        override fun isDndAccessGranted(): Boolean = dndGranted
        override fun currentInterruptionFilter(): Int = interruptionFilter
        override fun setInterruptionFilter(filter: Int): Boolean {
            appliedFilters += filter
            interruptionFilter = filter
            return true
        }
        override fun currentRingerMode(): Int = ringerMode
        override fun setRingerMode(mode: Int): Boolean {
            appliedRingerModes += mode
            ringerMode = mode
            return true
        }
        override fun currentRingVolume(): Int = ringVolume
        override fun setRingVolume(volume: Int): Boolean {
            appliedRingVolumes += volume
            ringVolume = volume
            return true
        }

        companion object {
            const val FILTER_ALL = 1
            const val FILTER_ALARMS = 4
            const val RINGER_NORMAL = 2
        }
    }

    @Test
    fun `overlapping silenced calls keep DND muted until the last call key is removed`() = runTest(StandardTestDispatcher()) {
        val controller = FakeAudioMuteController(
            dndGranted = true,
            interruptionFilter = FakeAudioMuteController.FILTER_ALL
        )
        val silencer = WhatsAppCallSilencer(
            controller = controller,
            scope = backgroundScope,
            safetyTimeoutMs = 90_000L
        )

        silencer.silenceCall("key-1")
        assertTrue(silencer.isMuted)
        assertEquals(FakeAudioMuteController.FILTER_ALARMS, controller.interruptionFilter)
        assertEquals(1, controller.appliedFilters.size)

        // Second call joins and key-1 is re-posted; must not overwrite saved prior filter.
        silencer.silenceCall("key-1")
        silencer.silenceCall("key-2")
        assertEquals(1, controller.appliedFilters.size)

        // Ending key-1 while key-2 is still active keeps mute engaged.
        silencer.onCallEnded("key-1")
        assertTrue(silencer.isMuted)
        assertEquals(FakeAudioMuteController.FILTER_ALARMS, controller.interruptionFilter)

        // Ending the last call restores exact prior interruption filter.
        silencer.onCallEnded("key-2")
        assertFalse(silencer.isMuted)
        assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
    }

    @Test
    fun `90-second safety timer automatically restores prior audio state when removal callback is missed`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = false,
                ringerMode = FakeAudioMuteController.RINGER_NORMAL,
                ringVolume = 6
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope,
                safetyTimeoutMs = 90_000L
            )

            silencer.silenceCall("stuck-key")
            assertTrue(silencer.isMuted)
            assertEquals(0, controller.ringVolume)

            advanceTimeBy(89_999L)
            runCurrent()
            assertTrue(silencer.isMuted)

            advanceTimeBy(1L)
            runCurrent()
            assertFalse(silencer.isMuted)
            assertEquals(6, controller.ringVolume)
            assertEquals(FakeAudioMuteController.RINGER_NORMAL, controller.ringerMode)
        }

    @Test
    fun `declineCall invokes decline action and does not leave DND muted`() = runTest(StandardTestDispatcher()) {
        val controller = FakeAudioMuteController(
            dndGranted = true,
            interruptionFilter = FakeAudioMuteController.FILTER_ALL
        )
        val silencer = WhatsAppCallSilencer(
            controller = controller,
            scope = backgroundScope
        )
        var declineInvoked = 0

        silencer.silenceCall("key-decline")
        assertTrue(silencer.isMuted)

        val declined = silencer.declineCall("key-decline") {
            declineInvoked++
        }
        assertTrue(declined)
        assertEquals(1, declineInvoked)
        assertFalse(silencer.isMuted)
        assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
    }

    @Test
    fun `90-second safety timer notifies expired keys listener and restoreAll restores immediately`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = true,
                interruptionFilter = FakeAudioMuteController.FILTER_ALL
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope,
                safetyTimeoutMs = 90_000L
            )
            val expiredBatches = mutableListOf<Set<String>>()
            val listener: (Set<String>) -> Unit = { expiredBatches += it }
            silencer.setOnKeysExpiredListener(listener)

            silencer.silenceCall("stuck-1")
            silencer.silenceCall("stuck-2")
            assertTrue(silencer.isMuted)

            advanceTimeBy(90_000L)
            runCurrent()
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(listOf(setOf("stuck-1", "stuck-2")), expiredBatches)

            // restoreAll clears active keys and restores prior state immediately (e.g. listener disconnect/destroy).
            silencer.silenceCall("active-before-disconnect")
            assertTrue(silencer.isMuted)
            silencer.restoreAll()
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
        }

    @Test
    fun `DND granted mutes both interruption filter and STREAM_RING and restores both on call end`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = true,
                interruptionFilter = FakeAudioMuteController.FILTER_ALL,
                ringVolume = 7
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope,
                safetyTimeoutMs = 90_000L
            )

            silencer.silenceCall("wa-call-1")
            assertTrue(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALARMS, controller.interruptionFilter)
            assertEquals(0, controller.ringVolume)
            assertEquals(listOf(FakeAudioMuteController.FILTER_ALARMS), controller.appliedFilters)
            assertEquals(listOf(0), controller.appliedRingVolumes)

            silencer.onCallEnded("wa-call-1")
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(7, controller.ringVolume)
        }

    @Test
    fun `declineCall returns false when decline action throws`() = runTest(StandardTestDispatcher()) {
        val controller = FakeAudioMuteController(
            dndGranted = true,
            interruptionFilter = FakeAudioMuteController.FILTER_ALL
        )
        val silencer = WhatsAppCallSilencer(
            controller = controller,
            scope = backgroundScope
        )

        val declined = silencer.declineCall("key-fail") {
            error("PendingIntent canceled")
        }
        assertFalse(declined)
        assertFalse(silencer.isMuted)
    }
}
