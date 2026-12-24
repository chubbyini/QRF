package com.qrf.app.domain.parser

/**
 * Parses DM and channel notifications from Slack (`com.Slack`).
 */
object SlackParser : NotificationParser {
    override fun supports(packageName: String): Boolean = packageName == "com.Slack"

    override fun parse(input: NotificationInput): List<ParsedMessage> {
        return NotificationParseSupport.extractMessages(
            input = input,
            isDeletion = NotificationParseSupport::isStandardDeletionPlaceholder
        )
    }
}
