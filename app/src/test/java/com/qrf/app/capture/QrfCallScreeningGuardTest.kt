package com.qrf.app.capture

import com.qrf.app.domain.model.CallDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class QrfCallScreeningGuardTest {

    @Test
    fun `fast evaluation responds once with evaluated decision and invokes accepted callback`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val responses = CopyOnWriteArrayList<CallDecision>()
            val accepted = CountDownLatch(1)
            val failedOpen = AtomicBoolean(false)

            QrfCallScreeningService.screenWithFailOpenGuard(
                scope = scope,
                timeoutMs = 180L,
                evaluate = { CallDecision.SILENCED },
                decisionOf = { it },
                onRespond = { responses += it },
                onAccepted = { accepted.countDown() },
                onLateResult = { failedOpen.set(true) },
                onFailOpen = { failedOpen.set(true) }
            )

            assertTrue(accepted.await(1, TimeUnit.SECONDS))
            assertEquals(listOf(CallDecision.SILENCED), responses)
            assertTrue(!failedOpen.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `timeout fails open once and routes late evaluation to onLateResult`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val responses = CopyOnWriteArrayList<CallDecision>()
            val responded = CountDownLatch(1)
            val lateReceived = CountDownLatch(1)
            val acceptedCalled = AtomicBoolean(false)

            QrfCallScreeningService.screenWithFailOpenGuard(
                scope = scope,
                timeoutMs = 50L,
                evaluate = {
                    delay(200L)
                    CallDecision.REJECTED
                },
                decisionOf = { it },
                onRespond = {
                    responses += it
                    responded.countDown()
                },
                onAccepted = { acceptedCalled.set(true) },
                onLateResult = { lateReceived.countDown() },
                onFailOpen = {}
            )

            assertTrue(responded.await(1, TimeUnit.SECONDS))
            assertTrue(lateReceived.await(1, TimeUnit.SECONDS))
            assertEquals(listOf(CallDecision.FAIL_OPEN), responses)
            assertTrue(!acceptedCalled.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `evaluation exception fails open once and reports error`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val responses = CopyOnWriteArrayList<CallDecision>()
            val failOpenLatch = CountDownLatch(1)
            val acceptedCalled = AtomicBoolean(false)

            QrfCallScreeningService.screenWithFailOpenGuard(
                scope = scope,
                timeoutMs = 180L,
                evaluate = { throw IllegalStateException("db unavailable") },
                decisionOf = { CallDecision.REJECTED },
                onRespond = { responses += it },
                onAccepted = { acceptedCalled.set(true) },
                onLateResult = {},
                onFailOpen = { err ->
                    assertTrue(err is IllegalStateException)
                    failOpenLatch.countDown()
                }
            )

            assertTrue(failOpenLatch.await(1, TimeUnit.SECONDS))
            assertEquals(listOf(CallDecision.FAIL_OPEN), responses)
            assertTrue(!acceptedCalled.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `throwing onRespond releases reservations via onLateResult and reports error to onFailOpen`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val lateLatch = CountDownLatch(1)
            val failOpenLatch = CountDownLatch(1)
            val acceptedCalled = AtomicBoolean(false)
            val capturedError = java.util.concurrent.atomic.AtomicReference<Throwable?>()

            QrfCallScreeningService.screenWithFailOpenGuard(
                scope = scope,
                timeoutMs = 180L,
                evaluate = { CallDecision.SILENCED },
                decisionOf = { it },
                onRespond = { throw IllegalStateException("binder dead") },
                onAccepted = { acceptedCalled.set(true) },
                onLateResult = { lateLatch.countDown() },
                onFailOpen = { err ->
                    capturedError.set(err)
                    failOpenLatch.countDown()
                }
            )

            assertTrue(lateLatch.await(1, TimeUnit.SECONDS))
            assertTrue(failOpenLatch.await(1, TimeUnit.SECONDS))
            assertTrue(capturedError.get() is IllegalStateException)
            assertTrue(!acceptedCalled.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `deferred lazy repository initialization runs inside evaluate and fails open on cold-start stall`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val callerThread = Thread.currentThread().name
            val initThread = AtomicReference<String>()
            val initStarted = CountDownLatch(1)
            val responded = CountDownLatch(1)
            val responses = CopyOnWriteArrayList<CallDecision>()
            val lazyRepo by lazy {
                initThread.set(Thread.currentThread().name)
                initStarted.countDown()
                Thread.sleep(250L)
                CallDecision.REJECTED
            }

            QrfCallScreeningService.screenWithFailOpenGuard(
                scope = scope,
                timeoutMs = 50L,
                evaluate = { lazyRepo },
                decisionOf = { it },
                onRespond = {
                    responses += it
                    responded.countDown()
                },
                onAccepted = {},
                onLateResult = {},
                onFailOpen = {}
            )

            assertTrue(initStarted.await(1, TimeUnit.SECONDS))
            assertNotEquals(callerThread, initThread.get())
            assertTrue(responded.await(1, TimeUnit.SECONDS))
            assertEquals(listOf(CallDecision.FAIL_OPEN), responses)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `SCREEN_TIMEOUT_MS is 2500ms within Telecom 5000ms limit`() {
        assertEquals(2_500L, QrfCallScreeningService.SCREEN_TIMEOUT_MS)
    }

    @Test
    fun `onScreenCall does not touch callRepository or smsReplyGateway before entering guard`() {
        val source = File("src/main/java/com/qrf/app/capture/QrfCallScreeningService.kt").readText()
        val guardStart = source.indexOf("screenWithFailOpenGuard(")
        val onScreenStart = source.indexOf("override fun onScreenCall(")
        assertTrue(onScreenStart in 0 until guardStart)
        val preamble = source.substring(onScreenStart, guardStart)
        assertFalse(
            "callRepository must not be accessed before screenWithFailOpenGuard",
            preamble.lines().filterNot { it.trimStart().startsWith("//") }.any { it.contains("callRepository") }
        )
        assertFalse(
            "smsReplyGateway must not be accessed before screenWithFailOpenGuard",
            preamble.lines().filterNot { it.trimStart().startsWith("//") }.any { it.contains("smsReplyGateway") }
        )
    }
}
