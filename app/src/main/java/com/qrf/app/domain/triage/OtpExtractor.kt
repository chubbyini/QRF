package com.qrf.app.domain.triage

/**
 * Extracts one-time verification codes from incoming message text while rejecting phone numbers and prices.
 */
object OtpExtractor {
    private val BARE_CODE_REGEX = Regex("^\\d{4,8}$")
    private val OTP_CONTEXT_REGEX = Regex(
        "\\b(?:otp|code|pin|passcode|verification|verify|confirm|confirmation|auth|2fa|mfa|one[- ]time|token|do not share|don't share|valid for|expires|secret)\\b",
        RegexOption.IGNORE_CASE
    )
    private val PREFIXED_CODE_REGEX = Regex("(?<![A-Za-z0-9])G-(\\d{4,8})(?!\\d)")
    private val HYPHENATED_SIX_REGEX = Regex("(?<![\\d+\\-\$€£₦₹.,/#])(\\d{3})-(\\d{3})(?!\\d|[.,-]\\d)")
    private val STANDALONE_DIGITS_REGEX = Regex("(?<![\\d+\\-\$€£₦₹/#]|\\d[.,])(\\d{4,8})(?!\\d|[.,-]\\d|%)")

    fun extract(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (BARE_CODE_REGEX.matches(trimmed)) return trimmed
        if (!OTP_CONTEXT_REGEX.containsMatchIn(trimmed)) return null

        PREFIXED_CODE_REGEX.find(trimmed)?.let { return it.groupValues[1] }
        HYPHENATED_SIX_REGEX.find(trimmed)?.let { return it.groupValues[1] + it.groupValues[2] }

        val candidates = STANDALONE_DIGITS_REGEX.findAll(trimmed)
            .map { it.groupValues[1] }
            .toList()
        if (candidates.isEmpty()) return null

        // Prefer 6-digit codes first (most common OTP length), otherwise first 4-8 digit candidate.
        return candidates.firstOrNull { it.length == 6 } ?: candidates.first()
    }
}
