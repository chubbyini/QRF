package com.qrf.app.domain.triage

import java.util.Locale

/**
 * Extracts one-time verification codes from incoming message text while rejecting phone numbers,
 * currency amounts, ports, and everyday chat numbers.
 */
object OtpExtractor {
    private val OTP_CONTEXT_REGEX = Regex(
        """\b(?:(?:otp|passcode|2fa|mfa|one[- ]time)\b|(?:verification|confirmation|security|login|sign[- ]?in|access|authentication|reset|recovery)\s+(?:code|pin|token)\b|(?:your|the)\s+(?:code|pin)\b|(?:code|pin)(?:\s*:|\s+is\b)|(?:use|enter)\s+(?:this\s+|the\s+)?(?:code|pin)\b|(?:do not|don't)\s+share\b)""",
        RegexOption.IGNORE_CASE
    )
    private val PHONE_SPAN_REGEX = Regex(
        """(?<![A-Za-z0-9])(?:\+?\(?\d{1,5}\)?[\s.-]*){2,}\d{3,}(?![A-Za-z0-9])"""
    )
    private val PREFIXED_CODE_REGEX = Regex("""(?<![A-Za-z0-9])G-(\d{4,8})(?!\d)""")
    private val HYPHENATED_SIX_REGEX = Regex("""(?<![\dA-Za-z])(\d{3})-(\d{3})(?![\dA-Za-z])""")
    private val STANDALONE_DIGITS_REGEX = Regex("""(?<![\dA-Za-z])(\d{4,8})(?![\dA-Za-z])""")

    private val DISQUALIFIED_PREFIX_CHARS = setOf('+', '-', '$', '€', '£', '₦', '₹', '#', '/', '.')
    private val DISQUALIFIED_PREFIX_WORDS = setOf(
        "ngn", "usd", "eur", "gbp", "kes", "ghs", "zar", "inr", "cad", "aud", "jpy",
        "port", "pr", "issue", "ticket", "order", "invoice", "inv", "build", "ext",
        "room", "apt", "suite", "line"
    )

    fun extract(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (!OTP_CONTEXT_REGEX.containsMatchIn(trimmed)) return null

        val masked = maskPhoneSpans(trimmed)

        PREFIXED_CODE_REGEX.find(masked)?.let { return it.groupValues[1] }

        val hyphenated = HYPHENATED_SIX_REGEX.findAll(masked)
            .firstOrNull { !isDisqualifiedMatch(masked, it.range.first, it.range.last + 1) }
        if (hyphenated != null) {
            return hyphenated.groupValues[1] + hyphenated.groupValues[2]
        }

        val candidates = STANDALONE_DIGITS_REGEX.findAll(masked)
            .filterNot { isDisqualifiedMatch(masked, it.range.first, it.range.last + 1) }
            .map { it.groupValues[1] }
            .toList()
        if (candidates.isEmpty()) return null

        // Prefer 6-digit codes first (most common OTP length), otherwise first 4-8 digit candidate.
        return candidates.firstOrNull { it.length == 6 } ?: candidates.first()
    }

    private fun maskPhoneSpans(text: String): String {
        val builder = StringBuilder(text)
        for (match in PHONE_SPAN_REGEX.findAll(text)) {
            val value = match.value
            val digitCount = value.count { it.isDigit() }
            val hasPhoneMarkers = value.startsWith("+") || value.startsWith("(") || value.startsWith("0")
            val groupCount = value.split(Regex("""[\s.-]+""")).count { part -> part.any { it.isDigit() } }
            val isPhoneLike = digitCount >= 9 && (hasPhoneMarkers || groupCount >= 3)
            if (isPhoneLike) {
                for (i in match.range) {
                    builder[i] = ' '
                }
            }
        }
        return builder.toString()
    }

    private fun isDisqualifiedMatch(text: String, startIndex: Int, endIndex: Int): Boolean {
        if (startIndex > 0 && text[startIndex - 1] in DISQUALIFIED_PREFIX_CHARS) {
            return true
        }
        if (endIndex < text.length) {
            val next = text[endIndex]
            if (next == '%') return true
            if ((next == '.' || next == ',' || next == '-') &&
                endIndex + 1 < text.length &&
                text[endIndex + 1].isDigit()
            ) {
                return true
            }
        }

        val prefixTrimmed = text.substring(0, startIndex).trimEnd()
        if (prefixTrimmed.isNotEmpty() && prefixTrimmed.last() in setOf('$', '€', '£', '₦', '₹', '#', '/', '+')) {
            return true
        }
        val precedingWord = prefixTrimmed
            .trimEnd(':', '-', '#')
            .trimEnd()
            .takeLastWhile { it.isLetter() }
            .lowercase(Locale.ROOT)
        return precedingWord in DISQUALIFIED_PREFIX_WORDS
    }
}
