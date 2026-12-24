package com.qrf.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.qrf.app.data.db.CallEntryEntity
import com.qrf.app.data.db.CallLogEntity
import com.qrf.app.data.db.ConversationEntity
import com.qrf.app.data.db.MessageEntity
import com.qrf.app.data.db.QrfDatabase
import com.qrf.app.data.db.SourceAccountEntity
import com.qrf.app.data.db.TriageRuleEntity
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.security.KeystoreKeyManager
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallListType
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.Lane
import com.qrf.app.domain.model.MatchType
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QrfDatabaseTest {

    private lateinit var context: Context
    private lateinit var database: QrfDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, QrfDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun mainAndDualWhatsAppAccountsIsolateConversationsForSameThreadKey() = runTest {
        val sourceAccountDao = database.sourceAccountDao()
        val conversationDao = database.conversationDao()

        val mainWaId = sourceAccountDao.insertIgnore(
            SourceAccountEntity(
                packageName = "com.whatsapp",
                profileId = 0,
                label = "WhatsApp",
                badge = "WA"
            )
        )
        val dualWaId = sourceAccountDao.insertIgnore(
            SourceAccountEntity(
                packageName = "com.whatsapp",
                profileId = 95,
                label = "WhatsApp Dual",
                badge = "WA Dual"
            )
        )
        assertTrue(mainWaId > 0L)
        assertTrue(dualWaId > 0L)
        assertNotEquals(mainWaId, dualWaId)

        val mainConvId = conversationDao.upsertAndReturnId(
            sourceAccountId = mainWaId,
            threadKey = "ada",
            title = "Ada",
            lane = Lane.WORK,
            lastMessageAt = 1_000L
        )
        val dualConvId = conversationDao.upsertAndReturnId(
            sourceAccountId = dualWaId,
            threadKey = "ada",
            title = "Ada",
            lane = Lane.DEFAULT,
            lastMessageAt = 2_000L
        )

        assertNotEquals(mainConvId, dualConvId)
        assertEquals(
            mainConvId,
            conversationDao.upsertAndReturnId(
                sourceAccountId = mainWaId,
                threadKey = "ada",
                title = "Ada Updated",
                lane = Lane.NOISE,
                lastMessageAt = 3_000L
            )
        )
        assertEquals(
            Lane.WORK,
            conversationDao.getByAccountAndThread(mainWaId, "ada")?.lane
        )
        assertEquals(
            Lane.DEFAULT,
            conversationDao.getByAccountAndThread(dualWaId, "ada")?.lane
        )
    }

    @Test
    fun duplicateMessageFingerprintIsIgnoredWithoutSecondRow() = runTest {
        val sourceAccountId = database.sourceAccountDao().insertIgnore(
            SourceAccountEntity(
                packageName = "com.whatsapp",
                profileId = 0,
                label = "WhatsApp",
                badge = "WA"
            )
        )
        val conversationId = database.conversationDao().insertIgnore(
            ConversationEntity(
                sourceAccountId = sourceAccountId,
                threadKey = "ada",
                title = "Ada",
                lastMessageAt = 1_000L
            )
        )
        val messageDao = database.messageDao()
        val message = MessageEntity(
            conversationId = conversationId,
            sender = "Ada",
            text = "Meet at 5pm",
            sentAt = 1_000L,
            capturedAt = 1_001L,
            fingerprint = "fp_same_message",
            messageLane = Lane.WORK
        )

        val firstRowId = messageDao.insertIgnore(message)
        val secondRowId = messageDao.insertIgnore(message)

        assertTrue(firstRowId > 0L)
        assertEquals(-1L, secondRowId)
        assertEquals(1, messageDao.getByConversation(conversationId).size)
    }

    @Test
    fun fts4TableMatchesInsertedMessageTextAndSupportsCallAndRuleTables() = runTest {
        val sourceAccountId = database.sourceAccountDao().insertIgnore(
            SourceAccountEntity(
                packageName = "com.Slack",
                profileId = 0,
                label = "Slack",
                badge = "Slack"
            )
        )
        val conversationId = database.conversationDao().upsertAndReturnId(
            sourceAccountId = sourceAccountId,
            threadKey = "ops",
            title = "Ops",
            lane = Lane.WORK,
            lastMessageAt = 5_000L
        )
        database.messageDao().insertIgnore(
            MessageEntity(
                conversationId = conversationId,
                sender = "Ada",
                text = "Deployment pipeline green",
                sentAt = 5_000L,
                capturedAt = 5_001L,
                fingerprint = "fp_ops_1",
                messageLane = Lane.WORK
            )
        )

        val hits = database.messageDao().searchFts("\"pipeline\"")
        assertEquals(1, hits.size)
        assertEquals("Deployment pipeline green", hits.single().text)

        val ruleId = database.triageRuleDao().insert(
            TriageRuleEntity(
                lane = Lane.URGENT,
                matchType = MatchType.KEYWORD,
                pattern = "failed",
                isVip = true,
                enabled = true,
                priority = 10
            )
        )
        assertTrue(ruleId > 0L)
        assertEquals(1, database.triageRuleDao().getEnabled().size)

        val entry1 = database.callDao().insertEntryIgnore(
            CallEntryEntity(
                normalizedNumber = "+2348012345678",
                displayName = "Mom",
                listType = CallListType.ALLOW,
                createdAt = 1_000L
            )
        )
        val entryDup = database.callDao().insertEntryIgnore(
            CallEntryEntity(
                normalizedNumber = "+2348012345678",
                displayName = "Mom",
                listType = CallListType.ALLOW,
                createdAt = 2_000L
            )
        )
        assertTrue(entry1 > 0L)
        assertEquals(-1L, entryDup)

        database.callDao().insertLog(
            CallLogEntity(
                normalizedNumber = "+2348012345678",
                rawNumber = "08012345678",
                contactName = "Mom",
                calledAt = 10_000L,
                callMode = CallMode.ALLOW_LIST_ONLY,
                decision = CallDecision.ALLOWED_ALLOWLIST,
                autoSmsSent = false
            )
        )
        assertEquals(
            1,
            database.callDao().getRecentCallsForNumber("+2348012345678", sinceMs = 5_000L).size
        )
    }

    @Test
    fun encryptedDatabaseOpensWithKeystorePassphraseEncryptsFileAndSupportsFts4() = runTest {
        val dbName = "qrf_test_encrypted.db"
        context.deleteDatabase(dbName)
        val keyManager = KeystoreKeyManager(context)
        val passphrase = keyManager.getOrCreateDbPassphrase()
        val encryptedDb = QrfDatabase.openEncrypted(context, passphrase, dbName)
        try {
            val accountId = encryptedDb.sourceAccountDao().insertIgnore(
                SourceAccountEntity(
                    packageName = "com.whatsapp.w4b",
                    profileId = 0,
                    label = "WhatsApp Business",
                    badge = "WA Biz"
                )
            )
            assertTrue(accountId > 0L)
            assertEquals("WA Biz", encryptedDb.sourceAccountDao().getById(accountId)?.badge)

            val convId = encryptedDb.conversationDao().upsertAndReturnId(
                sourceAccountId = accountId,
                threadKey = "ops",
                title = "Ops",
                lane = Lane.WORK,
                lastMessageAt = 10_000L
            )
            encryptedDb.messageDao().insertIgnore(
                MessageEntity(
                    conversationId = convId,
                    sender = "Ada",
                    text = "Classified launch checklist",
                    sentAt = 10_000L,
                    capturedAt = 10_001L,
                    fingerprint = "fp_encrypted_fts_1",
                    messageLane = Lane.WORK
                )
            )
            val hits = encryptedDb.messageDao().searchFts("\"classified\"")
            assertEquals(1, hits.size)
            assertEquals("Classified launch checklist", hits.single().text)

            val dbFile = context.getDatabasePath(dbName)
            assertTrue(dbFile.exists())
            val header = dbFile.inputStream().use { input ->
                ByteArray(16).also { buf ->
                    assertEquals(16, input.read(buf))
                }
            }
            val sqlitePlainHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
            assertFalse(
                "SQLCipher database header must not be plaintext SQLite",
                header.contentEquals(sqlitePlainHeader)
            )
        } finally {
            encryptedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun keystoreManagerRoundTripsEmptyStringAndRejectsTruncatedPayload() {
        val keyManager = KeystoreKeyManager(context)
        val encryptedEmpty = keyManager.encryptString("")
        assertEquals("", keyManager.decryptString(encryptedEmpty))

        val encryptedText = keyManager.encryptString("qrf-secret")
        assertEquals("qrf-secret", keyManager.decryptString(encryptedText))

        assertThrows(IllegalArgumentException::class.java) {
            keyManager.decrypt(ByteArray(0))
        }
        val truncated = ByteArray(1 + 12 + 15).apply { this[0] = 12 }
        assertThrows(IllegalArgumentException::class.java) {
            keyManager.decrypt(truncated)
        }
    }

    @Test
    fun preferencesRoundTripIncludingEmptyAutoSmsTemplateAndStateFlow() {
        context.getSharedPreferences(QrfPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val keyManager = KeystoreKeyManager(context)
        val prefs = QrfPreferences(context, keyManager)
        prefs.focusMode = FocusMode.WORK_ONLY
        prefs.autoSmsConfig = AutoSmsConfig(enabled = true, template = "", cooldownMinutes = 20)
        assertEquals(FocusMode.WORK_ONLY, prefs.settings.value.focusMode)
        assertEquals("", prefs.settings.value.autoSmsConfig.template)

        val reloaded = QrfPreferences(context, keyManager)
        assertEquals(FocusMode.WORK_ONLY, reloaded.focusMode)
        assertEquals(AutoSmsConfig(enabled = true, template = "", cooldownMinutes = 20), reloaded.autoSmsConfig)
        assertThrows(IllegalArgumentException::class.java) { reloaded.sitrepTime = "99:99" }
    }
}
