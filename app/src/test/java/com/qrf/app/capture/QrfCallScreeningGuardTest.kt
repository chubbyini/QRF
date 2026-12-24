package com.qrf.app.capture

import com.qrf.app.domain.model.CallDecision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
}
