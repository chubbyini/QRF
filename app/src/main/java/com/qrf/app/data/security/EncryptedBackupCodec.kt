package com.qrf.app.data.security

import com.qrf.app.data.prefs.QrfPreferences
import com.qrf.app.data.prefs.QrfSettings
import com.qrf.app.domain.calls.CountryCodeResolver
import com.qrf.app.domain.model.AutoSmsConfig
import com.qrf.app.domain.model.CallMode
import com.qrf.app.domain.model.FocusMode
import com.qrf.app.domain.model.RepeatCallerConfig
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupBundle(
    val dbBytes: ByteArray,
    val prefsJson: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BackupBundle) return false
        return dbBytes.contentEquals(other.dbBytes) && prefsJson == other.prefsJson
    }

    override fun hashCode(): Int = 31 * dbBytes.contentHashCode() + prefsJson.hashCode()
}

/**
 * Passphrase-encrypted portable backup format using PBKDF2WithHmacSHA256 + AES-256-GCM.
 *
 * Binary layout:
 * - 6 bytes: ASCII magic `"QRFBKP"`
 * - 1 byte : format version (`0x01`)
 * - 4 bytes: PBKDF2 iteration count (big-endian Int)
 * - 1 byte : salt length (bytes)
 * - N bytes: random salt
 * - 1 byte : GCM IV length (bytes)
 * - M bytes: random GCM IV
 * - rest   : AES-256-GCM ciphertext + 128-bit auth tag (entire header bound as AAD)
 *
 * Decrypted payload layout:
 * - 4 bytes: dbBytes length (big-endian Int)
 * - dbBytes
 * - 4 bytes: prefsJson UTF-8 length (big-endian Int)
 * - prefsJson UTF-8 bytes
 */
object EncryptedBackupCodec {
    private val MAGIC = "QRFBKP".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION: Byte = 1
    private const val DEFAULT_ITERATIONS = 120_000
    private const val MIN_ITERATIONS = 1
    private const val MAX_ITERATIONS = 2_000_000
    private const val SALT_BYTES = 16
    private const val MIN_SALT_BYTES = 16
    private const val MAX_SALT_BYTES = 64
    private const val IV_BYTES = 12
    private const val MIN_IV_BYTES = 12
    private const val MAX_IV_BYTES = 16
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
    private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
    private val secureRandom = SecureRandom()

