package com.qrf.app.data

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
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import com.qrf.app.domain.parser.NotificationInput
import com.qrf.app.domain.parser.StyleMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MessageRepositoryTest {

    private lateinit var persistence: FakeMessagePersistence
    private lateinit var preferences: QrfPreferences
    private lateinit var repository: MessageRepository
    private var currentTimeMs = 1_700_000_010_000L

    @Before
    fun setUp() {
        persistence = FakeMessagePersistence()
        preferences = QrfPreferences(
            store = InMemoryKeyValueStore(),
            cipher = IdentityCipher()
        )
        repository = MessageRepository(
            persistence = persistence,
            preferences = preferences,
            clockMs = { currentTimeMs }
        )
    }

    @Test
    fun `main and dual whatsapp create isolated accounts and conversations and extract otp`() = runTest {
        val mainOutcome = repository.ingestNotification(
            NotificationInput(
                packageName = "com.whatsapp",
                profileId = 0,
                postTime = 1_700_000_000_100L,
                isGroupSummary = false,
                title = "Bank",
                text = "Your verification code is 482910. Do not share.",
                conversationTitle = null,
                messages = emptyList(),
                extras = mapOf("threadKey" to "bank")
            )
        )
        val dualOutcome = repository.ingestNotification(
            NotificationInput(
                packageName = "com.whatsapp",
                profileId = 95,
                postTime = 1_700_000_000_200L,
                isGroupSummary = false,
                title = "Bank",
                text = "Hello from dual",
                conversationTitle = null,
                messages = emptyList(),
                extras = mapOf("threadKey" to "bank")
            )
        )

        assertFalse(mainOutcome.skipped)
        assertFalse(dualOutcome.skipped)
        assertEquals(1, mainOutcome.insertedCount)
        assertEquals(1, dualOutcome.insertedCount)
        assertNotEquals(mainOutcome.sourceAccountId, dualOutcome.sourceAccountId)
        assertEquals(2, persistence.conversations.size)
        assertEquals("WA", persistence.sourceAccounts.first { it.profileId == 0 }.badge)
        assertEquals("WA Dual", persistence.sourceAccounts.first { it.profileId == 95 }.badge)
        assertEquals("482910", persistence.messages.first { it.text.contains("482910") }.detectedOtp)
    }

    @Test
    fun `duplicate notification is ignored for counts and vip alerts but retains thread keys and cancel decision`() = runTest {
        persistence.rules += TriageRuleEntity(
            id = 1L,
            lane = Lane.URGENT,
            matchType = MatchType.KEYWORD,
            pattern = "outage",
            isVip = true,
            enabled = true,
            priority = 10
        )
        preferences.dismissOriginalsGlobal = true
        val input = NotificationInput(
            packageName = "com.Slack",
            profileId = 0,
            postTime = 1_700_000_005_000L,
            isGroupSummary = false,
            title = "Ada",
            text = "Prod outage right now",
            conversationTitle = "Ops",
            messages = emptyList(),
            extras = mapOf("threadKey" to "ops")
        )

        val first = repository.ingestNotification(input)
        val duplicate = repository.ingestNotification(input)

        assertEquals(1, first.insertedCount)
        assertTrue(first.postQrfVipAlert)
        assertTrue(first.cancelOriginalOsNotification)

        assertEquals(0, duplicate.insertedCount)
        assertEquals(1, duplicate.duplicateCount)
        assertFalse(duplicate.postQrfVipAlert)
        assertEquals(setOf("ops"), duplicate.threadKeys)
        assertTrue(duplicate.cancelOriginalOsNotification)
        assertEquals(1, persistence.conversations.single().unreadCount)
    }

    @Test
    fun `group summary and disabled source account are skipped without cancelling or inserting`() = runTest {
        val summaryOutcome = repository.ingestNotification(
            NotificationInput(
                packageName = "com.whatsapp",
                profileId = 0,
                postTime = 1_000L,
                isGroupSummary = true,
                title = "3 messages",
                text = "3 new messages",
                conversationTitle = null,
                messages = emptyList(),
                extras = emptyMap()
            )
        )
        assertTrue(summaryOutcome.skipped)
        assertFalse(summaryOutcome.cancelOriginalOsNotification)
        assertTrue(persistence.sourceAccounts.isEmpty())

        persistence.sourceAccounts += SourceAccountEntity(
            id = 10L,
            packageName = "com.example.muted",
            profileId = 0,
            label = "Muted",
            badge = "Muted",
            captureEnabled = false
        )
        preferences.dismissOriginalsGlobal = true
        val disabledOutcome = repository.ingestNotification(
            NotificationInput(
                packageName = "com.example.muted",
                profileId = 0,
                postTime = 2_000L,
                isGroupSummary = false,
                title = "Promo",
                text = "Sale today",
                conversationTitle = null,
                messages = emptyList(),
                extras = emptyMap()
            )
        )
        assertTrue(disabledOutcome.skipped)
        assertEquals(10L, disabledOutcome.sourceAccountId)
        assertFalse(disabledOutcome.cancelOriginalOsNotification)
        assertTrue(persistence.messages.isEmpty())
    }

    @Test
    fun `urgent keyword inside work conversation fires vip without re-filing thread and mixed batch stays visible`() = runTest {
        persistence.rules += listOf(
            TriageRuleEntity(1L, Lane.WORK, MatchType.APP_SOURCE, "com.Slack", isVip = false, enabled = true, priority = 1),
            TriageRuleEntity(2L, Lane.URGENT, MatchType.KEYWORD, "failed", isVip = true, enabled = true, priority = 10)
        )
        preferences.focusMode = FocusMode.URGENT_ONLY
        preferences.appLockEnabled = true

        val outcome = repository.ingestNotification(
            NotificationInput(
                packageName = "com.Slack",
                profileId = 0,
                postTime = 1_700_000_008_000L,
                isGroupSummary = false,
                title = "Ops",
                text = null,
                conversationTitle = "Ops",
                messages = listOf(
                    StyleMessage("Ada", "Morning standup", 1_700_000_006_000L),
                    StyleMessage("Ben", "Deploy failed on prod", 1_700_000_007_000L)
                ),
                extras = mapOf("threadKey" to "ops")
            )
        )

        assertEquals(2, outcome.insertedCount)
        assertTrue(outcome.postQrfVipAlert)
        assertTrue(outcome.redactLockscreen)
        assertFalse(outcome.cancelOriginalOsNotification)
        assertEquals(Lane.WORK, persistence.conversations.single().lane)
        assertEquals(Lane.WORK, persistence.messages[0].messageLane)
        assertEquals(Lane.URGENT, persistence.messages[1].messageLane)
    }

    @Test
    fun `searchMessages routes blank, punctuation-only, and sanitized fts queries accurately`() = runTest {
        repository.searchMessages("   ", sourceAccountId = 2L, lane = Lane.WORK, deletedOnly = true).first()
        assertEquals(1, persistence.filteredCalls)
        assertEquals(0, persistence.ftsQueries.size)

        val punctuationResult = repository.searchMessages(" *-\" ", deletedOnly = false).first()
        assertTrue(punctuationResult.isEmpty())
        assertEquals(1, persistence.filteredCalls)
        assertEquals(0, persistence.ftsQueries.size)

        repository.searchMessages("OTP: 482\"", sourceAccountId = null, lane = Lane.URGENT, deletedOnly = false).first()
        assertEquals(listOf("\"OTP\" \"482\""), persistence.ftsQueries)
    }

    @Test
    fun `pruneOlderThan deletes both messages and call logs in one transaction`() = runTest {
        persistence.deletedMessagesReturn = 3
        persistence.deletedCallLogsReturn = 2

        val total = repository.pruneOlderThan(cutoffMs = 500_000L)

        assertEquals(5, total)
        assertEquals(listOf(500_000L), persistence.prunedMessageCutoffs)
        assertEquals(listOf(500_000L), persistence.prunedCallLogCutoffs)
        assertEquals(1, persistence.transactionCount)
    }

    @Test
    fun `clearExpiredSnoozes delegates to persistence`() = runTest {
        persistence.clearedSnoozesReturn = 4
        assertEquals(4, repository.clearExpiredSnoozes(nowMs = 999L))
        assertEquals(listOf(999L), persistence.clearedSnoozeTimes)
    }

    @Test
    fun `whatsapp deletion placeholder marks deletedAt without erasing text or inserting placeholder`() = runTest {
        val original = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_000_000L,
            isGroupSummary = false,
            title = "Ada",
            text = "Meet at 5",
            conversationTitle = null,
            messages = emptyList(),
            extras = mapOf("threadKey" to "ada")
        )
        val firstOutcome = repository.ingestNotification(original)
        assertEquals(1, firstOutcome.insertedCount)

        currentTimeMs = 1_700_000_020_000L
        val deletionPlaceholder = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_005_000L,
            isGroupSummary = false,
            title = "Ada",
            text = "This message was deleted",
            conversationTitle = null,
            messages = emptyList(),
            extras = mapOf("threadKey" to "ada")
        )
        val deletionOutcome = repository.ingestNotification(deletionPlaceholder)

        assertFalse(preferences.settings.value.dismissOriginalsGlobal)
        assertFalse(deletionOutcome.skipped)
        assertFalse(deletionOutcome.cancelOriginalOsNotification)
        assertEquals(0, deletionOutcome.insertedCount)
        assertEquals(1, deletionOutcome.deletedCount)
        assertEquals(1, persistence.messages.size)
        val saved = persistence.messages.single()
        assertEquals("Meet at 5", saved.text)
        assertEquals(1_700_000_020_000L, saved.deletedAt)
        assertEquals(1, persistence.conversations.single().unreadCount)
    }

    @Test
    fun `reposted deletion placeholder is idempotent and does not cascade onto older messages`() = runTest {
        val firstMsg = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_001_000L,
            isGroupSummary = false,
            title = "Ada",
            text = "First",
            conversationTitle = null,
            messages = emptyList(),
            extras = mapOf("threadKey" to "ada")
        )
        val secondMsg = firstMsg.copy(
            postTime = 1_700_000_002_000L,
            text = "Second"
        )
        assertEquals(1, repository.ingestNotification(firstMsg).insertedCount)
        assertEquals(1, repository.ingestNotification(secondMsg).insertedCount)

        currentTimeMs = 1_700_000_020_000L
        val placeholder = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_005_000L,
            isGroupSummary = false,
            title = "Ada",
            text = "This message was deleted",
            conversationTitle = null,
            messages = emptyList(),
            extras = mapOf("threadKey" to "ada")
        )
        val firstDeletion = repository.ingestNotification(placeholder)
        assertEquals(1, firstDeletion.deletedCount)

        currentTimeMs = 1_700_000_025_000L
        val repostedDeletion = repository.ingestNotification(placeholder)
        assertEquals(0, repostedDeletion.deletedCount)
        assertEquals(0, repostedDeletion.insertedCount)
        assertFalse(repostedDeletion.cancelOriginalOsNotification)

        val lingeringInBundle = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_006_000L,
            isGroupSummary = false,
            title = "Ada",
            text = null,
            conversationTitle = null,
            messages = listOf(
                StyleMessage("Ada", "First", 1_700_000_001_000L),
                StyleMessage("Ada", "This message was deleted", 1_700_000_005_000L),
                StyleMessage("Ada", "Third", 1_700_000_006_000L)
            ),
            extras = mapOf("threadKey" to "ada")
        )
        val bundleOutcome = repository.ingestNotification(lingeringInBundle)
        assertEquals(0, bundleOutcome.deletedCount)
        assertEquals(1, bundleOutcome.insertedCount)

        val first = persistence.messages.first { it.text == "First" }
        val second = persistence.messages.first { it.text == "Second" }
        val third = persistence.messages.first { it.text == "Third" }
        assertEquals(null, first.deletedAt)
        assertEquals(1_700_000_020_000L, second.deletedAt)
        assertEquals(null, third.deletedAt)
    }

    @Test
    fun `reposted MessagingStyle bundle dropping captured message marks deletedAt and inserts new message`() = runTest {
        val initialBundle = NotificationInput(
            packageName = "com.Slack",
            profileId = 0,
            postTime = 1_700_000_002_000L,
            isGroupSummary = false,
            title = "Ops",
            text = null,
            conversationTitle = "Ops",
            messages = listOf(
                StyleMessage("Ada", "First update", 1_700_000_001_000L),
                StyleMessage("Ada", "Delete me soon", 1_700_000_002_000L)
            ),
            extras = mapOf("threadKey" to "ops")
        )
        assertEquals(2, repository.ingestNotification(initialBundle).insertedCount)

        currentTimeMs = 1_700_000_030_000L
        val retractedBundle = initialBundle.copy(
            postTime = 1_700_000_003_000L,
            messages = listOf(
                StyleMessage("Ada", "First update", 1_700_000_001_000L),
                StyleMessage("Ben", "Followup", 1_700_000_003_000L)
            )
        )
        val outcome = repository.ingestNotification(retractedBundle)

        assertEquals(1, outcome.insertedCount)
        assertEquals(1, outcome.deletedCount)
        assertEquals(3, persistence.messages.size)
        val kept = persistence.messages.first { it.text == "First update" }
        val retracted = persistence.messages.first { it.text == "Delete me soon" }
        val followup = persistence.messages.first { it.text == "Followup" }
        assertEquals(null, kept.deletedAt)
        assertEquals(1_700_000_030_000L, retracted.deletedAt)
        assertEquals("Delete me soon", retracted.text)
        assertEquals(null, followup.deletedAt)
    }

    @Test
    fun `clearExpiredSnoozeForConversation clears only targeted conversation atomically`() = runTest {
        persistence.conversations += ConversationEntity(
            id = 1L,
            sourceAccountId = 1L,
            threadKey = "t1",
            title = "One",
            lane = Lane.WORK,
            lastMessageAt = 1_000L,
            snoozedUntil = 2_000L
        )
        persistence.conversations += ConversationEntity(
            id = 2L,
            sourceAccountId = 1L,
            threadKey = "t2",
            title = "Two",
            lane = Lane.URGENT,
            lastMessageAt = 1_000L,
            snoozedUntil = 2_000L
        )

        assertTrue(repository.clearExpiredSnoozeForConversation(1L, 2_000L))
        assertFalse(repository.clearExpiredSnoozeForConversation(1L, 2_000L))
        assertEquals(null, persistence.conversations.first { it.id == 1L }.snoozedUntil)
        assertEquals(2_000L, persistence.conversations.first { it.id == 2L }.snoozedUntil)
        assertTrue(repository.clearExpiredSnoozeForConversation(2L, 2_000L))
    }

    @Test
    fun `onDataChanged fires on markRead, laneOverride, disableWithWipe, and eraseAllHistory`() = runTest {
        var changes = 0
        val notifyingRepo = MessageRepository(
            persistence = persistence,
            preferences = preferences,
            clockMs = { currentTimeMs },
            onDataChanged = { changes++ }
        )
        val account = SourceAccountEntity(1L, "com.whatsapp", 0, "WhatsApp", "WA")
        persistence.sourceAccounts += account
        persistence.conversations += ConversationEntity(
            id = 1L,
            sourceAccountId = 1L,
            threadKey = "t1",
            title = "Ops",
            lane = Lane.URGENT,
            lastMessageAt = 1_000L,
            unreadCount = 2
        )

        notifyingRepo.markConversationRead(1L)
        assertEquals(1, changes)

        notifyingRepo.setConversationLaneOverride(1L, Lane.WORK, true)
        assertEquals(2, changes)

        notifyingRepo.setSourceAccountCapture(account, enabled = false, wipeHistory = true)
        assertEquals(3, changes)

        notifyingRepo.eraseAllHistory()
        assertEquals(4, changes)
    }

    @Test
    fun `createQuickThreadRule creates SENDER_OR_TITLE rule, overrides lane atomically, and skips duplicates`() = runTest {
        var changes = 0
        val notifyingRepo = MessageRepository(
            persistence = persistence,
            preferences = preferences,
            clockMs = { currentTimeMs },
            onDataChanged = { changes++ }
        )
        val account = SourceAccountEntity(1L, "com.whatsapp", 0, "WhatsApp", "WA")
        persistence.sourceAccounts += account
        persistence.conversations += ConversationEntity(
            id = 7L,
            sourceAccountId = 1L,
            threadKey = "ada",
            title = "Ada Lovelace",
            lane = Lane.DEFAULT,
            laneOverridden = false,
            lastMessageAt = 1_000L
        )

        val txBefore = persistence.transactionCount
        val created = notifyingRepo.createQuickThreadRule(
            conversationId = 7L,
            lane = Lane.WORK,
            isVip = false
        )

        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, created)
        assertEquals(txBefore + 1, persistence.transactionCount)
        assertEquals(1, changes)
        val conv = persistence.conversations.single { it.id == 7L }
        assertEquals(Lane.WORK, conv.lane)
        assertTrue(conv.laneOverridden)
        assertEquals(1, persistence.rules.size)
        val rule = persistence.rules.single()
        assertEquals(MatchType.SENDER_OR_TITLE, rule.matchType)
        assertEquals("Ada Lovelace", rule.pattern)
        assertEquals(Lane.WORK, rule.lane)
        assertFalse(rule.isVip)
        assertTrue(rule.enabled)

        // Calling again with same lane/isVip skips duplicate rule creation.
        val duplicateCall = notifyingRepo.createQuickThreadRule(
            conversationId = 7L,
            lane = Lane.WORK,
            isVip = false
        )
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, duplicateCall)
        assertEquals(1, persistence.rules.size)

        // Upgrading WORK -> URGENT + isVip disables the earlier WORK rule so only the latest rule remains enabled.
        val vipCreated = notifyingRepo.createQuickThreadRule(
            conversationId = 7L,
            lane = Lane.URGENT,
            isVip = true
        )
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, vipCreated)
        assertEquals(2, persistence.rules.size)
        assertFalse(persistence.rules.first().enabled)
        val vipRule = persistence.rules.last()
        assertEquals(Lane.URGENT, vipRule.lane)
        assertTrue(vipRule.isVip)
        assertTrue(vipRule.enabled)
        assertEquals("Ada Lovelace", vipRule.pattern)
        assertEquals(Lane.URGENT, persistence.conversations.single { it.id == 7L }.lane)
        assertTrue(persistence.conversations.single { it.id == 7L }.laneOverridden)

        preferences.focusMode = FocusMode.SILENT
        val vipIngest = notifyingRepo.ingestNotification(
            NotificationInput(
                packageName = "com.whatsapp",
                profileId = 0,
                postTime = 2_000L,
                isGroupSummary = false,
                title = "Ada Lovelace",
                text = "Call me back",
                conversationTitle = null,
                messages = emptyList(),
                extras = mapOf("threadKey" to "ada")
            )
        )
        assertTrue(vipIngest.postQrfVipAlert)

        // Downgrading URGENT + isVip -> NOISE disables the VIP rule and leaves only NOISE enabled.
        val downgraded = notifyingRepo.createQuickThreadRule(
            conversationId = 7L,
            lane = Lane.NOISE,
            isVip = false
        )
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, downgraded)
        val enabledRules = persistence.rules.filter { it.enabled }
        assertEquals(1, enabledRules.size)
        assertEquals(Lane.NOISE, enabledRules.single().lane)
        assertFalse(enabledRules.single().isVip)
        assertEquals(Lane.NOISE, persistence.conversations.single { it.id == 7L }.lane)

        // Missing conversation returns NOT_FOUND without creating rules.
        assertEquals(
            com.qrf.app.data.repo.QuickThreadRuleOutcome.NOT_FOUND,
            notifyingRepo.createQuickThreadRule(999L, Lane.NOISE, isVip = false)
        )
        assertEquals(3, persistence.rules.size)
    }

    @Test
    fun `createQuickThreadRule handles blank titles, case-whitespace duplicates, and disabled rules`() = runTest {
        val account = SourceAccountEntity(1L, "com.whatsapp", 0, "WhatsApp", "WA")
        persistence.sourceAccounts += account
        persistence.conversations += ConversationEntity(
            id = 10L,
            sourceAccountId = 1L,
            threadKey = "blank",
            title = "   ",
            lane = Lane.DEFAULT,
            laneOverridden = false,
            lastMessageAt = 1_000L
        )
        persistence.conversations += ConversationEntity(
            id = 11L,
            sourceAccountId = 1L,
            threadKey = "case-ws",
            title = "  grace hopper  ",
            lane = Lane.DEFAULT,
            laneOverridden = false,
            lastMessageAt = 1_000L
        )

        // Blank title with isVip = true does not lie or override lane to URGENT.
        val blankVip = repository.createQuickThreadRule(10L, Lane.URGENT, isVip = true)
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.LANE_ONLY_BLANK_TITLE, blankVip)
        assertEquals(0, persistence.rules.size)
        assertEquals(Lane.DEFAULT, persistence.conversations.single { it.id == 10L }.lane)
        assertFalse(persistence.conversations.single { it.id == 10L }.laneOverridden)

        // Blank title with !isVip applies lane override only and creates no rule.
        val blankWork = repository.createQuickThreadRule(10L, Lane.WORK, isVip = false)
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.LANE_ONLY_BLANK_TITLE, blankWork)
        assertEquals(0, persistence.rules.size)
        assertEquals(Lane.WORK, persistence.conversations.single { it.id == 10L }.lane)
        assertTrue(persistence.conversations.single { it.id == 10L }.laneOverridden)

        // Disabled matching rule does not block creation of a new enabled rule.
        persistence.rules += TriageRuleEntity(
            id = 1L,
            lane = Lane.WORK,
            matchType = MatchType.SENDER_OR_TITLE,
            pattern = "Grace Hopper",
            isVip = false,
            enabled = false,
            priority = 10
        )
        val createdAfterDisabled = repository.createQuickThreadRule(11L, Lane.WORK, isVip = false)
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, createdAfterDisabled)
        assertEquals(2, persistence.rules.size)
        assertTrue(persistence.rules.last().enabled)
        assertEquals("grace hopper", persistence.rules.last().pattern)

        // Case/whitespace-insensitive duplicate detection skips inserting another rule.
        persistence.conversations[1] = persistence.conversations[1].copy(title = "GRACE HOPPER")
        val duplicateCase = repository.createQuickThreadRule(11L, Lane.WORK, isVip = false)
        assertEquals(com.qrf.app.data.repo.QuickThreadRuleOutcome.RULE_APPLIED, duplicateCase)
        assertEquals(2, persistence.rules.size)
    }

    @Test
    fun `mute this app via setSourceAccountCapture by id disables capture while preserving history`() = runTest {
        var changes = 0
        val notifyingRepo = MessageRepository(
            persistence = persistence,
            preferences = preferences,
            clockMs = { currentTimeMs },
            onDataChanged = { changes++ }
        )
        val initial = notifyingRepo.ingestNotification(
            NotificationInput(
                packageName = "com.Slack",
                profileId = 0,
                postTime = 1_700_000_000_000L,
                isGroupSummary = false,
                title = "Ops",
                text = "Keep this message in history",
                conversationTitle = "Ops",
                messages = emptyList(),
                extras = mapOf("threadKey" to "ops")
            )
        )
        assertEquals(1, initial.insertedCount)
        val accountId = initial.sourceAccountId!!

        val muted = notifyingRepo.setSourceAccountCapture(
            sourceAccountId = accountId,
            enabled = false,
            wipeHistory = false
        )

        assertTrue(muted)
        assertEquals(1, changes)
        assertFalse(persistence.sourceAccounts.single { it.id == accountId }.captureEnabled)
        assertEquals(1, persistence.conversations.size)
        assertEquals(1, persistence.messages.size)

        val afterMute = notifyingRepo.ingestNotification(
            NotificationInput(
                packageName = "com.Slack",
                profileId = 0,
                postTime = 1_700_000_005_000L,
                isGroupSummary = false,
                title = "Ops",
                text = "Should be ignored",
                conversationTitle = "Ops",
                messages = emptyList(),
                extras = mapOf("threadKey" to "ops")
            )
        )
        assertTrue(afterMute.skipped)
        assertEquals(0, afterMute.insertedCount)
        assertEquals(1, persistence.messages.size)

        assertFalse(notifyingRepo.setSourceAccountCapture(sourceAccountId = 999L, enabled = false, wipeHistory = false))
    }

    @Test
    fun `bundle shrinkage marks oldest deleted message and clearActiveBundle prevents false deletion after swipe`() = runTest {
        val sbnKey = "0|com.whatsapp|1|chat@s.whatsapp.net|100"
        val firstBundle = NotificationInput(
            packageName = "com.whatsapp",
            profileId = 0,
            postTime = 1_700_000_001_000L,
            isGroupSummary = false,
            title = "Project",
            text = null,
            conversationTitle = "Project",
            messages = listOf(
                StyleMessage("Ada", "Oldest secret", 1_700_000_000_000L),
                StyleMessage("Ben", "Kept message", 1_700_000_001_000L)
            ),
            extras = mapOf("sbnTag" to "chat@s.whatsapp.net", "key" to sbnKey)
        )
        val firstOutcome = repository.ingestNotification(firstBundle)
        assertEquals(2, firstOutcome.insertedCount)

        // Reposted bundle drops the oldest message while keeping the newer one
        val shrunkBundle = firstBundle.copy(
            postTime = 1_700_000_002_000L,
            messages = listOf(StyleMessage("Ben", "Kept message", 1_700_000_001_000L))
        )
        val secondOutcome = repository.ingestNotification(shrunkBundle)
        assertEquals(1, secondOutcome.deletedCount)
        assertTrue(persistence.messages.first { it.text == "Oldest secret" }.deletedAt != null)
        assertEquals(null, persistence.messages.first { it.text == "Kept message" }.deletedAt)

        // Now user swipes/reads notification -> clearActiveBundle clears tracked bundle
        repository.clearActiveBundle(sbnKey)

        // Later a new single-message bundle arrives for another message; Kept message must NOT be marked deleted
        val laterBundle = firstBundle.copy(
            postTime = 1_700_000_005_000L,
            messages = listOf(StyleMessage("Ada", "Fresh message", 1_700_000_005_000L))
        )
        val thirdOutcome = repository.ingestNotification(laterBundle)
        assertEquals(0, thirdOutcome.deletedCount)
        assertEquals(null, persistence.messages.first { it.text == "Kept message" }.deletedAt)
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

    private class FakeMessagePersistence : MessagePersistence {
        var nextAccountId = 1L
        var nextConversationId = 1L
        var nextMessageId = 1L
        var transactionCount = 0
        var filteredCalls = 0
        var deletedMessagesReturn = 0
        var deletedCallLogsReturn = 0
        var clearedSnoozesReturn = 0

        val sourceAccounts = mutableListOf<SourceAccountEntity>()
        val conversations = mutableListOf<ConversationEntity>()
        val messages = mutableListOf<MessageEntity>()
        val rules = mutableListOf<TriageRuleEntity>()
        val ftsQueries = mutableListOf<String>()
        val prunedMessageCutoffs = mutableListOf<Long>()
        val prunedCallLogCutoffs = mutableListOf<Long>()
        val clearedSnoozeTimes = mutableListOf<Long>()

        override suspend fun <T> inTransaction(block: suspend () -> T): T {
            transactionCount++
            return block()
        }

        override suspend fun getSourceAccount(packageName: String, profileId: Int): SourceAccountEntity? =
            sourceAccounts.firstOrNull { it.packageName == packageName && it.profileId == profileId }

        override suspend fun getSourceAccountById(id: Long): SourceAccountEntity? =
            sourceAccounts.firstOrNull { it.id == id }

        override suspend fun upsertSourceAccountAndGet(
            packageName: String,
            profileId: Int,
            label: String,
            badge: String
        ): SourceAccountEntity {
            getSourceAccount(packageName, profileId)?.let { return it }
            return SourceAccountEntity(
                id = nextAccountId++,
                packageName = packageName,
                profileId = profileId,
                label = label,
                badge = badge
            ).also { sourceAccounts += it }
        }

        override suspend fun updateSourceAccount(entity: SourceAccountEntity) {
            val index = sourceAccounts.indexOfFirst { it.id == entity.id }
            if (index >= 0) sourceAccounts[index] = entity
        }

        override fun observeSourceAccounts(): Flow<List<SourceAccountEntity>> =
            flowOf(sourceAccounts.toList())

        override suspend fun getEnabledTriageRules(): List<TriageRuleEntity> =
            rules.filter { it.enabled }

        override fun observeTriageRules(): Flow<List<TriageRuleEntity>> =
            flowOf(rules.toList())

        override suspend fun insertTriageRule(entity: TriageRuleEntity): Long {
            val stored = entity.copy(id = if (entity.id == 0L) (rules.maxOfOrNull { it.id } ?: 0L) + 1L else entity.id)
            rules += stored
            return stored.id
        }

        override suspend fun updateTriageRule(entity: TriageRuleEntity) {
            val index = rules.indexOfFirst { it.id == entity.id }
            if (index >= 0) rules[index] = entity
        }

        override suspend fun deleteTriageRule(id: Long) {
            rules.removeAll { it.id == id }
        }

        override suspend fun getConversation(sourceAccountId: Long, threadKey: String): ConversationEntity? =
            conversations.firstOrNull { it.sourceAccountId == sourceAccountId && it.threadKey == threadKey }

        override suspend fun upsertConversationAndReturnId(
            sourceAccountId: Long,
            threadKey: String,
            title: String,
            lane: Lane,
            lastMessageAt: Long
        ): Long {
            getConversation(sourceAccountId, threadKey)?.let { return it.id }
            val created = ConversationEntity(
                id = nextConversationId++,
                sourceAccountId = sourceAccountId,
                threadKey = threadKey,
                title = title,
                lane = lane,
                lastMessageAt = lastMessageAt
            )
            conversations += created
            return created.id
        }

        override suspend fun getConversationById(id: Long): ConversationEntity? =
            conversations.firstOrNull { it.id == id }

        override fun observeConversations(): Flow<List<ConversationSummary>> =
            flowOf(emptyList())

        override fun observeConversationSummary(id: Long): Flow<ConversationSummary?> =
            flowOf(null)

        override fun observeMessages(conversationId: Long): Flow<List<MessageEntity>> =
            flowOf(messages.filter { it.conversationId == conversationId })

        override fun observeDeletedWithThread(): Flow<List<MessageWithThread>> =
            flowOf(emptyList())

        override suspend fun getRecentActiveMessages(conversationId: Long, limit: Int): List<MessageEntity> =
            messages
                .filter { it.conversationId == conversationId && it.deletedAt == null }
                .sortedWith(compareByDescending<MessageEntity> { it.sentAt }.thenByDescending { it.id })
                .take(limit)

        override suspend fun markMessagesDeleted(fingerprints: List<String>, deletedAt: Long): Int {
            if (fingerprints.isEmpty()) return 0
            val targetSet = fingerprints.toSet()
            var updated = 0
            for (i in messages.indices) {
                val msg = messages[i]
                if (msg.fingerprint in targetSet && msg.deletedAt == null) {
                    messages[i] = msg.copy(deletedAt = deletedAt)
                    updated++
                }
            }
            return updated
        }

        override suspend fun insertMessageIgnore(entity: MessageEntity): Long {
            if (messages.any { it.fingerprint == entity.fingerprint }) return -1L
            val stored = entity.copy(id = nextMessageId++)
            messages += stored
            return stored.id
        }

        override suspend fun updateConversationAfterMessage(
            id: Long,
            title: String,
            lane: Lane,
            lastMessageAt: Long,
            incrementUnread: Int
        ) {
            val index = conversations.indexOfFirst { it.id == id }
            if (index >= 0) {
                val existing = conversations[index]
                conversations[index] = existing.copy(
                    title = title,
                    lane = lane,
                    lastMessageAt = lastMessageAt,
                    unreadCount = existing.unreadCount + incrementUnread
                )
            }
        }

        override suspend fun updateConversationPinned(id: Long, pinned: Boolean) {
            val index = conversations.indexOfFirst { it.id == id }
            if (index >= 0) conversations[index] = conversations[index].copy(pinned = pinned)
        }

        override suspend fun updateConversationLane(id: Long, lane: Lane, laneOverridden: Boolean) {
            val index = conversations.indexOfFirst { it.id == id }
            if (index >= 0) {
                conversations[index] = conversations[index].copy(lane = lane, laneOverridden = laneOverridden)
            }
        }

        override suspend fun clearConversationUnread(id: Long) {
            val index = conversations.indexOfFirst { it.id == id }
            if (index >= 0) conversations[index] = conversations[index].copy(unreadCount = 0)
        }

        override fun observeSearchFts(
            matchQuery: String,
            sourceAccountId: Long?,
            lane: Lane?,
            deletedOnly: Boolean
        ): Flow<List<MessageWithThread>> {
            ftsQueries += matchQuery
            return flowOf(emptyList())
        }

        override fun observeFiltered(
            sourceAccountId: Long?,
            lane: Lane?,
            deletedOnly: Boolean
        ): Flow<List<MessageWithThread>> {
            filteredCalls++
            return flowOf(emptyList())
        }

        override suspend fun getOldestMessageSentAtMs(): Long? =
            messages.minOfOrNull { it.sentAt }

        override suspend fun deleteMessagesOlderThan(cutoffMs: Long): Int {
            prunedMessageCutoffs += cutoffMs
            return deletedMessagesReturn
        }

        override suspend fun deleteMessagesBySourceAccount(sourceAccountId: Long): Int {
            val convIds = conversations.filter { it.sourceAccountId == sourceAccountId }.map { it.id }.toSet()
            val before = messages.size
            messages.removeAll { it.conversationId in convIds }
            return before - messages.size
        }

        override suspend fun deleteConversationsBySourceAccount(sourceAccountId: Long): Int {
            val before = conversations.size
            conversations.removeAll { it.sourceAccountId == sourceAccountId }
            return before - conversations.size
        }

        override suspend fun deleteAllMessages(): Int {
            val count = messages.size
            messages.clear()
            return count
        }

        override suspend fun deleteAllConversations(): Int {
            val count = conversations.size
            conversations.clear()
            return count
        }

        override suspend fun deleteAllCallLogs(): Int = 0

        override suspend fun deleteCallLogsOlderThan(cutoffMs: Long): Int {
            prunedCallLogCutoffs += cutoffMs
            return deletedCallLogsReturn
        }

        override suspend fun updateConversationSnooze(id: Long, snoozedUntil: Long?) {
            val index = conversations.indexOfFirst { it.id == id }
            if (index >= 0) {
                conversations[index] = conversations[index].copy(snoozedUntil = snoozedUntil)
            }
        }

        override suspend fun clearExpiredSnoozes(nowMs: Long): Int {
            clearedSnoozeTimes += nowMs
            return clearedSnoozesReturn
        }

        override suspend fun clearExpiredSnoozeById(id: Long, nowMs: Long): Int {
            val index = conversations.indexOfFirst { it.id == id }
            if (index < 0) return 0
            val snoozed = conversations[index].snoozedUntil ?: return 0
            if (snoozed > nowMs) return 0
            conversations[index] = conversations[index].copy(snoozedUntil = null)
            return 1
        }
    }
}
