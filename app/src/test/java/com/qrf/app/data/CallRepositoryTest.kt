package com.qrf.app.data

import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.KeyValueStore
import com.qrf.app.data.prefs.PreferenceCipher
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.CallPersistence
import com.qrf.app.data.repo.CallRepository
import com.qrf.app.domain.calls.WhatsAppCallDetector
import com.qrf.app.domain.calls.WhatsAppCallInput
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CallRepositoryTest {

    private lateinit var persistence: FakeCallPersistence
    private lateinit var preferences: QrfPreferences
    private var contactLookupCalls = 0
    private var contactNameResult: String? = null
    private var nowMs = 1_000_000L
    private lateinit var repository: CallRepository

    @Before
    fun setUp() {
        persistence = FakeCallPersistence()
        preferences = QrfPreferences(
            store = InMemoryCallKeyValueStore(),
            cipher = IdentityCallCipher()
        )
        contactLookupCalls = 0
        contactNameResult = null
        nowMs = 1_000_000L
        repository = CallRepository(
            persistence = persistence,
            preferences = preferences,
            contactLookup = {
                contactLookupCalls++
                contactNameResult
            },
            clockMs = { nowMs }
        )
    }

    @Test
    fun `addEntry normalizes formatted numbers and rejects shortcodes`() = runTest {
        assertNull(repository.addEntry("321", "Short", CallListType.ALLOW))
        assertNull(repository.addEntry("Private", "Hidden", CallListType.BLOCK))

        val id = repository.addEntry("0801 234 5678", "Ada", CallListType.ALLOW)
        assertNotNull(id)
        assertEquals("+2348012345678", persistence.entries.single().normalizedNumber)

        val outcome = repository.screenCall("+234-801-234-5678", nowMs)
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, outcome.result.decision)
        assertEquals(0, contactLookupCalls)
    }

    @Test
    fun `in-flight calls count toward 5th call breakthrough without double counting after commit`() = runTest {
        preferences.callMode = CallMode.ALLOW_LIST_ONLY
        preferences.repeatCallerConfig = RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15)

        val outcomes = (1..4).map { idx ->
            repository.screenCall("+2348012345678", nowMs + idx * 1_000L)
        }
        assertTrue(outcomes.all { it.result.decision == CallDecision.SILENCED })

        // Before DB commit finishes, 5th call sees all 4 in-flight calls and breaks through.
        val fifthBeforeCommit = repository.screenCall("08012345678", nowMs + 5_000L)
        assertEquals(CallDecision.ALLOWED_REPEAT, fifthBeforeCommit.result.decision)

        // Commit first 3 calls and release outcome[3] + fifthBeforeCommit:
        // DB has 3 calls and in-flight has 0, so a new call must be SILENCED (proves no double-counting).
        outcomes.take(3).forEach { repository.recordScreenedCall(it) }
        repository.releaseReservations(outcomes[3])
        repository.releaseReservations(fifthBeforeCommit)
        val fourthAfterCommit = repository.screenCall("+2348012345678", nowMs + 6_000L)
        assertEquals(CallDecision.SILENCED, fourthAfterCommit.result.decision)

        // Commit that 4th call (DB now has 4, in-flight 0); 5th call breaks through.
        repository.recordScreenedCall(fourthAfterCommit)
        assertEquals(4, persistence.logs.size)
        val fifthAfterCommit = repository.screenCall("+2348012345678", nowMs + 7_000L)
        assertEquals(CallDecision.ALLOWED_REPEAT, fifthAfterCommit.result.decision)
    }

    @Test
    fun `auto-sms reservation prevents double send and releases cleanly on failure`() = runTest {
        preferences.autoSmsConfig = AutoSmsConfig(enabled = true, template = "In a meeting", cooldownMinutes = 30)

        val first = repository.screenCall("+2348012345678", nowMs)
        assertTrue(first.result.shouldSendAutoSms)
        assertTrue(first.reservedAutoSms)

        // Second rapid call sees the in-flight reservation and skips Auto-SMS.
        val second = repository.screenCall("08012345678", nowMs + 5_000L)
        assertFalse(second.result.shouldSendAutoSms)
        assertFalse(second.reservedAutoSms)

        // Simulate failed send: reservation is cleared so retry is allowed.
        val firstLogId = repository.recordScreenedCall(first)
        repository.completeAutoSmsAttempt(
            logId = firstLogId,
            normalizedNumber = "+2348012345678",
            reservedAtMs = nowMs,
            slotToken = first.autoSmsSlotToken!!,
            sent = false
        )
        assertFalse(persistence.logs.first { it.id == firstLogId }.autoSmsSent)

        val retry = repository.screenCall("+2348012345678", nowMs + 10_000L)
        assertTrue(retry.result.shouldSendAutoSms)
        assertTrue(retry.reservedAutoSms)

        val retryLogId = repository.recordScreenedCall(retry)
        repository.completeAutoSmsAttempt(
            logId = retryLogId,
            normalizedNumber = "+2348012345678",
            reservedAtMs = nowMs + 10_000L,
            slotToken = retry.autoSmsSlotToken!!,
            sent = true
        )
        assertTrue(persistence.logs.first { it.id == retryLogId }.autoSmsSent)

        // After persisted send=true, cooldown is enforced from DB.
        val cooledDown = repository.screenCall("+2348012345678", nowMs + 60_000L)
        assertFalse(cooledDown.result.shouldSendAutoSms)
    }

    @Test
    fun `recordScreenedCall and screenCall do not double count while insertLog is in flight`() = runTest {
        preferences.callMode = CallMode.ALLOW_LIST_ONLY
        preferences.repeatCallerConfig = RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15)

        val firstThree = (1..3).map { idx ->
            repository.screenCall("+2348012345678", nowMs + idx * 1_000L)
        }
        val insertStarted = CompletableDeferred<Unit>()
        val allowInsertReturn = CompletableDeferred<Unit>()
        persistence.onInsertLog = {
            if (!insertStarted.isCompleted) {
                insertStarted.complete(Unit)
                allowInsertReturn.await()
            }
        }

        // Start committing call #1; block right after it is added to persistence.logs but before returning.
        val commitJob = launch { repository.recordScreenedCall(firstThree[0]) }
        insertStarted.await()

        // Concurrent screenCall must wait for commit+token removal, seeing exactly 3 calls (not 4).
        val fourthCheck = async { repository.screenCall("+2348012345678", nowMs + 4_000L) }
        allowInsertReturn.complete(Unit)
        commitJob.join()

        assertEquals(CallDecision.SILENCED, fourthCheck.await().result.decision)
    }

    @Test
    fun `auto-sms zero cooldown uses unique slot tokens and lastSentAtCache survives db update failure`() = runTest {
        preferences.autoSmsConfig = AutoSmsConfig(enabled = true, template = "On call", cooldownMinutes = 0)
        val first = repository.screenCall("+2348012345678", nowMs)
        val second = repository.screenCall("+2348012345678", nowMs)
        assertTrue(first.reservedAutoSms)
        assertTrue(second.reservedAutoSms)
        assertTrue(first.autoSmsSlotToken != second.autoSmsSlotToken)

        val firstLogId = repository.recordScreenedCall(first)
        // Simulate DB update failure on sent=true: cache still remembers sent time once cooldown > 0.
        persistence.failUpdateAutoSmsSent = true
        runCatching {
            repository.completeAutoSmsAttempt(
                logId = firstLogId,
                normalizedNumber = "+2348012345678",
                reservedAtMs = nowMs,
                slotToken = first.autoSmsSlotToken!!,
                sent = true
            )
        }

        // Second slot is still isolated and not cleared by first slot completion.
        preferences.autoSmsConfig = AutoSmsConfig(enabled = true, template = "On call", cooldownMinutes = 30)
        val cooledByCache = repository.screenCall("+2348012345678", nowMs + 5_000L)
        assertFalse(cooledByCache.result.shouldSendAutoSms)

        // Completing second slot with sent=false releases only second slot; cache still enforces cooldown.
        val secondLogId = repository.recordScreenedCall(second)
        repository.completeAutoSmsAttempt(
            logId = secondLogId,
            normalizedNumber = "+2348012345678",
            reservedAtMs = nowMs,
            slotToken = second.autoSmsSlotToken!!,
            sent = false
        )
        val stillCooledByCache = repository.screenCall("+2348012345678", nowMs + 6_000L)
        assertFalse(stillCooledByCache.result.shouldSendAutoSms)
    }

    @Test
    fun `concurrent refreshSnapshot calls serialize cleanly and reflect latest entry`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val getAllCalls = AtomicInteger(0)
        persistence.onGetAllEntries = {
            if (getAllCalls.incrementAndGet() == 1) {
                gate.await()
            }
        }

        val slowRefresh = async { repository.refreshSnapshot() }
        val addJob = async {
            repository.addEntry("+2348012345678", "Ada", CallListType.ALLOW)
        }
        gate.complete(Unit)
        slowRefresh.await()
        addJob.await()

        val outcome = repository.screenCall("+2348012345678", nowMs)
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, outcome.result.decision)
    }

    @Test
    fun `releaseReservations clears pending call and auto-sms slot after timeout`() = runTest {
        preferences.autoSmsConfig = AutoSmsConfig(enabled = true, template = "Busy", cooldownMinutes = 30)
        val timedOut = repository.screenCall("+2348012345678", nowMs)
        assertTrue(timedOut.reservedAutoSms)
        assertNotNull(timedOut.pendingCallToken)

        repository.releaseReservations(timedOut)
        val next = repository.screenCall("+2348012345678", nowMs + 1_000L)
        assertTrue(next.result.shouldSendAutoSms)
        assertEquals(CallDecision.SILENCED, next.result.decision)
    }

    @Test
    fun `contact lookup runs on screening hot path only when allowAllSavedContacts is enabled`() = runTest {
        contactNameResult = "Chidi"
        preferences.allowAllSavedContacts = false
        val first = repository.screenCall("+2348033334444", nowMs)
        assertEquals(CallDecision.SILENCED, first.result.decision)
        assertEquals(0, contactLookupCalls)
        repository.recordScreenedCall(first)
        assertEquals(1, contactLookupCalls)
        assertEquals("Chidi", persistence.logs.single().contactName)

        preferences.allowAllSavedContacts = true
        val second = repository.screenCall("+2348033334444", nowMs + 1_000L)
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, second.result.decision)
        assertEquals(2, contactLookupCalls)
    }

    @Test
    fun `screenAndLogWhatsAppCall logs wa key and badge, matches displayName, and supports 5-in-15 breakthrough`() =
        runTest {
            preferences.callMode = CallMode.ALLOW_LIST_ONLY
            preferences.whatsappCallScreeningEnabled = true
            preferences.whatsappCallDeclineByDefault = false
            preferences.repeatCallerConfig = RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15)

            repository.addEntry("0801 234 5678", "Ada Obi", CallListType.ALLOW)
            val allowedCall = WhatsAppCallDetector.detect(
                WhatsAppCallInput("com.whatsapp.w4b", 0, "call", "ada obi", "Incoming voice call")
            )!!
            val allowedDecision = repository.screenAndLogWhatsAppCall(allowedCall, nowMs)
            assertEquals(CallDecision.ALLOWED_ALLOWLIST, allowedDecision)
            assertEquals("wa:0:ada obi", persistence.logs.last().normalizedNumber)
            assertEquals("WA Biz", persistence.logs.last().rawNumber)
            assertEquals("ada obi", persistence.logs.last().contactName)
            assertFalse(persistence.logs.last().autoSmsSent)

            val strangerCall = WhatsAppCallDetector.detect(
                WhatsAppCallInput("com.whatsapp", 95, "call", "Courier", "Incoming video call")
            )!!
            repeat(4) { idx ->
                val d = repository.screenAndLogWhatsAppCall(strangerCall, nowMs + (idx + 1) * 1_000L)
                assertEquals(CallDecision.SILENCED, d)
            }
            val fifthDecision = repository.screenAndLogWhatsAppCall(strangerCall, nowMs + 5_000L)
            assertEquals(CallDecision.ALLOWED_REPEAT, fifthDecision)
            assertEquals("wa:95:courier", persistence.logs.last().normalizedNumber)
            assertEquals("WA Dual", persistence.logs.last().rawNumber)
        }

    @Test
    fun `addEntry and screenCall use resolved SIM, network, and manual override country code`() = runTest {
        var simIso: String? = "gb"
        var networkIso: String? = "us"
        val isoRepo = CallRepository(
            persistence = persistence,
            preferences = preferences,
            simCountryIsoProvider = { simIso },
            networkCountryIsoProvider = { networkIso },
            clockMs = { nowMs }
        )

        // SIM ISO "gb" resolves +44
        assertEquals("+44", isoRepo.resolveEffectiveCountryCode())
        val ukId = isoRepo.addEntry("07700 900123", "UK Contact", CallListType.ALLOW)
        assertNotNull(ukId)
        assertEquals("+447700900123", persistence.entries.last().normalizedNumber)

        val ukOutcome = isoRepo.screenCall("07700 900123", nowMs)
        assertEquals("+447700900123", ukOutcome.normalizedNumber)
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, ukOutcome.result.decision)

        // Empty SIM falls back to network ISO "us" (+1)
        simIso = ""
        assertEquals("+1", isoRepo.resolveEffectiveCountryCode())

        // Manual override (+233) overrides SIM/network
        preferences.defaultCountryCode = "+233"
        assertEquals("+233", isoRepo.resolveEffectiveCountryCode())
        val ghOutcome = isoRepo.screenCall("0244 123 456", nowMs)
        assertEquals("+233244123456", ghOutcome.normalizedNumber)
    }

    @Test
    fun `screenAndLogWhatsAppCall re-normalizes local WhatsApp caller number with effective country code`() =
        runTest {
            val lookupArgs = mutableListOf<String>()
            val ukRepo = CallRepository(
                persistence = persistence,
                preferences = preferences,
                contactLookup = { arg ->
                    lookupArgs += arg
                    if (arg == "+447700900123") "UK Saved Contact" else null
                },
                simCountryIsoProvider = { "gb" },
                clockMs = { nowMs }
            )
            preferences.callMode = CallMode.ALLOW_LIST_ONLY
            preferences.whatsappCallScreeningEnabled = true
            preferences.whatsappCallDeclineByDefault = false
            preferences.allowAllSavedContacts = true

            // Detector runs without TelephonyManager IPC, so it defaults to +234.
            val detected = WhatsAppCallDetector.detect(
                WhatsAppCallInput("com.whatsapp", 0, "call", "07700 900123", "Incoming voice call")
            )!!
            assertEquals("+2347700900123", detected.normalizedPhone)

            // 1. Saved contact lookup receives +447700900123, decision is ALLOWED_ALLOWLIST, and log uses wa:0:+447700900123.
            val savedDecision = ukRepo.screenAndLogWhatsAppCall(detected, nowMs)
            assertEquals(CallDecision.ALLOWED_ALLOWLIST, savedDecision)
            assertEquals(listOf("+447700900123"), lookupArgs)
            assertEquals("wa:0:+447700900123", persistence.logs.last().normalizedNumber)

            // 2. Allow-list entry matching with allowAllSavedContacts disabled.
            preferences.allowAllSavedContacts = false
            ukRepo.addEntry("07700 900123", "UK Friend", CallListType.ALLOW)
            val allowDecision = ukRepo.screenAndLogWhatsAppCall(detected, nowMs + 1_000L)
            assertEquals(CallDecision.ALLOWED_ALLOWLIST, allowDecision)
            assertEquals("wa:0:+447700900123", persistence.logs.last().normalizedNumber)

            // 3. Block-list entry matching takes precedence and rejects/silences.
            ukRepo.addEntry("+447700900123", "UK Spam", CallListType.BLOCK, rejectInsteadOfSilence = true)
            val blockDecision = ukRepo.screenAndLogWhatsAppCall(detected, nowMs + 2_000L)
            assertEquals(CallDecision.REJECTED, blockDecision)
            assertEquals("wa:0:+447700900123", persistence.logs.last().normalizedNumber)
        }

    @Test
    fun `screenAndLogWhatsAppCallWithOutcome enforces auto-reply toggle, blocklist, non-blank template, and 30m cooldown`() =
        runTest {
            preferences.callMode = CallMode.ALLOW_LIST_ONLY
            preferences.whatsappCallScreeningEnabled = true
            preferences.whatsappCallDeclineByDefault = false
            preferences.whatsappCallAutoReplyEnabled = true
            preferences.autoSmsConfig = AutoSmsConfig(
                enabled = false,
                template = "In a meeting, will call back.",
                cooldownMinutes = 30
            )

            val caller = WhatsAppCallDetector.detect(
                WhatsAppCallInput("com.whatsapp", 0, "call", "+2348012345678", "Incoming voice call")
            )!!

            // 1. Silenced non-blocked caller triggers auto-reply.
            val first = repository.screenAndLogWhatsAppCallWithOutcome(caller, nowMs)
            assertEquals(CallDecision.SILENCED, first.decision)
            assertTrue(first.shouldAutoReply)
            assertEquals("In a meeting, will call back.", first.replyTemplate)
            repository.markWhatsAppAutoReplySent(first.logId)
            assertTrue(persistence.logs.single { it.id == first.logId }.autoSmsSent)

            // 2. Second call within 30 minutes is suppressed by cooldown.
            val withinCooldown = repository.screenAndLogWhatsAppCallWithOutcome(caller, nowMs + 29 * 60_000L)
            assertFalse(withinCooldown.shouldAutoReply)

            // 3. Call after 30 minutes triggers auto-reply again.
            val afterCooldown = repository.screenAndLogWhatsAppCallWithOutcome(caller, nowMs + 30 * 60_000L)
            assertTrue(afterCooldown.shouldAutoReply)

            // 4. Blocked caller never triggers auto-reply.
            repository.addEntry("+2348099999999", "Spammer", CallListType.BLOCK, rejectInsteadOfSilence = true)
            val blockedCaller = WhatsAppCallDetector.detect(
                WhatsAppCallInput("com.whatsapp", 0, "call", "Spammer", "Incoming voice call")
            )!!
            val blockedOutcome = repository.screenAndLogWhatsAppCallWithOutcome(blockedCaller, nowMs + 31 * 60_000L)
            assertEquals(CallDecision.REJECTED, blockedOutcome.decision)
            assertFalse(blockedOutcome.shouldAutoReply)
        }

    private class FakeCallPersistence : CallPersistence {
        private var nextEntryId = 1L
        private var nextLogId = 1L
        val entries = mutableListOf<CallEntryEntity>()
        val logs = mutableListOf<CallLogEntity>()
        var onInsertLog: (suspend () -> Unit)? = null
        var onGetAllEntries: (suspend () -> Unit)? = null
        var failUpdateAutoSmsSent: Boolean = false
        private val entriesFlow = MutableStateFlow<List<CallEntryEntity>>(emptyList())
        private val logsFlow = MutableStateFlow<List<CallLogEntity>>(emptyList())

        override suspend fun getAllEntries(): List<CallEntryEntity> {
            onGetAllEntries?.invoke()
            return entries.toList()
        }

        override suspend fun insertEntryIgnore(entry: CallEntryEntity): Long {
            if (entries.any { it.normalizedNumber == entry.normalizedNumber && it.listType == entry.listType }) {
                return -1L
            }
            val id = nextEntryId++
            entries += entry.copy(id = id)
            entriesFlow.value = entries.toList()
            return id
        }

        override suspend fun deleteEntryById(id: Long) {
            entries.removeAll { it.id == id }
            entriesFlow.value = entries.toList()
        }

        override fun observeEntries(): Flow<List<CallEntryEntity>> = entriesFlow.asStateFlow()

        override suspend fun insertLog(entry: CallLogEntity): Long {
            val id = nextLogId++
            logs += entry.copy(id = id)
            logsFlow.value = logs.toList()
            onInsertLog?.invoke()
            return id
        }

        override suspend fun updateLogAutoSmsSent(id: Long, autoSmsSent: Boolean) {
            if (failUpdateAutoSmsSent) {
                throw IllegalStateException("db update failed")
            }
            val idx = logs.indexOfFirst { it.id == id }
            if (idx >= 0) {
                logs[idx] = logs[idx].copy(autoSmsSent = autoSmsSent)
                logsFlow.value = logs.toList()
            }
        }

        override suspend fun getRecentNonBlockedCallTimestamps(
            normalizedNumber: String,
            sinceMs: Long
        ): List<Long> = logs
            .filter {
                it.normalizedNumber == normalizedNumber &&
                    it.calledAt >= sinceMs &&
                    !(it.callMode == CallMode.BLOCK_LIST &&
                        (it.decision == CallDecision.SILENCED || it.decision == CallDecision.REJECTED))
            }
            .map { it.calledAt }

        override suspend fun getLastAutoSmsSentAt(normalizedNumber: String): Long? = logs
            .filter { it.normalizedNumber == normalizedNumber && it.autoSmsSent }
            .maxOfOrNull { it.calledAt }

        override fun observeCallLog(): Flow<List<CallLogEntity>> = logsFlow.asStateFlow()
    }

    private class InMemoryCallKeyValueStore : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun writeAll(updates: Map<String, String?>) {
            for ((k, v) in updates) {
                if (v == null) map.remove(k) else map[k] = v
            }
        }
    }

    private class IdentityCallCipher : PreferenceCipher {
        override fun encryptString(value: String): String = value
        override fun decryptString(encoded: String): String = encoded
    }
}
