package com.qrf.app.domain.triage

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Computes deterministic SHA-256 deduplication fingerprints for captured messages.
 */
object MessageFingerprinter {
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun fingerprint(
        sourceAccountId: Long,
        threadKey: String,
        sender: String,
        text: String,
        sentAt: Long
    ): String {
        val normalizedThread = threadKey.trim()
        val normalizedSender = sender.trim()
        val normalizedText = text.trim().replace(WHITESPACE_REGEX, " ")
        val sentAtSecondBucket = sentAt / 1000L
        val payload = "$sourceAccountId|$normalizedThread|$normalizedSender|$normalizedText|$sentAtSecondBucket"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray(StandardCharsets.UTF_8))
        return toHex(digest)
    }

    private fun toHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
