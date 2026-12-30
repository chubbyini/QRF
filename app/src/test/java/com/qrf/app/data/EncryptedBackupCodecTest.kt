package com.qrf.app.data

import com.qrf.app.data.prefs.QrfSettings
import com.qrf.app.data.security.BackupPreferencesCodec
import com.qrf.app.data.security.BackupValidator
import com.qrf.app.data.security.EncryptedBackupCodec
import com.qrf.app.data.worker.SitrepSummary
import com.qrf.app.data.worker.computeSitrepInitialDelayMs
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.RepeatCallerConfig
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedBackupCodecTest {

    @Test
    fun `valid passphrase round-trips snapshot and wrong passphrase or corrupt bytes fail cleanly`() {
        val cipher = EncryptedBackupCodec.export(
            "sqlite-bytes".toByteArray(),
            """{"mode":"ALL"}""",
            "secret-pass".toCharArray()
        )
        val ok = EncryptedBackupCodec.importAndValidate(cipher, "secret-pass".toCharArray())
        assertTrue(ok.isSuccess)
        assertEquals("sqlite-bytes", String(ok.getOrThrow().dbBytes))
        assertEquals("""{"mode":"ALL"}""", ok.getOrThrow().prefsJson)

        val wrongPass = EncryptedBackupCodec.importAndValidate(cipher, "wrong".toCharArray())
        assertTrue(wrongPass.isFailure)

        val corrupted = cipher.copyOf().also {
            it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte()
        }
        assertTrue(EncryptedBackupCodec.importAndValidate(corrupted, "secret-pass".toCharArray()).isFailure)
    }

    @Test
    fun `corrupt magic header, tampered metadata, and truncated payload fail cleanly`() {
        val cipher = EncryptedBackupCodec.export(
            byteArrayOf(1, 2, 3, 4),
            """{"focusMode":"ALL"}""",
            "strong-passphrase".toCharArray()
        )

        val badMagic = cipher.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        assertTrue(EncryptedBackupCodec.importAndValidate(badMagic, "strong-passphrase".toCharArray()).isFailure)

        // Flip a byte inside the iterations header field (covered by GCM AAD).
        val tamperedHeader = cipher.copyOf().also { it[10] = (it[10].toInt() xor 0x01).toByte() }
        assertTrue(EncryptedBackupCodec.importAndValidate(tamperedHeader, "strong-passphrase".toCharArray()).isFailure)

        val truncated = cipher.copyOfRange(0, 12)
        assertTrue(EncryptedBackupCodec.importAndValidate(truncated, "strong-passphrase".toCharArray()).isFailure)
        assertTrue(EncryptedBackupCodec.importAndValidate(ByteArray(0), "strong-passphrase".toCharArray()).isFailure)
    }

    @Test
    fun `empty or blank passphrase is rejected on export and import`() {
        val sampleBytes = "sqlite-bytes".toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedBackupCodec.export(sampleBytes, "{}", CharArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedBackupCodec.export(sampleBytes, "{}", "   ".toCharArray())
        }

        val cipher = EncryptedBackupCodec.export(sampleBytes, "{}", "valid-pass".toCharArray())
        assertTrue(EncryptedBackupCodec.importAndValidate(cipher, CharArray(0)).isFailure)
        assertTrue(EncryptedBackupCodec.importAndValidate(cipher, "   ".toCharArray()).isFailure)
    }

    @Test
    fun `export does not mutate caller passphrase and uses random salt and IV`() {
        val passphrase = "reusable-pass".toCharArray()
        val first = EncryptedBackupCodec.export("db".toByteArray(), "{}", passphrase)
        assertEquals("reusable-pass", String(passphrase))

        val second = EncryptedBackupCodec.export("db".toByteArray(), "{}", passphrase)
        assertEquals("reusable-pass", String(passphrase))
        assertFalse(first.contentEquals(second))

        assertArrayEquals("db".toByteArray(), EncryptedBackupCodec.importAndValidate(first, passphrase).getOrThrow().dbBytes)
        assertArrayEquals("db".toByteArray(), EncryptedBackupCodec.importAndValidate(second, passphrase).getOrThrow().dbBytes)
    }

    @Test
    fun `backup preferences codec round-trips full settings including special characters`() {
        val original = QrfSettings(
            focusMode = FocusMode.WORK_ONLY,
            callMode = CallMode.SILENCE_ALL,
            appLockEnabled = true,
            flagSecureEnabled = false,
            retentionDays = 90,
            dismissOriginalsGlobal = true,
            allowAllSavedContacts = true,
            rejectInsteadOfSilenceDefault = true,
            repeatCallerConfig = RepeatCallerConfig(enabled = true, thresholdCalls = 3, windowMinutes = 10),
            autoSmsConfig = AutoSmsConfig(
                enabled = true,
                template = "In a \"meeting\"\\busy\nText me — urgent!",
                cooldownMinutes = 45
            ),
            sitrepTime = "07:30",
            pinHash = "v1\$120000\$abc+123/=\$xyz==",
            edgePanelEnabled = true,
            edgePanelOnRight = false,
            edgePanelVerticalFraction = 0.72f,
            whatsappCallScreeningEnabled = true,
            whatsappCallDeclineByDefault = true,
            whatsappCallAutoReplyEnabled = true,
            backgroundKeepAliveEnabled = false,
            defaultCountryCode = "+44",
            lastBackupExportAtMs = 1_700_000_123_456L,
            lastBackupReminderAtMs = 1_700_000_654_321L
        )

        val json = BackupPreferencesCodec.encode(original)
        val decoded = BackupPreferencesCodec.decode(json)

        assertTrue(decoded.isSuccess)
        assertEquals(original, decoded.getOrThrow())
        assertTrue(BackupPreferencesCodec.decode("not-json").isFailure)
        assertTrue(BackupPreferencesCodec.decode("""{"focusMode":"BOGUS"}""").isFailure)
        assertTrue(BackupPreferencesCodec.decode("""{"sitrepTime":"25:99"}""").isFailure)
    }

    @Test
    fun `backup preferences codec decodes legacy v1 json without whatsapp call or keep-alive fields using v1_1_1 defaults`() {
        val legacyV1Json = """{"version":1,"focusMode":"WORK_ONLY","callMode":"ALLOW_LIST_ONLY","appLockEnabled":false,"flagSecureEnabled":true,"retentionDays":30,"dismissOriginalsGlobal":false,"allowAllSavedContacts":false,"rejectInsteadOfSilenceDefault":false,"repeatCallerEnabled":true,"repeatCallerThreshold":5,"repeatCallerWindowMinutes":15,"autoSmsEnabled":false,"autoSmsTemplate":"Busy","autoSmsCooldownMinutes":30,"sitrepTime":"20:00","pinHash":null,"edgePanelEnabled":false,"edgePanelOnRight":true,"edgePanelVerticalFraction":0.35}"""

        val decoded = BackupPreferencesCodec.decode(legacyV1Json)
        assertTrue(decoded.isSuccess)
        val settings = decoded.getOrThrow()
        assertEquals(FocusMode.WORK_ONLY, settings.focusMode)
        assertTrue(settings.whatsappCallScreeningEnabled)
        assertFalse(settings.whatsappCallDeclineByDefault)
        assertFalse(settings.whatsappCallAutoReplyEnabled)
        assertTrue(settings.backgroundKeepAliveEnabled)
        assertEquals("", settings.defaultCountryCode)
        assertEquals(0L, settings.lastBackupExportAtMs)
        assertEquals(0L, settings.lastBackupReminderAtMs)
    }

    @Test
    fun `backup preferences codec rejects negative, non-numeric, and null backup timestamps safely`() {
        val invalidPayloads = listOf(
            """{"lastBackupExportAtMs":-1}""",
            """{"lastBackupReminderAtMs":-42}""",
            """{"lastBackupExportAtMs":"not-a-number"}""",
            """{"lastBackupReminderAtMs":"1700000000000"}""",
            """{"lastBackupExportAtMs":null}""",
            """{"lastBackupReminderAtMs":null}"""
        )
        for (payload in invalidPayloads) {
            assertTrue("Expected failure for $payload", BackupPreferencesCodec.decode(payload).isFailure)
        }
    }

    @Test
    fun `sqlite header validator accepts SQLite 3 magic and rejects arbitrary bytes`() {
        val validHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII) + ByteArray(84)
        assertTrue(BackupValidator.hasSqliteMagic(validHeader))
        assertFalse(BackupValidator.hasSqliteMagic("sqlite-bytes".toByteArray(Charsets.US_ASCII)))
        assertFalse(BackupValidator.hasSqliteMagic(ByteArray(0)))
    }

    @Test
    fun `sitrep summary formats counts cleanly and computes next daily delay`() {
        val empty = SitrepSummary(
            generatedAtMs = 1_000L,
            unreadUrgent = 0,
            unreadWork = 0,
            unreadNoise = 0,
            unreadDefault = 0,
            deletedLast24h = 0,
            screenedCallsLast24h = 0
        )
        assertEquals(0, empty.totalUnread)
        assertEquals("0 unread · 0 Deleted Messages · 0 Screened Calls", empty.formatNotificationText())

        val populated = SitrepSummary(
            generatedAtMs = 2_000L,
            unreadUrgent = 2,
            unreadWork = 5,
            unreadNoise = 1,
            unreadDefault = 3,
            deletedLast24h = 1,
            screenedCallsLast24h = 1
        )
        assertEquals(11, populated.totalUnread)
        assertEquals(
            "11 unread (2 Urgent, 5 Work, 1 Noise, 3 General) · 1 Deleted Message · 1 Screened Call",
            populated.formatNotificationText()
        )

        val before = LocalDateTime.of(2026, 12, 24, 18, 0)
        assertEquals(2 * 60 * 60 * 1_000L, computeSitrepInitialDelayMs("20:00", before))

        val after = LocalDateTime.of(2026, 12, 24, 21, 0)
        assertEquals(23 * 60 * 60 * 1_000L, computeSitrepInitialDelayMs("20:00", after))
    }
}