    fun export(
        dbBytes: ByteArray,
        prefsJson: String,
        passphrase: CharArray
    ): ByteArray {
        require(passphrase.isNotEmpty() && passphrase.any { !it.isWhitespace() }) {
            "Backup passphrase must not be empty"
        }
        val prefsBytes = prefsJson.toByteArray(Charsets.UTF_8)
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val header = buildHeader(DEFAULT_ITERATIONS, salt, iv)
        val plaintext = ByteBuffer.allocate(4 + dbBytes.size + 4 + prefsBytes.size)
            .putInt(dbBytes.size)
            .put(dbBytes)
            .putInt(prefsBytes.size)
            .put(prefsBytes)
            .array()

        val keyBytes = deriveKey(passphrase, salt, DEFAULT_ITERATIONS)
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, iv)
            )
            cipher.updateAAD(header)
            val ciphertext = cipher.doFinal(plaintext)
            ByteArray(header.size + ciphertext.size).apply {
                header.copyInto(this, destinationOffset = 0)
                ciphertext.copyInto(this, destinationOffset = header.size)
            }
        } finally {
            keyBytes.fill(0)
            plaintext.fill(0)
        }
    }

    fun importAndValidate(
        payload: ByteArray,
        passphrase: CharArray
    ): Result<BackupBundle> = runCatching {
        require(passphrase.isNotEmpty() && passphrase.any { !it.isWhitespace() }) {
            "Backup passphrase must not be empty"
        }
        val parsed = parseHeader(payload)
        val keyBytes = deriveKey(passphrase, parsed.salt, parsed.iterations)
        var plaintext: ByteArray? = null
        try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(GCM_TAG_BITS, parsed.iv)
            )
            cipher.updateAAD(parsed.headerBytes)
            plaintext = cipher.doFinal(payload, parsed.headerBytes.size, payload.size - parsed.headerBytes.size)
            decodeBundle(plaintext)
        } finally {
            keyBytes.fill(0)
            plaintext?.fill(0)
        }
    }

    private data class ParsedHeader(
        val headerBytes: ByteArray,
        val iterations: Int,
        val salt: ByteArray,
        val iv: ByteArray
    )

    private fun buildHeader(iterations: Int, salt: ByteArray, iv: ByteArray): ByteArray {
        val size = MAGIC.size + 1 + 4 + 1 + salt.size + 1 + iv.size
        return ByteBuffer.allocate(size)
            .put(MAGIC)
            .put(FORMAT_VERSION)
            .putInt(iterations)
            .put(salt.size.toByte())
            .put(salt)
            .put(iv.size.toByte())
            .put(iv)
            .array()
    }

    private fun parseHeader(payload: ByteArray): ParsedHeader {
        val minFixed = MAGIC.size + 1 + 4 + 1 + MIN_SALT_BYTES + 1 + MIN_IV_BYTES + GCM_TAG_BYTES
        require(payload.size >= minFixed) { "Backup file is truncated or invalid" }
        for (i in MAGIC.indices) {
            require(payload[i] == MAGIC[i]) { "Backup file magic header is invalid" }
        }
        var offset = MAGIC.size
        val version = payload[offset++]
        require(version == FORMAT_VERSION) { "Unsupported backup format version: $version" }

        val iterations = ByteBuffer.wrap(payload, offset, 4).int
        offset += 4
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "Invalid backup KDF iteration count"
        }

        val saltLen = payload[offset++].toInt() and 0xFF
        require(saltLen in MIN_SALT_BYTES..MAX_SALT_BYTES) { "Invalid backup salt length" }
        require(offset + saltLen + 1 <= payload.size) { "Backup file header is truncated" }
        val salt = payload.copyOfRange(offset, offset + saltLen)
        offset += saltLen

        val ivLen = payload[offset++].toInt() and 0xFF
        require(ivLen in MIN_IV_BYTES..MAX_IV_BYTES) { "Invalid backup IV length" }
        require(offset + ivLen + GCM_TAG_BYTES <= payload.size) { "Backup file payload is truncated" }
        val iv = payload.copyOfRange(offset, offset + ivLen)
        offset += ivLen

        val headerBytes = payload.copyOfRange(0, offset)
        return ParsedHeader(headerBytes, iterations, salt, iv)
    }

    private fun decodeBundle(plaintext: ByteArray): BackupBundle {
        require(plaintext.size >= 8) { "Decrypted backup payload is truncated" }
        val buffer = ByteBuffer.wrap(plaintext)
        val dbLen = buffer.int
        require(dbLen >= 0 && dbLen.toLong() + 4L <= buffer.remaining().toLong()) {
            "Decrypted backup database length is invalid"
        }
        val dbBytes = ByteArray(dbLen)
        buffer.get(dbBytes)

        val prefsLen = buffer.int
        require(prefsLen >= 0 && prefsLen.toLong() == buffer.remaining().toLong()) {
            "Decrypted backup preferences length is invalid"
        }
        val prefsBytes = ByteArray(prefsLen)
        buffer.get(prefsBytes)
        return BackupBundle(dbBytes = dbBytes, prefsJson = String(prefsBytes, Charsets.UTF_8))
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val copy = passphrase.copyOf()
        val spec = PBEKeySpec(copy, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(KDF_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            copy.fill('\u0000')
        }
    }
}

object BackupValidator {
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    val REQUIRED_TABLES: Set<String> = setOf(
        "source_account",
        "conversation",
        "message",
        "message_fts",
        "triage_rule",
        "call_entry",
        "call_log",
        "room_master_table"
    )

    fun hasSqliteMagic(bytes: ByteArray): Boolean {
        if (bytes.size < 100) return false
        for (i in SQLITE_MAGIC.indices) {
            if (bytes[i] != SQLITE_MAGIC[i]) return false
        }
        return true
    }

    fun verifyIdentityHash(actualHash: String?, expectedHash: String) {
        check(!actualHash.isNullOrBlank() && actualHash == expectedHash) {
            "Backup database schema identity hash mismatch (expected $expectedHash, got ${actualHash ?: "missing"})"
        }
    }
}

/**
 * Pure-Kotlin JSON codec for [QrfSettings] so backup serialization and validation
 * work identically on JVM unit tests and Android without external JSON dependencies.
 */
object BackupPreferencesCodec {
    private const val SCHEMA_VERSION = 1

