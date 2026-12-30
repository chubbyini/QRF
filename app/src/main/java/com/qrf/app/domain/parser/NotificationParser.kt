package com.qrf.app.domain.parser

import java.util.Locale

data class StyleMessage(
    val sender: String,
    val text: String,
    val timestamp: Long
)

data class NotificationInput(
    val packageName: String,
    val profileId: Int,
    val postTime: Long,
    val isGroupSummary: Boolean,
    val title: String?,
    val text: String?,
    val conversationTitle: String?,
    val messages: List<StyleMessage>,
    val extras: Map<String, String>
)

data class ParsedMessage(
    val threadKey: String,
    val threadTitle: String,
    val sender: String,
    val text: String,
    val sentAt: Long,
    val isDeletionMarker: Boolean
)

interface NotificationParser {
    fun supports(packageName: String): Boolean
    fun parse(input: NotificationInput): List<ParsedMessage>
}

internal object NotificationParseSupport {
    private val DELETION_PHRASES = setOf(
        "this message was deleted",
        "you deleted this message",
        "message was deleted",
        "message deleted",
        "this message was removed"
    )
    private val TRAILING_MESSAGE_COUNT_REGEX =
        Regex("\\s*\\(\\d+\\s+(?:new\\s+)?messages?\\)$", RegexOption.IGNORE_CASE)
    private val INVISIBLE_CHARS_REGEX = Regex("[\\p{Cf}\\p{Cc}]")

    fun extractMessages(
        input: NotificationInput,
        isDeletion: (String) -> Boolean,
        useSbnTagFallback: Boolean = false
    ): List<ParsedMessage> {
        if (input.isGroupSummary) return emptyList()

        val threadTitle = resolveThreadTitle(input)
        val threadKey = resolveThreadKey(input, threadTitle, useSbnTagFallback)

        if (input.messages.isNotEmpty()) {
            return input.messages.mapNotNull { styleMsg ->
                val text = styleMsg.text.trim()
                if (text.isEmpty()) return@mapNotNull null
                val sender = styleMsg.sender.trim().ifEmpty {
                    resolveFallbackSender(input, threadTitle)
                }
                val sentAt = if (styleMsg.timestamp > 0L) styleMsg.timestamp else input.postTime
                ParsedMessage(
                    threadKey = threadKey,
                    threadTitle = threadTitle,
                    sender = sender,
                    text = text,
                    sentAt = sentAt,
                    isDeletionMarker = isDeletion(text)
                )
            }
        }

        val fallbackText = input.text?.trim().orEmpty()
        if (fallbackText.isEmpty()) return emptyList()

        val defaultSender = resolveFallbackSender(input, threadTitle)
        var sender = defaultSender
        var isDeletionMarker = isDeletion(fallbackText)
        if (!isDeletionMarker) {
            val colonIndex = fallbackText.lastIndexOf(':')
            if (colonIndex > 0) {
                val prefix = fallbackText.substring(0, colonIndex)
                    .replace(INVISIBLE_CHARS_REGEX, "")
                    .trim()
                val afterColon = fallbackText.substring(colonIndex + 1).trim()
                if (isPlausibleSenderPrefix(prefix) && isDeletion(afterColon)) {
                    isDeletionMarker = true
                    sender = prefix
                }
            }
        }
        return listOf(
            ParsedMessage(
                threadKey = threadKey,
                threadTitle = threadTitle,
                sender = sender,
                text = fallbackText,
                sentAt = input.postTime,
                isDeletionMarker = isDeletionMarker
            )
        )
    }

    fun isStandardDeletionPlaceholder(text: String): Boolean {
        val stripped = text.replace(INVISIBLE_CHARS_REGEX, "").trim()
        return normalizeDeletionPhrase(stripped) in DELETION_PHRASES
    }

    private fun isPlausibleSenderPrefix(prefix: String): Boolean =
        prefix.isNotEmpty() && prefix.none { it == '.' || it == '!' || it == '?' || it == '\n' || it == '\r' }

    private fun normalizeDeletionPhrase(raw: String): String =
        raw.trim()
            .dropWhile { !it.isLetterOrDigit() }
            .dropLastWhile { !it.isLetterOrDigit() }
            .lowercase(Locale.ROOT)

    fun stripTrailingMessageCount(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return trimmed.replace(TRAILING_MESSAGE_COUNT_REGEX, "").trim()
    }

    private fun resolveThreadTitle(input: NotificationInput): String {
        val raw = input.conversationTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.messages.lastOrNull()?.sender?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.packageName
        return stripTrailingMessageCount(raw).ifEmpty { raw }
    }

    private fun resolveThreadKey(
        input: NotificationInput,
        threadTitle: String,
        useSbnTagFallback: Boolean
    ): String {
        val explicitKey = input.extras["threadKey"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.extras["shortcutId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.extras["conversationId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.extras["sbnTag"]?.trim()?.takeIf { useSbnTagFallback && it.isNotEmpty() }
        return explicitKey ?: threadTitle.lowercase(Locale.ROOT)
    }

    private fun resolveFallbackSender(input: NotificationInput, threadTitle: String): String {
        val cleanTitle = stripTrailingMessageCount(input.title)
        val cleanConversationTitle = stripTrailingMessageCount(input.conversationTitle)
        if (cleanConversationTitle.isNotEmpty() && cleanTitle.startsWith("$cleanConversationTitle:")) {
            val extracted = cleanTitle.removePrefix("$cleanConversationTitle:").trim()
            if (extracted.isNotEmpty()) return extracted
        }
        return cleanTitle.ifEmpty { threadTitle }
    }
}
