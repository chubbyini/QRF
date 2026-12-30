package com.qrf.app.data

import com.qrf.app.data.prefs.KeyValueStore
import com.qrf.app.data.prefs.PreferenceCipher
import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.security.AesGcmEnvelope
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.RepeatCallerConfig
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystoreEnvelopeAndPrefsTest {

    private class CountingCipher : PreferenceCipher {
        var encryptCalls = 0
        var decryptCalls = 0

        override fun encryptString(value: String): String {
            encryptCalls++
            return "enc:" + Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
        }

        override fun decryptString(encoded: String): String {
            decryptCalls++
            require(encoded.startsWith("enc:")) { "Corrupt test ciphertext" }
            return Base64.getDecoder().decode(encoded.removePrefix("enc:")).toString(Charsets.UTF_8)
        }
    }

    private class InMemoryKeyValueStore : KeyValueStore {
        val data = mutableMapOf<String, String>()

        override fun getString(key: String): String? = data[key]

        override fun writeAll(updates: Map<String, String?>) {
            for ((key, value) in updates) {
                if (value == null) data.remove(key) else data[key] = value
            }
        }
    }

    @Test
    fun aesGcmEnvelopeRoundTripsEmptyAndNonEmptyPayloads() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        for (plaintext in listOf(ByteArray(0), "hello-qrf".toByteArray(Charsets.UTF_8))) {
            val encCipher = Cipher.getInstance("AES/GCM/NoPadding")
            encCipher.init(Cipher.ENCRYPT_MODE, key)
            val packed = AesGcmEnvelope.pack(encCipher.iv, encCipher.doFinal(plaintext))

            val (iv, ciphertext) = AesGcmEnvelope.unpack(packed)
            val decCipher = Cipher.getInstance("AES/GCM/NoPadding")
            decCipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            assertArrayEquals(plaintext, decCipher.doFinal(ciphertext))
        }
    }

    @Test
    fun aesGcmEnvelopeRejectsEmptyInvalidIvAndTruncatedPayloads() {
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.unpack(ByteArray(0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.unpack(byteArrayOf(11) + ByteArray(30))
        }
        // 1 byte ivLen + 12 byte iv + 15 byte tag (1 byte short of 16-byte GCM tag)
        val oneByteShort = ByteArray(1 + 12 + 15).apply {
            this[0] = 12
            SecureRandom().nextBytes(copyOfRange(1, size))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AesGcmEnvelope.unpack(oneByteShort)
        }
    }

    @Test
    fun preferencesServeFromMemoryWithoutRedecryptingOnReadsOrWrites() {
        val store = InMemoryKeyValueStore()
        val cipher = CountingCipher()
        val prefs = QrfPreferences(store, cipher)

        assertEquals(0, cipher.decryptCalls)

        prefs.focusMode = FocusMode.URGENT_ONLY
        prefs.callMode = CallMode.SILENCE_ALL
        prefs.appLockEnabled = true
        prefs.flagSecureEnabled = false
        prefs.retentionDays = 14
        prefs.repeatCallerConfig = RepeatCallerConfig(enabled = false, thresholdCalls = 3, windowMinutes = 10)
        prefs.autoSmsConfig = AutoSmsConfig(enabled = true, template = "", cooldownMinutes = 45)
        prefs.sitrepTime = "08:30"
        prefs.pinHash = "hash123"
        prefs.edgePanelEnabled = true
        prefs.edgePanelOnRight = false
        prefs.edgePanelVerticalFraction = 1.5f

        assertEquals(0, cipher.decryptCalls)
        assertEquals(16, cipher.encryptCalls)

        // Reading getters and StateFlow performs zero decrypt calls.
        assertEquals(FocusMode.URGENT_ONLY, prefs.focusMode)
        assertEquals(CallMode.SILENCE_ALL, prefs.callMode)
        assertTrue(prefs.appLockEnabled)
        assertFalse(prefs.flagSecureEnabled)
        assertEquals(14, prefs.retentionDays)
        assertEquals(RepeatCallerConfig(false, 3, 10), prefs.repeatCallerConfig)
        assertEquals(AutoSmsConfig(true, "", 45), prefs.autoSmsConfig)
        assertEquals("08:30", prefs.sitrepTime)
        assertEquals("hash123", prefs.pinHash)
        assertTrue(prefs.edgePanelEnabled)
        assertFalse(prefs.edgePanelOnRight)
        assertEquals(1.0f, prefs.edgePanelVerticalFraction, 0.0001f)
        assertEquals(prefs.settings.value.autoSmsConfig.template, "")
        assertEquals(0, cipher.decryptCalls)

        // Reloading into a new QrfPreferences instance decrypts persisted keys once.
        val reloadedCipher = CountingCipher()
        val reloaded = QrfPreferences(store, reloadedCipher)
        assertEquals(16, reloadedCipher.decryptCalls)
        assertEquals(AutoSmsConfig(true, "", 45), reloaded.autoSmsConfig)
        assertEquals("hash123", reloaded.pinHash)

        // Subsequent setter writes only encrypt the changed field with zero extra decrypts.
        reloaded.focusMode = FocusMode.WORK_ONLY
        assertEquals(16, reloadedCipher.decryptCalls)
        assertEquals(1, reloadedCipher.encryptCalls)
        assertEquals(FocusMode.WORK_ONLY, reloaded.settings.value.focusMode)
    }

    @Test
    fun preferencesValidateRetentionRepeatCallerAutoSmsAndSitrepTime() {
        val prefs = QrfPreferences(InMemoryKeyValueStore(), CountingCipher())

        assertThrows(IllegalArgumentException::class.java) { prefs.retentionDays = 0 }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.repeatCallerConfig = RepeatCallerConfig(thresholdCalls = 0, windowMinutes = 15)
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.repeatCallerConfig = RepeatCallerConfig(thresholdCalls = 5, windowMinutes = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.autoSmsConfig = AutoSmsConfig(enabled = true, template = "Busy", cooldownMinutes = -1)
        }
        assertThrows(IllegalArgumentException::class.java) { prefs.sitrepTime = "25:00" }
        assertThrows(IllegalArgumentException::class.java) { prefs.sitrepTime = "8:30" }
    }

    @Test
    fun replaceSettingsAtomicallyOverwritesAllFieldsAndRejectsInvalidInput() {
        val store = InMemoryKeyValueStore()
        val cipher = CountingCipher()
        val prefs = QrfPreferences(store, cipher)
        prefs.pinHash = "old-hash"
        prefs.sitrepTime = "18:00"

        val next = com.qrf.app.data.prefs.QrfSettings(
            focusMode = FocusMode.SILENT,
            callMode = CallMode.BLOCK_LIST,
            appLockEnabled = true,
            flagSecureEnabled = false,
            retentionDays = 14,
            dismissOriginalsGlobal = true,
            allowAllSavedContacts = true,
            rejectInsteadOfSilenceDefault = true,
            repeatCallerConfig = RepeatCallerConfig(enabled = false, thresholdCalls = 4, windowMinutes = 20),
            autoSmsConfig = AutoSmsConfig(enabled = true, template = "Restored", cooldownMinutes = 15),
            sitrepTime = "06:45",
            pinHash = null,
            edgePanelEnabled = true,
            edgePanelOnRight = false,
            edgePanelVerticalFraction = 0.25f
        )

        prefs.replaceSettings(next)
        assertEquals(next, prefs.settings.value)
        assertEquals(null, prefs.pinHash)

        assertThrows(IllegalArgumentException::class.java) {
            prefs.replaceSettings(next.copy(sitrepTime = "99:00"))
        }
        assertEquals("06:45", prefs.sitrepTime)
    }

    @Test
    fun defaultCountryCodeValidatesNormalizesAndCachesInMemory() {
        val store = InMemoryKeyValueStore()
        val cipher = CountingCipher()
        val prefs = QrfPreferences(store, cipher)

        assertEquals("", prefs.defaultCountryCode)
        prefs.defaultCountryCode = " +4-4 "
        assertEquals("+44", prefs.defaultCountryCode)
        assertEquals("+44", prefs.settings.value.defaultCountryCode)
        assertEquals(0, cipher.decryptCalls)
        assertEquals(1, cipher.encryptCalls)

        prefs.defaultCountryCode = "   "
        assertEquals("", prefs.defaultCountryCode)

        assertThrows(IllegalArgumentException::class.java) {
            prefs.defaultCountryCode = "44"
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.defaultCountryCode = "+1234"
        }

        val reloadedCipher = CountingCipher()
        val reloaded = QrfPreferences(store, reloadedCipher)
        assertEquals("", reloaded.defaultCountryCode)
    }

    @Test
    fun `whatsappCallScreeningEnabled and backgroundKeepAliveEnabled default to true and persist explicit false`() {
        val store = InMemoryKeyValueStore()
        val cipher = CountingCipher()
        val prefs = QrfPreferences(store, cipher)

        assertTrue(prefs.whatsappCallScreeningEnabled)
        assertTrue(prefs.backgroundKeepAliveEnabled)
        assertTrue(prefs.settings.value.whatsappCallScreeningEnabled)
        assertTrue(prefs.settings.value.backgroundKeepAliveEnabled)

        prefs.whatsappCallScreeningEnabled = false
        prefs.backgroundKeepAliveEnabled = false

        assertFalse(prefs.whatsappCallScreeningEnabled)
        assertFalse(prefs.backgroundKeepAliveEnabled)

        val reloaded = QrfPreferences(store, CountingCipher())
        assertFalse(reloaded.whatsappCallScreeningEnabled)
        assertFalse(reloaded.backgroundKeepAliveEnabled)
    }
}
