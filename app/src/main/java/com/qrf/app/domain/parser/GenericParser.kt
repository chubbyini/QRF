package com.qrf.app.domain.parser

/**
 * Fallback parser for any non-excluded notification package without a specialized parser.
 */
object GenericParser : NotificationParser {
    override fun supports(packageName: String): Boolean = true

    override fun parse(input: NotificationInput): List<ParsedMessage> {
        return NotificationParseSupport.extractMessages(
            input = input,
            isDeletion = { false }
        )
    }
}
