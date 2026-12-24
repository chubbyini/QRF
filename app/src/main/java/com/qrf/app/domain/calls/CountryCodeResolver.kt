package com.qrf.app.domain.calls

import java.util.Locale

/**
 * Pure-Kotlin country dial-code resolver.
 * Resolves manual overrides (`+<1..3 digits>`) or falls back through SIM ISO,
 * network ISO, locale ISO, and finally `+234`.
 */
object CountryCodeResolver {
    const val DEFAULT_DIAL_CODE = "+234"

    private val OVERRIDE_REGEX = Regex("^\\+[1-9]\\d{0,2}$")
    private val STRIP_OVERRIDE_CHARS = Regex("[\\s-]+")

    private val ISO_TO_DIAL_CODE: Map<String, String> = mapOf(
        "AE" to "+971",
        "AR" to "+54",
        "AT" to "+43",
        "AU" to "+61",
        "BD" to "+880",
        "BE" to "+32",
        "BR" to "+55",
        "CA" to "+1",
        "CH" to "+41",
        "CI" to "+225",
        "CL" to "+56",
        "CM" to "+237",
        "CN" to "+86",
        "CO" to "+57",
        "DE" to "+49",
        "DK" to "+45",
        "DZ" to "+213",
        "EG" to "+20",
        "ES" to "+34",
        "ET" to "+251",
        "FR" to "+33",
        "GB" to "+44",
        "GH" to "+233",
        "ID" to "+62",
        "IE" to "+353",
        "IL" to "+972",
        "IN" to "+91",
        "IT" to "+39",
        "JP" to "+81",
        "KE" to "+254",
        "KR" to "+82",
        "MA" to "+212",
        "MX" to "+52",
        "MY" to "+60",
        "NG" to "+234",
        "NL" to "+31",
        "NO" to "+47",
        "NZ" to "+64",
        "PH" to "+63",
        "PK" to "+92",
        "PL" to "+48",
        "PT" to "+351",
        "RU" to "+7",
        "RW" to "+250",
        "SA" to "+966",
        "SE" to "+46",
        "SG" to "+65",
        "SN" to "+221",
        "TH" to "+66",
        "TN" to "+216",
        "TR" to "+90",
        "TZ" to "+255",
        "UA" to "+380",
        "UG" to "+256",
        "US" to "+1",
        "VN" to "+84",
        "ZA" to "+27"
    )

    /**
     * Normalizes a user-entered country dial-code override:
     * - blank -> `""` (auto-detect)
     * - `+<1..3 digits>` (ignoring whitespace/dashes) -> normalized string
     * - anything else -> `null` (invalid)
     */
    fun normalizeOverrideInput(raw: String): String? {
        if (raw.isBlank()) return ""
        val compacted = raw.replace(STRIP_OVERRIDE_CHARS, "")
        return if (OVERRIDE_REGEX.matches(compacted)) compacted else null
    }

    fun dialCodeForIso(iso: String?): String? {
        val code = iso?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: return null
        return ISO_TO_DIAL_CODE[code]
    }

    fun resolveDialCode(
        configuredOverride: String?,
        simCountryIso: String?,
        networkCountryIso: String?,
        localeCountryIso: String?
    ): String {
        val normalizedOverride = configuredOverride?.let(::normalizeOverrideInput)
        if (!normalizedOverride.isNullOrEmpty()) {
            return normalizedOverride
        }
        return dialCodeForIso(simCountryIso)
            ?: dialCodeForIso(networkCountryIso)
            ?: dialCodeForIso(localeCountryIso)
            ?: DEFAULT_DIAL_CODE
    }
}
