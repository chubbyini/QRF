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
        var ringVolume: Int = 5,
        var allowSetInterruptionFilter: Boolean = true
    ) : CallAudioMuteController {
        val appliedFilters = mutableListOf<Int>()
        val appliedRingerModes = mutableListOf<Int>()
        val appliedRingVolumes = mutableListOf<Int>()
        val operations = mutableListOf<String>()

        override fun isDndAccessGranted(): Boolean = dndGranted
        override fun currentInterruptionFilter(): Int = interruptionFilter
        override fun setInterruptionFilter(filter: Int): Boolean {
            appliedFilters += filter
            operations += "filter:$filter"
            if (!allowSetInterruptionFilter) return false
            interruptionFilter = filter
            return true
        }
        override fun currentRingerMode(): Int = ringerMode
        override fun setRingerMode(mode: Int): Boolean {
            appliedRingerModes += mode
            operations += "ringer:$mode"
            ringerMode = mode
            return true
        }
        override fun currentRingVolume(): Int = ringVolume
        override fun setRingVolume(volume: Int): Boolean {
            appliedRingVolumes += volume
            operations += "volume:$volume"
            ringVolume = volume
            return true
        }

        companion object {
            const val FILTER_ALL = 1
            const val FILTER_NONE = 3
            const val FILTER_ALARMS = 4
            const val RINGER_SILENT = 0
            const val RINGER_VIBRATE = 1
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

    @Test
    fun `alreadyMuted DND filters leave ringVolume and ringerMode untouched and restore nothing`() =
        runTest(StandardTestDispatcher()) {
            listOf(
                FakeAudioMuteController.FILTER_ALARMS,
                FakeAudioMuteController.FILTER_NONE
            ).forEach { existingFilter ->
                val controller = FakeAudioMuteController(
                    dndGranted = true,
                    interruptionFilter = existingFilter,
                    ringerMode = FakeAudioMuteController.RINGER_NORMAL,
                    ringVolume = 6
                )
                val silencer = WhatsAppCallSilencer(
                    controller = controller,
                    scope = backgroundScope
                )

                silencer.silenceCall("wa-call")
                assertTrue(silencer.isMuted)
                assertEquals(existingFilter, controller.interruptionFilter)
                assertEquals(FakeAudioMuteController.RINGER_NORMAL, controller.ringerMode)
                assertEquals(6, controller.ringVolume)
                assertTrue(controller.operations.isEmpty())

                silencer.onCallEnded("wa-call")
                assertFalse(silencer.isMuted)
                assertEquals(existingFilter, controller.interruptionFilter)
                assertEquals(FakeAudioMuteController.RINGER_NORMAL, controller.ringerMode)
                assertEquals(6, controller.ringVolume)
                assertTrue(controller.operations.isEmpty())
            }
        }

    @Test
    fun `DND with RINGER_MODE_NORMAL and non-zero ringVolume mutes both and restores filter then volume then ringerMode`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = true,
                interruptionFilter = FakeAudioMuteController.FILTER_ALL,
                ringerMode = FakeAudioMuteController.RINGER_NORMAL,
                ringVolume = 7
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope
            )

            silencer.silenceCall("wa-call-1")
            assertEquals(FakeAudioMuteController.FILTER_ALARMS, controller.interruptionFilter)
            assertEquals(0, controller.ringVolume)
            assertEquals(FakeAudioMuteController.RINGER_SILENT, controller.ringerMode)

            controller.operations.clear()
            silencer.onCallEnded("wa-call-1")
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(7, controller.ringVolume)
            assertEquals(FakeAudioMuteController.RINGER_NORMAL, controller.ringerMode)
            assertEquals(
                listOf(
                    "filter:${FakeAudioMuteController.FILTER_ALL}",
                    "volume:7",
                    "ringer:${FakeAudioMuteController.RINGER_NORMAL}"
                ),
                controller.operations
            )
        }

    @Test
    fun `DND with RINGER_MODE_VIBRATE sets silent ringer without touching ringVolume and restores vibrate`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = true,
                interruptionFilter = FakeAudioMuteController.FILTER_ALL,
                ringerMode = FakeAudioMuteController.RINGER_VIBRATE,
                ringVolume = 5
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope
            )

            silencer.silenceCall("wa-dnd-vibrate")
            assertEquals(FakeAudioMuteController.FILTER_ALARMS, controller.interruptionFilter)
            assertEquals(FakeAudioMuteController.RINGER_SILENT, controller.ringerMode)
            assertEquals(5, controller.ringVolume)
            assertTrue(controller.appliedRingVolumes.isEmpty())

            controller.operations.clear()
            silencer.onCallEnded("wa-dnd-vibrate")
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(FakeAudioMuteController.RINGER_VIBRATE, controller.ringerMode)
            assertEquals(5, controller.ringVolume)
            assertTrue(controller.appliedRingVolumes.isEmpty())
            assertEquals(
                listOf(
                    "filter:${FakeAudioMuteController.FILTER_ALL}",
                    "ringer:${FakeAudioMuteController.RINGER_VIBRATE}"
                ),
                controller.operations
            )
        }

    @Test
    fun `RINGER_MODE_VIBRATE with non-zero ringVolume restores vibrate without calling setRingVolume`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = false,
                ringerMode = FakeAudioMuteController.RINGER_VIBRATE,
                ringVolume = 5
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope
            )

            silencer.silenceCall("wa-vibrate")
            assertTrue(silencer.isMuted)
            assertEquals(FakeAudioMuteController.RINGER_SILENT, controller.ringerMode)
            assertEquals(5, controller.ringVolume)
            assertTrue(controller.appliedRingVolumes.isEmpty())

            silencer.onCallEnded("wa-vibrate")
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.RINGER_VIBRATE, controller.ringerMode)
            assertEquals(5, controller.ringVolume)
            assertTrue(controller.appliedRingVolumes.isEmpty())
            assertEquals(
                listOf(
                    FakeAudioMuteController.RINGER_SILENT,
                    FakeAudioMuteController.RINGER_VIBRATE
                ),
                controller.appliedRingerModes
            )
        }

    @Test
    fun `setInterruptionFilter returning false falls back to ringer and volume mute`() =
        runTest(StandardTestDispatcher()) {
            val controller = FakeAudioMuteController(
                dndGranted = true,
                interruptionFilter = FakeAudioMuteController.FILTER_ALL,
                ringerMode = FakeAudioMuteController.RINGER_NORMAL,
                ringVolume = 4,
                allowSetInterruptionFilter = false
            )
            val silencer = WhatsAppCallSilencer(
                controller = controller,
                scope = backgroundScope
            )

            silencer.silenceCall("wa-fallback")
            assertTrue(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(FakeAudioMuteController.RINGER_SILENT, controller.ringerMode)
            assertEquals(0, controller.ringVolume)

            silencer.onCallEnded("wa-fallback")
            assertFalse(silencer.isMuted)
            assertEquals(FakeAudioMuteController.FILTER_ALL, controller.interruptionFilter)
            assertEquals(4, controller.ringVolume)
            assertEquals(FakeAudioMuteController.RINGER_NORMAL, controller.ringerMode)
        }
}