    fun encode(settings: QrfSettings): String = buildString {
        append('{')
        appendField("version", SCHEMA_VERSION); append(',')
        appendStringField("focusMode", settings.focusMode.name); append(',')
        appendStringField("callMode", settings.callMode.name); append(',')
        appendField("appLockEnabled", settings.appLockEnabled); append(',')
        appendField("flagSecureEnabled", settings.flagSecureEnabled); append(',')
        appendField("retentionDays", settings.retentionDays); append(',')
        appendField("dismissOriginalsGlobal", settings.dismissOriginalsGlobal); append(',')
        appendField("allowAllSavedContacts", settings.allowAllSavedContacts); append(',')
        appendField("rejectInsteadOfSilenceDefault", settings.rejectInsteadOfSilenceDefault); append(',')
        appendField("repeatCallerEnabled", settings.repeatCallerConfig.enabled); append(',')
        appendField("repeatCallerThreshold", settings.repeatCallerConfig.thresholdCalls); append(',')
        appendField("repeatCallerWindowMinutes", settings.repeatCallerConfig.windowMinutes); append(',')
        appendField("autoSmsEnabled", settings.autoSmsConfig.enabled); append(',')
        appendStringField("autoSmsTemplate", settings.autoSmsConfig.template); append(',')
        appendField("autoSmsCooldownMinutes", settings.autoSmsConfig.cooldownMinutes); append(',')
        appendStringField("sitrepTime", settings.sitrepTime); append(',')
        appendNullableStringField("pinHash", settings.pinHash); append(',')
        appendField("edgePanelEnabled", settings.edgePanelEnabled); append(',')
        appendField("edgePanelOnRight", settings.edgePanelOnRight); append(',')
        appendField("edgePanelVerticalFraction", settings.edgePanelVerticalFraction); append(',')
        appendField("whatsappCallScreeningEnabled", settings.whatsappCallScreeningEnabled); append(',')
        appendField("whatsappCallDeclineByDefault", settings.whatsappCallDeclineByDefault); append(',')
        appendField("whatsappCallAutoReplyEnabled", settings.whatsappCallAutoReplyEnabled); append(',')
        appendField("backgroundKeepAliveEnabled", settings.backgroundKeepAliveEnabled); append(',')
        appendStringField("defaultCountryCode", settings.defaultCountryCode); append(',')
        appendField("lastBackupExportAtMs", settings.lastBackupExportAtMs); append(',')
        appendField("lastBackupReminderAtMs", settings.lastBackupReminderAtMs)
        append('}')
    }

