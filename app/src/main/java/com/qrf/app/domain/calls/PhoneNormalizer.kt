package com.qrf.app.domain.calls

import java.util.Locale

/**
 * Pure-Kotlin phone number normalizer and shortcode/private detector.
 * Keeps `domain/calls` free of `android.*` dependencies for JVM unit testing.
 */
object PhoneNormalizer {
    private const val MIN_E164_DIGITS = 7
    private const val MAX_E164_DIGITS = 15

    private val PRIVATE_MARKERS = setOf(
        "private",
        "unknown",
        "withheld",
        "anonymous",
        "blocked",
        "restricted",
        "unavailable",
        "payphone",
        "hidden",
        "no caller id",
        "-1",
        "-2",
        "-3",
        "-4"
    )

    fun isShortcodeOrPrivate(raw: String?): Boolean {
        if (raw == null) return true
        val cleaned = stripTelScheme(raw)
        if (cleaned.isEmpty()) return true
        if (cleaned.lowercase(Locale.ROOT) in PRIVATE_MARKERS) return true

        var digitCount = 0
        for (i in cleaned.indices) {
            val ch = cleaned[i]
            when {
                ch in '0'..'9' -> digitCount++
                ch == '+' && i == 0 -> Unit
                ch.isWhitespace() || ch == '-' || ch == '(' || ch == ')' || ch == '.' -> Unit
                else -> return true
            }
        }
        return digitCount !in MIN_E164_DIGITS..MAX_E164_DIGITS
    }

    fun normalize(raw: String?, defaultCountryCode: String = "+234"): String? {
        if (raw == null) return null
        val cleaned = stripTelScheme(raw)
        if (isShortcodeOrPrivate(cleaned)) return null

        val countryDigits = defaultCountryCode.filter { it in '0'..'9' }
        val hasLeadingPlus = cleaned.startsWith('+')
        val hasExplicitTrunkZero = cleaned.contains("(0)")
        val rawDigits = cleaned.filter { it in '0'..'9' }

        val e164Digits = when {
            hasLeadingPlus -> {
                if (hasExplicitTrunkZero && countryDigits.isNotEmpty() && rawDigits.startsWith(countryDigits + "0")) {
                    countryDigits + rawDigits.substring(countryDigits.length + 1)
                } else {
                    rawDigits
                }
            }
            rawDigits.startsWith("00") && rawDigits.length > 2 -> rawDigits.substring(2)
            rawDigits.startsWith("0") && countryDigits.isNotEmpty() -> countryDigits + rawDigits.substring(1)
            countryDigits.isNotEmpty() &&
                rawDigits.startsWith(countryDigits) &&
                rawDigits.length > countryDigits.length + 6 -> rawDigits
            countryDigits.isNotEmpty() -> countryDigits + rawDigits
            else -> rawDigits
        }

        if (e164Digits.length !in MIN_E164_DIGITS..MAX_E164_DIGITS) return null
        return "+$e164Digits"
    }

    private fun stripTelScheme(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("tel:", ignoreCase = true)) {
            trimmed.substring(4).trim()
        } else {
            trimmed
        }
    }
}
