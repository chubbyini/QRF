package com.qrf.app.domain.parser

/**
 * Parses notifications from Main/Dual WhatsApp (`com.whatsapp`) and WhatsApp Business (`com.whatsapp.w4b`).
 */
object WhatsAppParser : NotificationParser {
    private val SUPPORTED_PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    override fun supports(packageName: String): Boolean = packageName in SUPPORTED_PACKAGES

    override fun parse(input: NotificationInput): List<ParsedMessage> {
        return NotificationParseSupport.extractMessages(
            input = input,
            isDeletion = NotificationParseSupport::isStandardDeletionPlaceholder,
            useSbnTagFallback = true
        )
    }
}
