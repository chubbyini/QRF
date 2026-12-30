package com.qrf.app.ui

import com.qrf.app.capture.HealthStatus
import com.qrf.app.data.db.ConversationEntity
import com.qrf.app.data.db.ConversationSummary
import com.qrf.app.data.db.MessageEntity
import com.qrf.app.data.db.MessageWithThread
import com.qrf.app.data.db.SourceAccountEntity
import com.qrf.app.data.db.TriageRuleEntity
import com.qrf.app.data.prefs.KeyValueStore
import com.qrf.app.data.prefs.PreferenceCipher
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.repo.MessagePersistence
import com.qrf.app.data.repo.MessageRepository
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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
class RulesViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var persistence: FakeRulesPersistence
    private lateinit var preferences: QrfPreferences
    private lateinit var repository: MessageRepository
    private lateinit var healthFlow: MutableStateFlow<HealthStatus>
    private var refreshCalls = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        persistence = FakeRulesPersistence()
        preferences = QrfPreferences(
            store = InMemoryKeyValueStore(),
            cipher = IdentityCipher()
        )
        repository = MessageRepository(
            persistence = persistence,
            preferences = preferences
        )
        healthFlow = MutableStateFlow(
            HealthStatus(
                listenerConnected = false,
                callScreeningHeld = false,
                batteryExempt = false
            )
        )
        refreshCalls = 0
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `exposes initial counts, retention, lock state, and health status`() = runTest(testDispatcher) {
        persistence.emitAccounts(
            listOf(
                SourceAccountEntity(1L, "com.whatsapp", 0, "WhatsApp", "WA", captureEnabled = true),
                SourceAccountEntity(2L, "com.whatsapp", 95, "WhatsApp Dual", "WA Dual", captureEnabled = true),
                SourceAccountEntity(3L, "com.example.promo", 0, "Promo", "Promo", captureEnabled = false)
            )
        )
        persistence.emitRules(
            listOf(
                TriageRuleEntity(1L, Lane.URGENT, MatchType.KEYWORD, "outage", isVip = true, enabled = true, priority = 10),
                TriageRuleEntity(2L, Lane.URGENT, MatchType.SENDER_OR_TITLE, "On-call", isVip = true, enabled = false, priority = 5),
                TriageRuleEntity(3L, Lane.WORK, MatchType.APP_SOURCE, "com.Slack", isVip = false, enabled = true, priority = 5),
                TriageRuleEntity(4L, Lane.WORK, MatchType.KEYWORD, "standup", isVip = false, enabled = true, priority = 1),
                TriageRuleEntity(5L, Lane.NOISE, MatchType.APP_SOURCE, "com.example.deals", isVip = false, enabled = true, priority = 0),
                TriageRuleEntity(6L, Lane.NOISE, MatchType.KEYWORD, "coupon", isVip = false, enabled = true, priority = 0)
            )
        )
        preferences.retentionDays = 14
        preferences.appLockEnabled = true
        healthFlow.value = HealthStatus(
            listenerConnected = true,
            callScreeningHeld = false,
            batteryExempt = true
        )

        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = { refreshCalls++ },
            scope = backgroundScope
        )
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(2, state.captureAppCount)
        assertEquals(1, state.urgentRuleCount)
        assertEquals(2, state.workRuleCount)
        assertEquals(1, state.noiseAppCount)
        assertEquals(14, state.retentionDays)
        assertTrue(state.appLockEnabled)
        assertEquals(
            HealthStatus(
                listenerConnected = true,
                callScreeningHeld = false,
                batteryExempt = true
            ),
            state.healthStatus
        )
    }

    @Test
    fun `updates uiState when rules, accounts, preferences, and health status change`() = runTest(testDispatcher) {
        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = {
                refreshCalls++
                healthFlow.value = HealthStatus(
                    listenerConnected = true,
                    callScreeningHeld = true,
                    batteryExempt = true
                )
            },
            scope = backgroundScope
        )
        runCurrent()

        assertEquals(0, viewModel.uiState.value.captureAppCount)
        assertEquals(0, viewModel.uiState.value.urgentRuleCount)
        assertEquals(0, viewModel.uiState.value.workRuleCount)
        assertEquals(0, viewModel.uiState.value.noiseAppCount)
        assertEquals(QrfPreferences.DEFAULT_RETENTION_DAYS, viewModel.uiState.value.retentionDays)
        assertFalse(viewModel.uiState.value.appLockEnabled)
        assertFalse(viewModel.uiState.value.healthStatus.allHealthy)

        viewModel.saveTriageRule(
            lane = Lane.URGENT,
            matchType = MatchType.KEYWORD,
            pattern = "urgent",
            isVip = true,
            priority = 10
        )
        viewModel.saveTriageRule(
            lane = Lane.WORK,
            matchType = MatchType.APP_SOURCE,
            pattern = "com.Slack",
            isVip = false,
            priority = 5
        )
        viewModel.saveTriageRule(
            lane = Lane.NOISE,
            matchType = MatchType.APP_SOURCE,
            pattern = "com.example.news",
            isVip = false,
            priority = 0
        )
        viewModel.addSourceAccount(
            packageName = "com.whatsapp",
            profileId = 0,
            label = "WhatsApp",
            badge = "WA"
        )
        viewModel.setRetentionDays(60)
        viewModel.setAppLockEnabled(true)
        viewModel.refreshHealth()
        runCurrent()

        val updated = viewModel.uiState.value
        assertEquals(1, updated.captureAppCount)
        assertEquals(1, updated.urgentRuleCount)
        assertEquals(1, updated.workRuleCount)
        assertEquals(1, updated.noiseAppCount)
        assertEquals(60, updated.retentionDays)
        assertTrue(updated.appLockEnabled)
        assertEquals(1, refreshCalls)
        assertTrue(updated.healthStatus.allHealthy)
    }

    @Test
    fun `eraseAllHistory clears history while keeping rules and accounts`() = runTest(testDispatcher) {
        persistence.emitAccounts(
            listOf(SourceAccountEntity(1L, "com.whatsapp", 0, "WhatsApp", "WA", captureEnabled = true))
        )
        persistence.emitRules(
            listOf(TriageRuleEntity(1L, Lane.WORK, MatchType.APP_SOURCE, "com.whatsapp", isVip = false, enabled = true, priority = 1))
        )

        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = { refreshCalls++ },
            scope = backgroundScope
        )
        runCurrent()

        viewModel.eraseAllHistory()
        runCurrent()

        assertEquals(1, persistence.eraseAllHistoryCalls)
        assertEquals(1, viewModel.uiState.value.captureAppCount)
        assertEquals(1, viewModel.uiState.value.workRuleCount)
    }

    @Test
    fun `mutations run on mutationScope even after UI scope is cancelled`() = runTest(testDispatcher) {
        val uiScope = kotlinx.coroutines.CoroutineScope(
            testDispatcher + kotlinx.coroutines.SupervisorJob()
        )
        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = { refreshCalls++ },
            scope = uiScope,
            mutationScope = backgroundScope
        )
        runCurrent()

        uiScope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        viewModel.eraseAllHistory()
        runCurrent()

        assertEquals(1, persistence.eraseAllHistoryCalls)
    }

    @Test
    fun `sitrep time validation and backup export-restore state transitions work cleanly`() = runTest(testDispatcher) {
        val scheduledTimes = mutableListOf<String>()
        var historyErasedNotified = false
        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = { refreshCalls++ },
            scope = backgroundScope,
            onSitrepTimeChanged = { scheduledTimes += it },
            onHistoryErased = { historyErasedNotified = true }
        )
        runCurrent()

        viewModel.setSitrepTime("bad-time")
        assertEquals(QrfPreferences.DEFAULT_SITREP_TIME, viewModel.uiState.value.sitrepTime)
        assertTrue(scheduledTimes.isEmpty())

        viewModel.setSitrepTime("09:15")
        runCurrent()
        assertEquals("09:15", viewModel.uiState.value.sitrepTime)
        assertEquals(listOf("09:15"), scheduledTimes)

        viewModel.eraseAllHistory()
        runCurrent()
        assertTrue(historyErasedNotified)

        val passphrase = "test-pass".toCharArray()
        viewModel.runBackupExport(passphrase) { chars ->
            assertEquals("test-pass", String(chars))
            Result.success("Exported OK")
        }
        runCurrent()
        assertEquals("test-pass", String(passphrase))
        assertFalse(viewModel.uiState.value.backupInProgress)
        assertEquals("Exported OK", viewModel.uiState.value.backupStatusMessage)
        assertEquals(null, viewModel.uiState.value.backupErrorMessage)

        viewModel.runBackupRestore("wrong".toCharArray()) {
            Result.failure(IllegalArgumentException("Bad passphrase"))
        }
        runCurrent()
        assertFalse(viewModel.uiState.value.backupInProgress)
        assertEquals(null, viewModel.uiState.value.backupStatusMessage)
        assertEquals("Bad passphrase", viewModel.uiState.value.backupErrorMessage)

        viewModel.clearBackupNotice()
        runCurrent()
        assertEquals(null, viewModel.uiState.value.backupStatusMessage)
        assertEquals(null, viewModel.uiState.value.backupErrorMessage)
    }

    @Test
    fun `backgroundKeepAliveEnabled defaults to true and updates preferences and uiState`() = runTest(testDispatcher) {
        val viewModel = RulesViewModel(
            repository = repository,
            preferences = preferences,
            healthStatus = healthFlow,
            onRefreshHealth = { refreshCalls++ },
            scope = backgroundScope
        )
        runCurrent()

        assertTrue(viewModel.uiState.value.backgroundKeepAliveEnabled)

        viewModel.setBackgroundKeepAliveEnabled(false)
        runCurrent()
        assertFalse(preferences.backgroundKeepAliveEnabled)
        assertFalse(viewModel.uiState.value.backgroundKeepAliveEnabled)

        viewModel.setBackgroundKeepAliveEnabled(true)
        runCurrent()
        assertTrue(preferences.backgroundKeepAliveEnabled)
        assertTrue(viewModel.uiState.value.backgroundKeepAliveEnabled)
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

    private class FakeRulesPersistence : MessagePersistence {
        private val accountsFlow = MutableStateFlow<List<SourceAccountEntity>>(emptyList())
        private val rulesFlow = MutableStateFlow<List<TriageRuleEntity>>(emptyList())
        private var nextRuleId = 1L
        private var nextAccountId = 1L
        var eraseAllHistoryCalls = 0

        fun emitAccounts(accounts: List<SourceAccountEntity>) {
            accountsFlow.value = accounts
        }

        fun emitRules(rules: List<TriageRuleEntity>) {
            rulesFlow.value = rules
        }

        override suspend fun <T> inTransaction(block: suspend () -> T): T = block()

        override suspend fun getSourceAccount(packageName: String, profileId: Int): SourceAccountEntity? =
            accountsFlow.value.firstOrNull { it.packageName == packageName && it.profileId == profileId }

        override suspend fun getSourceAccountById(id: Long): SourceAccountEntity? =
            accountsFlow.value.firstOrNull { it.id == id }

        override suspend fun upsertSourceAccountAndGet(
            packageName: String,
            profileId: Int,
            label: String,
            badge: String
        ): SourceAccountEntity {
            getSourceAccount(packageName, profileId)?.let { return it }
            val entity = SourceAccountEntity(
                id = nextAccountId++,
                packageName = packageName,
                profileId = profileId,
                label = label,
                badge = badge
            )
            accountsFlow.value = accountsFlow.value + entity
            return entity
        }

        override suspend fun updateSourceAccount(entity: SourceAccountEntity) {
            accountsFlow.value = accountsFlow.value.map { if (it.id == entity.id) entity else it }
        }

        override fun observeSourceAccounts(): Flow<List<SourceAccountEntity>> = accountsFlow

        override suspend fun getEnabledTriageRules(): List<TriageRuleEntity> =
            rulesFlow.value.filter { it.enabled }

        override fun observeTriageRules(): Flow<List<TriageRuleEntity>> = rulesFlow

        override suspend fun insertTriageRule(entity: TriageRuleEntity): Long {
            val id = if (entity.id == 0L) nextRuleId++ else entity.id
            rulesFlow.value = rulesFlow.value + entity.copy(id = id)
            return id
        }

        override suspend fun updateTriageRule(entity: TriageRuleEntity) {
            rulesFlow.value = rulesFlow.value.map { if (it.id == entity.id) entity else it }
        }

        override suspend fun deleteTriageRule(id: Long) {
            rulesFlow.value = rulesFlow.value.filterNot { it.id == id }
        }

        override suspend fun getConversation(sourceAccountId: Long, threadKey: String): ConversationEntity? = null

        override suspend fun upsertConversationAndReturnId(
            sourceAccountId: Long,
            threadKey: String,
            title: String,
            lane: Lane,
            lastMessageAt: Long
        ): Long = 0L

        override suspend fun getConversationById(id: Long): ConversationEntity? = null

        override fun observeConversations(): Flow<List<ConversationSummary>> = flowOf(emptyList())

        override fun observeConversationSummary(id: Long): Flow<ConversationSummary?> = flowOf(null)

        override fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> = flowOf(emptyList())

        override fun observeDeletedWithThread(): Flow<List<MessageWithThread>> = flowOf(emptyList())

        override suspend fun getRecentActiveMessages(conversationId: Long, limit: Int): List<MessageEntity> =
            emptyList()

        override suspend fun markMessagesDeleted(fingerprints: List<String>, deletedAt: Long): Int = 0

        override suspend fun insertMessageIgnore(entity: MessageEntity): Long = -1L

        override suspend fun updateConversationAfterMessage(
            id: Long,
            title: String,
            lane: Lane,
            lastMessageAt: Long,
            incrementUnread: Int
        ) = Unit

        override suspend fun updateConversationPinned(id: Long, pinned: Boolean) = Unit

        override suspend fun updateConversationLane(id: Long, lane: Lane, laneOverridden: Boolean) = Unit

        override suspend fun clearConversationUnread(id: Long) = Unit

        override fun observeSearchFts(
            matchQuery: String,
            sourceAccountId: Long?,
            lane: Lane?,
            deletedOnly: Boolean
        ): Flow<List<MessageWithThread>> = flowOf(emptyList())

        override fun observeFiltered(
            sourceAccountId: Long?,
            lane: Lane?,
            deletedOnly: Boolean
        ): Flow<List<MessageWithThread>> = flowOf(emptyList())

        override suspend fun getOldestMessageSentAtMs(): Long? = null

        override suspend fun deleteMessagesOlderThan(cutoffMs: Long): Int = 0

        override suspend fun deleteMessagesBySourceAccount(sourceAccountId: Long): Int = 0

        override suspend fun deleteConversationsBySourceAccount(sourceAccountId: Long): Int = 0

        override suspend fun deleteAllMessages(): Int = 0

        override suspend fun deleteAllConversations(): Int = 0

        override suspend fun deleteAllCallLogs(): Int {
            eraseAllHistoryCalls++
            return 0
        }

        override suspend fun deleteCallLogsOlderThan(cutoffMs: Long): Int = 0

        override suspend fun updateConversationSnooze(id: Long, snoozedUntil: Long?) = Unit

        override suspend fun clearExpiredSnoozes(nowMs: Long): Int = 0

        override suspend fun clearExpiredSnoozeById(id: Long, nowMs: Long): Int = 0
    }
}
