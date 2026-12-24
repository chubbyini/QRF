package com.qrf.app.domain

import com.qrf.app.domain.calls.CountryCodeResolver
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CountryCodeResolverTest {

    @Test
    fun `domain CountryCodeResolver has zero android imports`() {
        val file = File("src/main/java/com/qrf/app/domain/calls/CountryCodeResolver.kt")
        assertTrue("Missing ${file.path}", file.exists())
        assertFalse(
            "CountryCodeResolver.kt must not import android.*",
            file.readText().contains("import android.")
        )
    }

    @Test
    fun `normalizeOverrideInput accepts blank as empty, normalizes valid codes, and rejects invalid input`() {
        assertEquals("", CountryCodeResolver.normalizeOverrideInput(""))
        assertEquals("", CountryCodeResolver.normalizeOverrideInput("   "))

        assertEquals("+1", CountryCodeResolver.normalizeOverrideInput("+1"))
        assertEquals("+44", CountryCodeResolver.normalizeOverrideInput(" +44 "))
        assertEquals("+234", CountryCodeResolver.normalizeOverrideInput("+234"))
        assertEquals("+234", CountryCodeResolver.normalizeOverrideInput("+2-3 4"))
        assertEquals("+971", CountryCodeResolver.normalizeOverrideInput("+ 971"))

        assertNull(CountryCodeResolver.normalizeOverrideInput("234"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("+"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("+0"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("+01"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("+1234"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("+44a"))
        assertNull(CountryCodeResolver.normalizeOverrideInput("NG"))
    }

    @Test
    fun `resolveDialCode prioritizes valid manual override, then sim, network, locale, and falls back to +234`() {
        // Manual override wins over SIM, network, and locale
        assertEquals(
            "+44",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = " +4-4 ",
                simCountryIso = "ng",
                networkCountryIso = "us",
                localeCountryIso = "de"
            )
        )

        // Blank or invalid manual override falls through to SIM ISO
        assertEquals(
            "+233",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = "   ",
                simCountryIso = "gh",
                networkCountryIso = "us",
                localeCountryIso = "gb"
            )
        )
        assertEquals(
            "+254",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = "invalid",
                simCountryIso = "KE",
                networkCountryIso = "us",
                localeCountryIso = "gb"
            )
        )

        // Missing/unknown SIM falls through to network ISO
        assertEquals(
            "+1",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = null,
                simCountryIso = "",
                networkCountryIso = "us",
                localeCountryIso = "gb"
            )
        )
        assertEquals(
            "+27",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = "",
                simCountryIso = "ZZ",
                networkCountryIso = "za",
                localeCountryIso = "gb"
            )
        )

        // Missing SIM & network falls through to locale ISO
        assertEquals(
            "+49",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = "",
                simCountryIso = null,
                networkCountryIso = " ",
                localeCountryIso = "de"
            )
        )

        // All missing or unknown falls back to +234
        assertEquals(
            "+234",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = null,
                simCountryIso = null,
                networkCountryIso = null,
                localeCountryIso = null
            )
        )
        assertEquals(
            "+234",
            CountryCodeResolver.resolveDialCode(
                configuredOverride = "",
                simCountryIso = "XX",
                networkCountryIso = "YY",
                localeCountryIso = "ZZ"
            )
        )
    }

    @Test
    fun `maps required ISO-2 country codes case-insensitively`() {
        val expected = mapOf(
            "ng" to "+234",
            "GH" to "+233",
            "ke" to "+254",
            "Za" to "+27",
            "gb" to "+44",
            "US" to "+1",
            "ca" to "+1",
            "DE" to "+49",
            "fr" to "+33",
            "IN" to "+91",
            "ae" to "+971",
            "AU" to "+61",
            "br" to "+55"
        )
        for ((iso, dialCode) in expected) {
            assertEquals(
                "Expected $iso to resolve to $dialCode",
                dialCode,
                CountryCodeResolver.resolveDialCode(null, iso, null, null)
            )
        }
    }
}
