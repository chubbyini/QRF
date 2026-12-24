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
    fun `adding normalized allow and block entries rejects shortcodes and removing deletes entry`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            assertFalse(viewModel.addCallEntry("321", "Shortcode", CallListType.ALLOW))
            assertFalse(viewModel.addCallEntry("Private", "Hidden", CallListType.BLOCK))

            assertTrue(viewModel.addCallEntry("0801 234 5678", "Ada", CallListType.ALLOW))
            assertTrue(
                viewModel.addCallEntry(
                    rawNumber = "0809-876-5432",
                    displayName = "",
                    listType = CallListType.BLOCK,
                    rejectInsteadOfSilence = true
                )
            )
            runCurrent()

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
    fun `updating repeat-caller and auto-sms configs persists valid values and ignores invalid bounds`() =
        runTest(testDispatcher) {
            val viewModel = CallsViewModel(
                repository = repository,
                preferences = preferences,
                scope = backgroundScope
            )
            runCurrent()

            viewModel.updateRepeatConfig(enabled = false, thresholdCalls = 3, windowMinutes = 10)
            viewModel.updateAutoSmsConfig(
                enabled = true,
                template = "In a focus block, will call back.",
                cooldownMinutes = 45
            )
            runCurrent()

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
            viewModel.updateAutoSmsConfig(enabled = true, template = "Valid", cooldownMinutes = -1)
            runCurrent()

            assertEquals(expectedRepeat, preferences.repeatCallerConfig)
            assertEquals(expectedAutoSms, preferences.autoSmsConfig)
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
            assertTrue(viewModel.addCallEntry("+2348012345678", "Ada", CallListType.ALLOW))
            runCurrent()

            assertEquals(1, persistence.entries.size)
            assertEquals("+2348012345678", persistence.entries.single().normalizedNumber)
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
