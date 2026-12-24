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

    fun extractMessages(
        input: NotificationInput,
        isDeletion: (String) -> Boolean
    ): List<ParsedMessage> {
        if (input.isGroupSummary) return emptyList()

        val threadTitle = resolveThreadTitle(input)
        val threadKey = resolveThreadKey(input, threadTitle)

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

        val sender = resolveFallbackSender(input, threadTitle)
        return listOf(
            ParsedMessage(
                threadKey = threadKey,
                threadTitle = threadTitle,
                sender = sender,
                text = fallbackText,
                sentAt = input.postTime,
                isDeletionMarker = isDeletion(fallbackText)
            )
        )
    }

    fun isStandardDeletionPlaceholder(text: String): Boolean {
        val normalized = text
            .trim()
            .dropWhile { !it.isLetterOrDigit() }
            .trimEnd('.', '!', ' ')
            .lowercase(Locale.ROOT)
        return normalized in DELETION_PHRASES
    }

    private fun resolveThreadTitle(input: NotificationInput): String {
        return input.conversationTitle?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.messages.lastOrNull()?.sender?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.packageName
    }

    private fun resolveThreadKey(input: NotificationInput, threadTitle: String): String {
        val explicitKey = input.extras["threadKey"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.extras["shortcutId"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: input.extras["conversationId"]?.trim()?.takeIf { it.isNotEmpty() }
        return explicitKey ?: threadTitle.lowercase(Locale.ROOT)
    }

    private fun resolveFallbackSender(input: NotificationInput, threadTitle: String): String {
        val title = input.title?.trim().orEmpty()
        val conversationTitle = input.conversationTitle?.trim().orEmpty()
        if (conversationTitle.isNotEmpty() && title.startsWith("$conversationTitle:")) {
            val extracted = title.removePrefix("$conversationTitle:").trim()
            if (extracted.isNotEmpty()) return extracted
        }
        return title.ifEmpty { threadTitle }
    }
}
