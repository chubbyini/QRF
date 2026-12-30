package com.qrf.app.capture

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationHealthMonitorTest {

    @After
    fun tearDown() {
        QrfNotificationListenerService.resetTelemetryForTest()
    }

    @Test
    fun `allHealthy depends on core permissions while preserving live telemetry fields`() {
        val healthy = HealthStatus(
            listenerConnected = true,
            callScreeningHeld = true,
            batteryExempt = true,
            dndAccessGranted = false,
            listenerBound = true,
            keepAliveRunning = true,
            lastCapturedAtMs = 1_700_000_000_000L,
            lastIngestError = null
        )
        assertTrue(healthy.allHealthy)

        val missingListener = healthy.copy(listenerConnected = false)
        assertFalse(missingListener.allHealthy)

        val missingRole = healthy.copy(callScreeningHeld = false)
        assertFalse(missingRole.allHealthy)

        val missingBattery = healthy.copy(batteryExempt = false)
        assertFalse(missingBattery.allHealthy)
    }

    @Test
    fun `refresh updates status with live listener, keepAlive, and capture telemetry`() {
        var bound = false
        var running = false
        var lastCaptured: Long? = null
        var lastError: String? = null

        val monitor = NotificationHealthMonitor(
            checkListenerConnected = { true },
            checkCallScreeningHeld = { true },
            checkBatteryExempt = { false },
            checkDndAccessGranted = { true },
            checkListenerBound = { bound },
            checkKeepAliveRunning = { running },
            readLastCapturedAtMs = { lastCaptured },
            readLastIngestError = { lastError }
        )

        val initial = monitor.status.value
        assertTrue(initial.listenerConnected)
        assertFalse(initial.listenerBound)
        assertFalse(initial.keepAliveRunning)
        assertNull(initial.lastCapturedAtMs)
        assertNull(initial.lastIngestError)

        bound = true
        running = true
        lastCaptured = 123_456L
        lastError = "IllegalStateException"

        val refreshed = monitor.refresh()
        assertTrue(refreshed.listenerBound)
        assertTrue(refreshed.keepAliveRunning)
        assertEquals(123_456L, refreshed.lastCapturedAtMs)
        assertEquals("IllegalStateException", refreshed.lastIngestError)
        assertEquals(refreshed, monitor.status.value)
    }

    @Test
    fun `live telemetry flows update status reactively without manual refresh`() = runTest {
        QrfNotificationListenerService.resetTelemetryForTest()
        val monitor = NotificationHealthMonitor(
            checkListenerConnected = { true },
            checkCallScreeningHeld = { true },
            checkBatteryExempt = { true },
            checkDndAccessGranted = { true },
            liveTelemetryScope = backgroundScope
        )
        runCurrent()
        assertFalse(monitor.status.value.listenerBound)
        assertNull(monitor.status.value.lastCapturedAtMs)
        assertNull(monitor.status.value.lastIngestError)

        QrfNotificationListenerService.recordListenerConnected()
        runCurrent()
        assertTrue(monitor.status.value.listenerBound)

        QrfNotificationListenerService.recordIngestFailure(IllegalArgumentException("bad"))
        runCurrent()
        assertEquals("IllegalArgumentException", monitor.status.value.lastIngestError)

        QrfNotificationListenerService.recordIngestSuccess(555_000L)
        runCurrent()
        assertEquals(555_000L, monitor.status.value.lastCapturedAtMs)
        assertNull(monitor.status.value.lastIngestError)

        QrfNotificationListenerService.recordListenerDisconnected()
        runCurrent()
        assertFalse(monitor.status.value.listenerBound)
    }
}
