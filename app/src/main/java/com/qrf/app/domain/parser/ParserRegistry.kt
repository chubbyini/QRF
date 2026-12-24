package com.qrf.app.domain.parser

/**
 * Routes incoming [NotificationInput] to the matching app-specific parser or [GenericParser].
 */
object ParserRegistry {
    private val specializedParsers: List<NotificationParser> = listOf(
        WhatsAppParser,
        SlackParser
    )

    fun parse(input: NotificationInput): List<ParsedMessage> {
        val parser = specializedParsers.firstOrNull { it.supports(input.packageName) }
            ?: GenericParser
        return parser.parse(input)
    }
}