    fun decode(json: String): Result<QrfSettings> = runCatching {
        val map = FlatJsonParser(json).parseObject()
        val defaults = QrfSettings()

        val version = map.optionalInt("version") ?: SCHEMA_VERSION
        require(version == SCHEMA_VERSION) { "Unsupported backup preferences version: $version" }

        val focusMode = map.optionalString("focusMode")
            ?.let { raw -> FocusMode.entries.firstOrNull { it.name == raw } ?: error("Unknown focusMode: $raw") }
            ?: defaults.focusMode
        val callMode = map.optionalString("callMode")
            ?.let { raw -> CallMode.entries.firstOrNull { it.name == raw } ?: error("Unknown callMode: $raw") }
            ?: defaults.callMode

        val retentionDays = map.optionalInt("retentionDays") ?: defaults.retentionDays
        require(retentionDays >= 1) { "retentionDays must be at least 1" }

        val repeatThreshold = map.optionalInt("repeatCallerThreshold") ?: defaults.repeatCallerConfig.thresholdCalls
        require(repeatThreshold >= 1) { "repeatCallerThreshold must be at least 1" }

        val repeatWindow = map.optionalInt("repeatCallerWindowMinutes") ?: defaults.repeatCallerConfig.windowMinutes
        require(repeatWindow >= 1) { "repeatCallerWindowMinutes must be at least 1" }

        val autoSmsCooldown = map.optionalInt("autoSmsCooldownMinutes") ?: defaults.autoSmsConfig.cooldownMinutes
        require(autoSmsCooldown >= 0) { "autoSmsCooldownMinutes must be non-negative" }

        val sitrepTime = map.optionalString("sitrepTime") ?: defaults.sitrepTime
        require(QrfPreferences.isValidSitrepTime(sitrepTime)) { "Invalid sitrepTime: $sitrepTime" }

        val edgeFractionRaw = map.optionalFloat("edgePanelVerticalFraction") ?: defaults.edgePanelVerticalFraction
        require(edgeFractionRaw.isFinite()) { "edgePanelVerticalFraction must be finite" }

        val defaultCountryCodeRaw = map.optionalString("defaultCountryCode") ?: defaults.defaultCountryCode
        val defaultCountryCode = CountryCodeResolver.normalizeOverrideInput(defaultCountryCodeRaw)
            ?: error("Invalid defaultCountryCode: $defaultCountryCodeRaw")

        val lastBackupExportAtMs = map.optionalLong("lastBackupExportAtMs") ?: defaults.lastBackupExportAtMs
        require(lastBackupExportAtMs >= 0L) { "lastBackupExportAtMs must be non-negative" }

        val lastBackupReminderAtMs = map.optionalLong("lastBackupReminderAtMs") ?: defaults.lastBackupReminderAtMs
        require(lastBackupReminderAtMs >= 0L) { "lastBackupReminderAtMs must be non-negative" }

        QrfSettings(
            focusMode = focusMode,
            callMode = callMode,
            appLockEnabled = map.optionalBoolean("appLockEnabled") ?: defaults.appLockEnabled,
            flagSecureEnabled = map.optionalBoolean("flagSecureEnabled") ?: defaults.flagSecureEnabled,
            retentionDays = retentionDays,
            dismissOriginalsGlobal = map.optionalBoolean("dismissOriginalsGlobal") ?: defaults.dismissOriginalsGlobal,
            allowAllSavedContacts = map.optionalBoolean("allowAllSavedContacts") ?: defaults.allowAllSavedContacts,
            rejectInsteadOfSilenceDefault = map.optionalBoolean("rejectInsteadOfSilenceDefault")
                ?: defaults.rejectInsteadOfSilenceDefault,
            repeatCallerConfig = RepeatCallerConfig(
                enabled = map.optionalBoolean("repeatCallerEnabled") ?: defaults.repeatCallerConfig.enabled,
                thresholdCalls = repeatThreshold,
                windowMinutes = repeatWindow
            ),
            autoSmsConfig = AutoSmsConfig(
                enabled = map.optionalBoolean("autoSmsEnabled") ?: defaults.autoSmsConfig.enabled,
                template = map.optionalString("autoSmsTemplate") ?: defaults.autoSmsConfig.template,
                cooldownMinutes = autoSmsCooldown
            ),
            sitrepTime = sitrepTime,
            pinHash = map.optionalNullableString("pinHash", defaults.pinHash),
            edgePanelEnabled = map.optionalBoolean("edgePanelEnabled") ?: defaults.edgePanelEnabled,
            edgePanelOnRight = map.optionalBoolean("edgePanelOnRight") ?: defaults.edgePanelOnRight,
            edgePanelVerticalFraction = edgeFractionRaw.coerceIn(0f, 1f),
            whatsappCallScreeningEnabled = map.optionalBoolean("whatsappCallScreeningEnabled")
                ?: defaults.whatsappCallScreeningEnabled,
            whatsappCallDeclineByDefault = map.optionalBoolean("whatsappCallDeclineByDefault")
                ?: defaults.whatsappCallDeclineByDefault,
            whatsappCallAutoReplyEnabled = map.optionalBoolean("whatsappCallAutoReplyEnabled")
                ?: defaults.whatsappCallAutoReplyEnabled,
            backgroundKeepAliveEnabled = map.optionalBoolean("backgroundKeepAliveEnabled")
                ?: defaults.backgroundKeepAliveEnabled,
            defaultCountryCode = defaultCountryCode,
            lastBackupExportAtMs = lastBackupExportAtMs,
            lastBackupReminderAtMs = lastBackupReminderAtMs
        )
    }

    private fun StringBuilder.appendStringField(key: String, value: String) {
        appendJsonString(key)
        append(':')
        appendJsonString(value)
    }

    private fun StringBuilder.appendNullableStringField(key: String, value: String?) {
        appendJsonString(key)
        append(':')
        if (value == null) append("null") else appendJsonString(value)
    }

