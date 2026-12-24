package com.qrf.app.domain

import com.qrf.app.domain.calls.CallScreener
import com.qrf.app.domain.calls.PhoneNormalizer
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallDecision
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.RepeatCallerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CallScreenerTest {

    @Test
    fun `4th call within 15 minutes is silenced and 5th call breaks through`() {
        val prior3 = listOf(100_000L, 200_000L, 300_000L)
        val fourth = CallScreener.evaluate(
            "+2348012345678",
            400_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            prior3,
            null,
            RepeatCallerConfig(true, 5, 15),
            AutoSmsConfig(false, "", 30)
        )
        assertEquals(CallDecision.SILENCED, fourth.decision)

        val prior4 = prior3 + 400_000L
        val fifth = CallScreener.evaluate(
            "08012345678",
            500_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            prior4,
            null,
            RepeatCallerConfig(true, 5, 15),
            AutoSmsConfig(false, "", 30)
        )
        assertEquals(CallDecision.ALLOWED_REPEAT, fifth.decision)
        assertFalse(fifth.shouldSendAutoSms)
    }

    @Test
    fun `blocked caller never breaks through on 5th call and never triggers Auto-SMS`() {
        val prior4 = listOf(100_000L, 200_000L, 300_000L, 400_000L)
        val blocked = mapOf("+2348099999999" to true) // rejectInsteadOfSilence = true
        val res = CallScreener.evaluate(
            "+2348099999999",
            500_000L,
            CallMode.BLOCK_LIST,
            emptySet(),
            blocked,
            false,
            false,
            prior4,
            null,
            RepeatCallerConfig(true, 5, 15),
            AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.REJECTED, res.decision)
        assertFalse(res.shouldSendAutoSms)
    }

    @Test
    fun `blocked caller is also blocked in ALLOW_LIST_ONLY and SILENCE_ALL and wins over allow list`() {
        val prior4 = listOf(100_000L, 200_000L, 300_000L, 400_000L)
        val allow = setOf("+2348099999999")
        val blockedSilent = mapOf("08099999999" to false)

        val inAllowListMode = CallScreener.evaluate(
            "+2348099999999",
            500_000L,
            CallMode.ALLOW_LIST_ONLY,
            allow,
            blockedSilent,
            isSavedContact = true,
            allowAllSavedContacts = true,
            recentNonBlockedCallTimestampsMs = prior4,
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(true, 5, 15),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.SILENCED, inAllowListMode.decision)
        assertFalse(inAllowListMode.shouldSendAutoSms)

        val inSilenceAllMode = CallScreener.evaluate(
            "+2348099999999",
            500_000L,
            CallMode.SILENCE_ALL,
            allow,
            blockedSilent,
            isSavedContact = true,
            allowAllSavedContacts = true,
            recentNonBlockedCallTimestampsMs = prior4,
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(true, 5, 15),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.SILENCED, inSilenceAllMode.decision)
        assertFalse(inSilenceAllMode.shouldSendAutoSms)
    }

    @Test
    fun `auto-sms respects 30-minute cooldown and skips private or shortcode numbers`() {
        val eligible = CallScreener.evaluate(
            "+2348012345678",
            2_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            lastAutoSmsSentAtMs = null,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "In a meeting", 30)
        )
        assertTrue(eligible.shouldSendAutoSms)

        val cooledDown = CallScreener.evaluate(
            "+2348012345678",
            2_500_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            lastAutoSmsSentAtMs = 2_000_000L,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "In a meeting", 30)
        )
        assertFalse(cooledDown.shouldSendAutoSms)

        val afterCooldown = CallScreener.evaluate(
            "+2348012345678",
            3_800_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            lastAutoSmsSentAtMs = 2_000_000L,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "In a meeting", 30)
        )
        assertTrue(afterCooldown.shouldSendAutoSms)

        val shortcode = CallScreener.evaluate(
            "321",
            2_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            null,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "In a meeting", 30)
        )
        assertFalse(shortcode.shouldSendAutoSms)

        val privateCall = CallScreener.evaluate(
            "Private",
            2_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            null,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "In a meeting", 30)
        )
        assertEquals(CallDecision.SILENCED, privateCall.decision)
        assertFalse(privateCall.shouldSendAutoSms)

        val blankTemplate = CallScreener.evaluate(
            "+2348012345678",
            2_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            emptyList(),
            null,
            RepeatCallerConfig(),
            AutoSmsConfig(true, "   ", 30)
        )
        assertFalse(blankTemplate.shouldSendAutoSms)
    }

    @Test
    fun `repeat caller ignores calls outside window, future skew, shortcodes, and disabled config`() {
        val now = 2_000_000L
        val windowMs = 15 * 60_000L
        val staleAndRecent = listOf(
            now - windowMs - 1L, // expired
            now - windowMs,      // exact boundary (counts)
            now - 200_000L,
            now - 100_000L,
            now + 50_000L        // future skew (ignored)
        )
        val silenced = CallScreener.evaluate(
            "+2348012345678",
            now,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            staleAndRecent,
            null,
            RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15),
            AutoSmsConfig(false, "", 30)
        )
        assertEquals(CallDecision.SILENCED, silenced.decision)

        val disabled = CallScreener.evaluate(
            "+2348012345678",
            now,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            listOf(now - 40_000L, now - 30_000L, now - 20_000L, now - 10_000L),
            null,
            RepeatCallerConfig(enabled = false, thresholdCalls = 5, windowMinutes = 15),
            AutoSmsConfig(false, "", 30)
        )
        assertEquals(CallDecision.SILENCED, disabled.decision)

        val shortcodeRepeat = CallScreener.evaluate(
            "321",
            now,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            listOf(now - 40_000L, now - 30_000L, now - 20_000L, now - 10_000L),
            null,
            RepeatCallerConfig(enabled = true, thresholdCalls = 5, windowMinutes = 15),
            AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.SILENCED, shortcodeRepeat.decision)
        assertFalse(shortcodeRepeat.shouldSendAutoSms)

        val customThreshold = CallScreener.evaluate(
            "+2348012345678",
            now,
            CallMode.ALLOW_LIST_ONLY,
            emptySet(),
            emptyMap(),
            false,
            false,
            listOf(now - 60_000L, now - 30_000L),
            null,
            RepeatCallerConfig(enabled = true, thresholdCalls = 3, windowMinutes = 5),
            AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.ALLOWED_REPEAT, customThreshold.decision)
        assertFalse(customThreshold.shouldSendAutoSms)
    }

    @Test
    fun `ALLOW_LIST_ONLY matches formatted allow entries and saved contacts only when enabled`() {
        val allow = setOf("0801 234 5678")
        val listed = CallScreener.evaluate(
            "+234-801-234-5678",
            1_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            allow,
            emptyMap(),
            isSavedContact = false,
            allowAllSavedContacts = false,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, listed.decision)
        assertFalse(listed.shouldSendAutoSms)

        val savedDenied = CallScreener.evaluate(
            "+2348022223333",
            1_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            allow,
            emptyMap(),
            isSavedContact = true,
            allowAllSavedContacts = false,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.SILENCED, savedDenied.decision)
        assertTrue(savedDenied.shouldSendAutoSms)

        val savedAllowed = CallScreener.evaluate(
            "+2348022223333",
            1_000_000L,
            CallMode.ALLOW_LIST_ONLY,
            allow,
            emptyMap(),
            isSavedContact = true,
            allowAllSavedContacts = true,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, savedAllowed.decision)
        assertFalse(savedAllowed.shouldSendAutoSms)
    }

    @Test
    fun `SILENCE_ALL screens allow-listed and saved contacts until repeat breakthrough`() {
        val allow = setOf("+2348012345678")
        val first = CallScreener.evaluate(
            "+2348012345678",
            500_000L,
            CallMode.SILENCE_ALL,
            allow,
            emptyMap(),
            isSavedContact = true,
            allowAllSavedContacts = true,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(true, 5, 15),
            autoSmsConfig = AutoSmsConfig(true, "Deep focus", 30)
        )
        assertEquals(CallDecision.SILENCED, first.decision)
        assertTrue(first.shouldSendAutoSms)

        val fifth = CallScreener.evaluate(
            "08012345678",
            500_000L,
            CallMode.SILENCE_ALL,
            allow,
            emptyMap(),
            isSavedContact = true,
            allowAllSavedContacts = true,
            recentNonBlockedCallTimestampsMs = listOf(100_000L, 200_000L, 300_000L, 400_000L),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(true, 5, 15),
            autoSmsConfig = AutoSmsConfig(true, "Deep focus", 30)
        )
        assertEquals(CallDecision.ALLOWED_REPEAT, fifth.decision)
        assertFalse(fifth.shouldSendAutoSms)
    }

    @Test
    fun `BLOCK_LIST allows non-blocked callers and honors global reject default`() {
        val allowed = CallScreener.evaluate(
            "+2348055556666",
            500_000L,
            CallMode.BLOCK_LIST,
            emptySet(),
            mapOf("+2348099999999" to false),
            isSavedContact = false,
            allowAllSavedContacts = false,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30)
        )
        assertEquals(CallDecision.ALLOWED_ALLOWLIST, allowed.decision)
        assertFalse(allowed.shouldSendAutoSms)

        val rejectedByDefault = CallScreener.evaluate(
            "+2348099999999",
            500_000L,
            CallMode.BLOCK_LIST,
            emptySet(),
            mapOf("+2348099999999" to false),
            isSavedContact = false,
            allowAllSavedContacts = false,
            recentNonBlockedCallTimestampsMs = emptyList(),
            lastAutoSmsSentAtMs = null,
            repeatConfig = RepeatCallerConfig(),
            autoSmsConfig = AutoSmsConfig(true, "Busy", 30),
            defaultRejectInsteadOfSilence = true
        )
        assertEquals(CallDecision.REJECTED, rejectedByDefault.decision)
        assertFalse(rejectedByDefault.shouldSendAutoSms)
    }

    @Test
    fun `PhoneNormalizer normalizes local, international, and formatted numbers identically`() {
        assertEquals("+2348012345678", PhoneNormalizer.normalize("08012345678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("+2348012345678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("+234 801-234-5678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("(0801) 234 5678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("+234 (0) 801 234 5678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("002348012345678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("2348012345678"))
        assertEquals("+2348012345678", PhoneNormalizer.normalize("tel:+2348012345678"))
        assertEquals("+447700900123", PhoneNormalizer.normalize("07700 900123", defaultCountryCode = "+44"))
        assertEquals("+14155550199", PhoneNormalizer.normalize("+1 (415) 555-0199"))

        assertNull(PhoneNormalizer.normalize(null))
        assertNull(PhoneNormalizer.normalize("   "))
        assertNull(PhoneNormalizer.normalize("321"))
        assertNull(PhoneNormalizer.normalize("Private"))
        assertNull(PhoneNormalizer.normalize("Unknown"))
        assertNull(PhoneNormalizer.normalize("Withheld"))
        assertNull(PhoneNormalizer.normalize("GTBank"))
        assertNull(PhoneNormalizer.normalize("*123#"))
        assertNull(PhoneNormalizer.normalize("-2"))
    }

    @Test
    fun `PhoneNormalizer detects shortcodes, private, unknown, and alphanumeric senders`() {
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate(null))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate(""))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("   "))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("321"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("911"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("123456"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("Private"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("UNKNOWN"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("Withheld"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("Anonymous"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("No Caller ID"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("-1"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("-2"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("MTN"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("*312#"))
        assertTrue(PhoneNormalizer.isShortcodeOrPrivate("tel:321"))

        assertFalse(PhoneNormalizer.isShortcodeOrPrivate("+2348012345678"))
        assertFalse(PhoneNormalizer.isShortcodeOrPrivate("0801 234 5678"))
        assertFalse(PhoneNormalizer.isShortcodeOrPrivate("tel:+2348012345678"))
    }

    @Test
    fun `domain calls package has zero android imports`() {
        val callsDir = File("src/main/java/com/qrf/app/domain/calls")
        assertTrue("domain/calls directory should exist", callsDir.exists())
        val offenders = callsDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readLines().any { line -> line.trimStart().startsWith("import android.") }
            }
            .map { it.path }
            .toList()
        assertTrue("domain/calls files must not import android.*: $offenders", offenders.isEmpty())
    }
}
