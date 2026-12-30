package com.qrf.app.ui

import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.prefs.KeyValueStore
import com.qrf.app.data.prefs.PreferenceCipher
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.CallPersistence
import com.qrf.app.data.repo.CallRepository
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var persistence: FakeCallPersistence
    private lateinit var preferences: QrfPreferences
    private lateinit var repository: CallRepository
    private var nowMs = 1_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        persistence = FakeCallPersistence()
        preferences = QrfPreferences(
            store = InMemoryKeyValueStore(),
            cipher = IdentityCipher()
        )
        nowMs = 1_000_000L
        repository = CallRepository(
            persistence = persistence,
            preferences = preferences,
            clockMs = { nowMs }
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `exposes default repeat and auto-sms config alongside partitioned lists and chronological logs`() =
        runTest(testDispatcher) {
            persistence.seedEntries(
                listOf(
                    CallEntryEntity(1L, "+2348011111111", "Ada", CallListType.ALLOW, false, 100L),
                    CallEntryEntity(2L, "+2348022222222", "Spam", CallListType.BLOCK, true, 200L)
                )
            )
            persistence.seedLogs(
                listOf(
                    CallLogEntity(
                        id = 1L,
                        normalizedNumber = "+2348033333333",
                        rawNumber = "08033333333",
                        contactName = null,
                        calledAt = 1_000L,
                        callMode = CallMode.ALLOW_LIST_ONLY,
                        decision = CallDecision.SILENCED,
                        autoSmsSent = true
                    ),
                    CallLogEntity(
                        id = 2L,
                        normalizedNumber = "+2348011111111",
                        rawNumber = "+2348011111111",
                        contactName = "Ada",
                        calledAt = 2_000L,
                        callMode = CallMode.ALLOW_LIST_ONLY,
                        decision = CallDecision.ALLOWED_ALLOWLIST,
                        autoSmsSent = false
                    )
                )
            )

            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            val state = viewModel.uiState.value
            assertEquals(CallMode.ALLOW_LIST_ONLY, state.callMode)
            assertFalse(state.allowAllSavedContacts)
            assertFalse(state.defaultRejectInsteadOfSilence)
            assertTrue(state.whatsappCallScreeningEnabled)
            assertFalse(state.whatsappCallDeclineByDefault)
            assertEquals(RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15), state.repeatConfig)
            assertEquals(
                AutoSmsConfig(
                    enabled = false,
                    template = QrfPreferences.DEFAULT_AUTO_SMS_TEMPLATE,
                    cooldownMinutes = 30
                ),
                state.autoSmsConfig
            )
            assertEquals(listOf("+2348011111111"), state.allowEntries.map { it.normalizedNumber })
            assertEquals(listOf("+2348022222222"), state.blockEntries.map { it.normalizedNumber })
            assertEquals(listOf(2L, 1L), state.callLog.map { it.id })
        }

    @Test
    fun `toggling call mode, saved contacts, and reject default persists to preferences and updates state`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            viewModel.setCallMode(CallMode.SILENCE_ALL)
            viewModel.setAllowAllSavedContacts(true)
            viewModel.setDefaultRejectInsteadOfSilence(true)
            runCurrent()

            assertEquals(CallMode.SILENCE_ALL, preferences.callMode)
            assertTrue(preferences.allowAllSavedContacts)
            assertTrue(preferences.rejectInsteadOfSilenceDefault)

            val state = viewModel.uiState.value
            assertEquals(CallMode.SILENCE_ALL, state.callMode)
            assertTrue(state.allowAllSavedContacts)
            assertTrue(state.defaultRejectInsteadOfSilence)

            viewModel.setCallMode(CallMode.BLOCK_LIST)
            runCurrent()
            assertEquals(CallMode.BLOCK_LIST, preferences.callMode)
            assertEquals(CallMode.BLOCK_LIST, viewModel.uiState.value.callMode)
        }

    @Test
    fun `toggling whatsapp call screening and decline default persists to preferences and updates state`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            assertTrue(viewModel.uiState.value.whatsappCallScreeningEnabled)
            assertFalse(viewModel.uiState.value.whatsappCallDeclineByDefault)

            viewModel.setWhatsappCallScreeningEnabled(false)
            viewModel.setWhatsappCallDeclineByDefault(true)
            runCurrent()

            assertFalse(preferences.whatsappCallScreeningEnabled)
            assertTrue(preferences.whatsappCallDeclineByDefault)
            assertFalse(viewModel.uiState.value.whatsappCallScreeningEnabled)
            assertTrue(viewModel.uiState.value.whatsappCallDeclineByDefault)

            viewModel.setWhatsappCallScreeningEnabled(true)
            viewModel.setWhatsappCallDeclineByDefault(false)
            runCurrent()
            assertTrue(preferences.whatsappCallScreeningEnabled)
            assertFalse(preferences.whatsappCallDeclineByDefault)
            assertTrue(viewModel.uiState.value.whatsappCallScreeningEnabled)
            assertFalse(viewModel.uiState.value.whatsappCallDeclineByDefault)
            assertFalse(viewModel.uiState.value.whatsappCallAutoReplyEnabled)

            viewModel.setWhatsAppCallAutoReplyEnabled(true)
            runCurrent()
            assertTrue(preferences.whatsappCallAutoReplyEnabled)
            assertTrue(viewModel.uiState.value.whatsappCallAutoReplyEnabled)

            viewModel.setWhatsAppCallAutoReplyEnabled(false)
            runCurrent()
            assertFalse(preferences.whatsappCallAutoReplyEnabled)
            assertFalse(viewModel.uiState.value.whatsappCallAutoReplyEnabled)
        }

    @Test
    fun `adding normalized allow and block entries rejects shortcodes and removing deletes entry`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            val results = mutableListOf<AddCallEntryResult>()
            viewModel.addCallEntry("321", "Shortcode", CallListType.ALLOW) { results += it }
            viewModel.addCallEntry("Private", "Hidden", CallListType.BLOCK) { results += it }
            assertEquals(
                listOf(AddCallEntryResult.InvalidNumber, AddCallEntryResult.InvalidNumber),
                results
            )

            results.clear()
            viewModel.addCallEntry("0801 234 5678", "Ada", CallListType.ALLOW) { results += it }
            viewModel.addCallEntry(
                rawNumber = "0809-876-5432",
                displayName = "",
                listType = CallListType.BLOCK,
                rejectInsteadOfSilence = true
            ) { results += it }
            runCurrent()

            assertEquals(2, results.size)
            assertTrue(results[0] is AddCallEntryResult.Added)
            assertFalse((results[0] as AddCallEntryResult.Added).blockPrecedenceWarning)
            assertTrue(results[1] is AddCallEntryResult.Added)
            assertFalse((results[1] as AddCallEntryResult.Added).blockPrecedenceWarning)

            val afterAdd = viewModel.uiState.value
            assertEquals(1, afterAdd.allowEntries.size)
            assertEquals("+2348012345678", afterAdd.allowEntries.single().normalizedNumber)
            assertEquals("Ada", afterAdd.allowEntries.single().displayName)

            assertEquals(1, afterAdd.blockEntries.size)
            assertEquals("+2348098765432", afterAdd.blockEntries.single().normalizedNumber)
            assertEquals("+2348098765432", afterAdd.blockEntries.single().displayName)
            assertTrue(afterAdd.blockEntries.single().rejectInsteadOfSilence)

            viewModel.removeCallEntry(afterAdd.allowEntries.single().id)
            runCurrent()

            val afterRemove = viewModel.uiState.value
            assertTrue(afterRemove.allowEntries.isEmpty())
            assertEquals(1, afterRemove.blockEntries.size)
        }

    @Test
    fun `addCallEntry surfaces Duplicate on conflict and blockPrecedenceWarning when adding blocked number to Allow`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            val results = mutableListOf<AddCallEntryResult>()
            viewModel.addCallEntry("0801 234 5678", "Ada", CallListType.ALLOW) { results += it }
            runCurrent()

            // Same normalized number with different formatting triggers Duplicate.
            viewModel.addCallEntry("+2348012345678", "Ada Duplicate", CallListType.ALLOW) { results += it }
            runCurrent()

            // Adding a number to BLOCK then ALLOW surfaces blockPrecedenceWarning = true.
            viewModel.addCallEntry("0809-876-5432", "Spam", CallListType.BLOCK) { results += it }
            runCurrent()
            viewModel.addCallEntry("+2348098765432", "Spam Override?", CallListType.ALLOW) { results += it }
            runCurrent()

            assertEquals(4, results.size)
            val firstAdd = results[0] as AddCallEntryResult.Added
            assertEquals("+2348012345678", firstAdd.normalizedNumber)
            assertFalse(firstAdd.blockPrecedenceWarning)

            assertEquals(
                AddCallEntryResult.Duplicate(
                    normalizedNumber = "+2348012345678",
                    listType = CallListType.ALLOW
                ),
                results[1]
            )

            val blockAdd = results[2] as AddCallEntryResult.Added
            assertFalse(blockAdd.blockPrecedenceWarning)

            val allowWithBlockWarning = results[3] as AddCallEntryResult.Added
            assertEquals("+2348098765432", allowWithBlockWarning.normalizedNumber)
            assertTrue(allowWithBlockWarning.blockPrecedenceWarning)
        }

    @Test
    fun `updating repeat-caller and auto-sms configs persists valid values and ignores invalid bounds`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            viewModel.updateRepeatConfig(enabled = false, thresholdCalls = 3, windowMinutes = 10)
            val savedSms = viewModel.updateAutoSmsConfig(
                enabled = true,
                template = "In a focus block, will call back.",
                cooldownMinutes = 45
            )
            runCurrent()
            assertEquals(AutoSmsUpdateResult.Saved, savedSms)

            val expectedRepeat = RepeatCallerConfig(enabled = false, thresholdCalls = 3, windowMinutes = 10)
            val expectedAutoSms = AutoSmsConfig(
                enabled = true,
                template = "In a focus block, will call back.",
                cooldownMinutes = 45
            )
            assertEquals(expectedRepeat, preferences.repeatCallerConfig)
            assertEquals(expectedAutoSms, preferences.autoSmsConfig)
            assertEquals(expectedRepeat, viewModel.uiState.value.repeatConfig)
            assertEquals(expectedAutoSms, viewModel.uiState.value.autoSmsConfig)

            // Out-of-bounds updates must be ignored rather than throwing or corrupting state.
            viewModel.updateRepeatConfig(enabled = true, thresholdCalls = 0, windowMinutes = 10)
            viewModel.updateRepeatConfig(enabled = true, thresholdCalls = 5, windowMinutes = 0)
            assertEquals(
                AutoSmsUpdateResult.InvalidCooldown,
                viewModel.updateAutoSmsConfig(enabled = true, template = "Valid", cooldownMinutes = -1)
            )
            assertEquals(
                AutoSmsUpdateResult.BlankTemplateWhenEnabled,
                viewModel.updateAutoSmsConfig(enabled = true, template = "   ", cooldownMinutes = 30)
            )
            runCurrent()

            assertEquals(expectedRepeat, preferences.repeatCallerConfig)
            assertEquals(expectedAutoSms, preferences.autoSmsConfig)
        }

    @Test
    fun `enabling auto-sms with blank template is rejected while disabling with blank template is allowed`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            assertEquals(
                AutoSmsUpdateResult.Saved,
                viewModel.updateAutoSmsConfig(enabled = false, template = "   ", cooldownMinutes = 30)
            )
            assertEquals(
                AutoSmsUpdateResult.BlankTemplateWhenEnabled,
                viewModel.updateAutoSmsConfig(enabled = true, template = "", cooldownMinutes = 30)
            )
            runCurrent()

            assertFalse(preferences.autoSmsConfig.enabled)
            assertFalse(viewModel.uiState.value.autoSmsConfig.enabled)
        }

    @Test
    fun `entry mutations run on mutationScope even after UI scope is cancelled`() =
        runTest(testDispatcher) {
            val uiScope = CoroutineScope(testDispatcher + SupervisorJob())
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = uiScope,
                mutationScope = backgroundScope
            )
            runCurrent()

            uiScope.coroutineContext[Job]!!.cancel()
            viewModel.addCallEntry("+2348012345678", "Ada", CallListType.ALLOW)
            runCurrent()

            assertEquals(1, persistence.entries.size)
            assertEquals("+2348012345678", persistence.entries.single().normalizedNumber)
        }

    @Test
    fun `exposes effectiveCountryCode and allows setting or clearing manual override`() =
        runTest(testDispatcher) {
            val isoRepo = CallRepository(
                persistence = persistence,
                preferences = preferences,
                simCountryIsoProvider = { "gb" },
                clockMs = { nowMs }
            )
            val viewModel = CallsViewModel(
                repository = isoRepo,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            assertEquals("", viewModel.uiState.value.configuredCountryCode)
            assertEquals("+44", viewModel.uiState.value.effectiveCountryCode)

            assertFalse(viewModel.setDefaultCountryCode("44"))
            assertEquals("", viewModel.uiState.value.configuredCountryCode)

            assertTrue(viewModel.setDefaultCountryCode(" +234 "))
            runCurrent()
            assertEquals("+234", preferences.defaultCountryCode)
            assertEquals("+234", viewModel.uiState.value.configuredCountryCode)
            assertEquals("+234", viewModel.uiState.value.effectiveCountryCode)

            // Adding a local number uses the effective country code
            viewModel.addCallEntry("0801 234 5678", "Ada", CallListType.ALLOW)
            runCurrent()
            assertEquals("+2348012345678", persistence.entries.last().normalizedNumber)

            // Clearing reverts to SIM auto-detection (+44)
            assertTrue(viewModel.setDefaultCountryCode(""))
            runCurrent()
            assertEquals("", preferences.defaultCountryCode)
            assertEquals("+44", viewModel.uiState.value.effectiveCountryCode)
        }

    private class InMemoryKeyValueStore : KeyValueStore {
        private val data = mutableMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun writeAll(updates: Map<String, String?>) {
            for ((k, v) in updates) {
                if (v == null) data.remove(k) else data[k] = v
            }
        }
    }

    private class IdentityCipher : PreferenceCipher {
        override fun encryptString(value: String): String = value
        override fun decryptString(encoded: String): String = encoded
    }

    private class FakeCallPersistence : CallPersistence {
        private var nextEntryId = 1L
        private var nextLogId = 1L
        val entries = mutableListOf<CallEntryEntity>()
        val logs = mutableListOf<CallLogEntity>()
        private val entriesFlow = MutableStateFlow<List<CallEntryEntity>>(emptyList())
        private val logsFlow = MutableStateFlow<List<CallLogEntity>>(emptyList())

        fun seedEntries(seed: List<CallEntryEntity>) {
            entries.clear()
            entries.addAll(seed)
            nextEntryId = (seed.maxOfOrNull { it.id } ?: 0L) + 1L
            entriesFlow.value = entries.toList()
        }

        fun seedLogs(seed: List<CallLogEntity>) {
            logs.clear()
            logs.addAll(seed)
            nextLogId = (seed.maxOfOrNull { it.id } ?: 0L) + 1L
            logsFlow.value = logs.toList()
        }

        override suspend fun getAllEntries(): List<CallEntryEntity> = entries.toList()

        override suspend fun insertEntryIgnore(entry: CallEntryEntity): Long {
            if (entries.any { it.normalizedNumber == entry.normalizedNumber && it.listType == entry.listType }) {
                return -1L
            }
            val id = if (entry.id == 0L) nextEntryId++ else entry.id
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
            val id = if (entry.id == 0L) nextLogId++ else entry.id
            logs += entry.copy(id = id)
            logsFlow.value = logs.toList()
            return id
        }

        override suspend fun updateLogAutoSmsSent(id: Long, autoSmsSent: Boolean) {
            val idx = logs.indexOfFirst { it.id == id }
            if (idx >= 0) {
                logs[idx] = logs[idx].copy(autoSmsSent = autoSmsSent)
                logsFlow.value = logs.toList()
            }
        }

        override suspend fun getRecentNonBlockedCallTimestamps(
            normalizedNumber: String,
            sinceMs: Long
        ): List<Long> = emptyList()

        override suspend fun getLastAutoSmsSentAt(normalizedNumber: String): Long? = null

        override fun observeCallLog(): Flow<List<CallLogEntity>> = logsFlow.asStateFlow()
    }
}