    private fun StringBuilder.appendField(key: String, value: Int) {
        appendJsonString(key)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendField(key: String, value: Long) {
        appendJsonString(key)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendField(key: String, value: Boolean) {
        appendJsonString(key)
        append(':')
        append(value)
    }

    private fun StringBuilder.appendField(key: String, value: Float) {
        appendJsonString(key)
        append(':')
        append(if (value.isFinite()) value else QrfPreferences.DEFAULT_EDGE_PANEL_VERTICAL_FRACTION)
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun Map<String, Any?>.optionalString(key: String): String? {
        if (!containsKey(key)) return null
        val value = this[key]
        require(value is String) { "Expected string for '$key'" }
        return value
    }

    private fun Map<String, Any?>.optionalNullableString(key: String, default: String?): String? {
        if (!containsKey(key)) return default
        val value = this[key]
        if (value == null) return null
        require(value is String) { "Expected string or null for '$key'" }
        return value
    }

    private fun Map<String, Any?>.optionalBoolean(key: String): Boolean? {
        if (!containsKey(key)) return null
        val value = this[key]
        require(value is Boolean) { "Expected boolean for '$key'" }
        return value
    }

    private fun Map<String, Any?>.optionalInt(key: String): Int? {
        if (!containsKey(key)) return null
        val value = this[key]
        require(value is Number) { "Expected integer for '$key'" }
        val asDouble = value.toDouble()
        require(asDouble.isFinite() && asDouble % 1.0 == 0.0 && asDouble in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) {
            "Expected integer for '$key'"
        }
        return asDouble.toInt()
    }

    private fun Map<String, Any?>.optionalLong(key: String): Long? {
        if (!containsKey(key)) return null
        val value = this[key]
        require(value is Number) { "Expected integer for '$key'" }
        val asDouble = value.toDouble()
        require(asDouble.isFinite() && asDouble % 1.0 == 0.0 && asDouble in -9_007_199_254_740_991.0..9_007_199_254_740_991.0) {
            "Expected integer for '$key'"
        }
        return asDouble.toLong()
    }

    private fun Map<String, Any?>.optionalFloat(key: String): Float? {
        if (!containsKey(key)) return null
        val value = this[key]
        require(value is Number) { "Expected number for '$key'" }
        return value.toFloat()
    }

    private class FlatJsonParser(private val input: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWhitespace()
            expect('{')
            skipWhitespace()
            val result = LinkedHashMap<String, Any?>()
            if (peek() == '}') {
                pos++
                skipWhitespace()
                require(pos == input.length) { "Unexpected trailing characters in JSON" }
                return result
            }
            while (true) {
                skipWhitespace()
                val key = parseString()
                skipWhitespace()
                expect(':')
                skipWhitespace()
                result[key] = parseValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        skipWhitespace()
                        require(pos == input.length) { "Unexpected trailing characters in JSON" }
                        return result
                    }
                    else -> error("Expected ',' or '}' in JSON object at position $pos")
                }
            }
        }

        private fun parseValue(): Any? = when (val ch = peek()) {
            '"' -> parseString()
            't' -> {
                expectLiteral("true")
                true
            }
            'f' -> {
                expectLiteral("false")
                false
            }
            'n' -> {
                expectLiteral("null")
                null
            }
            '-', in '0'..'9' -> parseNumber()
            else -> error("Unexpected JSON token '$ch' at position $pos")
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < input.length) { "Unterminated escape sequence in JSON string" }
                        val esc = input[pos++]
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= input.length) { "Truncated unicode escape in JSON string" }
                                val hex = input.substring(pos, pos + 4)
                                pos += 4
                                sb.append(hex.toInt(16).toChar())
                            }
                            else -> error("Invalid escape '\\$esc' in JSON string")
                        }
                    }
                    else -> {
                        require(ch.code >= 0x20) { "Unescaped control character in JSON string" }
                        sb.append(ch)
                    }
                }
            }
            error("Unterminated JSON string")
        }

        private fun parseNumber(): Double {
            val start = pos
            if (peek() == '-') pos++
            require(pos < input.length && input[pos].isDigit()) { "Invalid JSON number at position $pos" }
            while (pos < input.length && input[pos].isDigit()) pos++
            if (pos < input.length && input[pos] == '.') {
                pos++
                require(pos < input.length && input[pos].isDigit()) { "Invalid fraction in JSON number" }
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                pos++
                if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                require(pos < input.length && input[pos].isDigit()) { "Invalid exponent in JSON number" }
                while (pos < input.length && input[pos].isDigit()) pos++
            }
            return input.substring(start, pos).toDouble()
        }

        private fun expect(expected: Char) {
            require(pos < input.length && input[pos] == expected) {
                "Expected '$expected' at position $pos"
            }
            pos++
        }

        private fun expectLiteral(literal: String) {
            require(input.startsWith(literal, pos)) { "Expected '$literal' at position $pos" }
            pos += literal.length
        }

        private fun peek(): Char {
            require(pos < input.length) { "Unexpected end of JSON input" }
            return input[pos]
        }

        private fun skipWhitespace() {
            while (pos < input.length && (input[pos] == ' ' || input[pos] == '\t' || input[pos] == '\n' || input[pos] == '\r')) {
                pos++
            }
        }
    }
}
