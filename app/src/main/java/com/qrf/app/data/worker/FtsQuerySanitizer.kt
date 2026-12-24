package com.qrf.app.data.worker

/**
 * Converts arbitrary user search text into a SQLite FTS4/FTS5-safe MATCH expression
 * by wrapping each alphanumeric-containing token in double quotes and stripping
 * operators/quotes that would otherwise trigger MATCH syntax errors.
 */
object FtsQuerySanitizer {
    private val TOKEN_SPLIT_REGEX = Regex("[\\s\"]+")

    fun toSafeMatchQuery(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .split(TOKEN_SPLIT_REGEX)
            .mapNotNull { segment ->
                val cleaned = segment
                    .replace("\u0000", "")
                    .trim { !it.isLetterOrDigit() }
                if (cleaned.isEmpty()) null else "\"$cleaned\""
            }
            .joinToString(" ")
    }
}
