package com.qrf.app.domain.triage

import java.util.Locale

enum class MediaTag(val label: String) {
    VOICE_NOTE("Voice note"),
    PHOTO("Photo"),
    VIDEO("Video"),
    DOCUMENT("Document"),
    STICKER("Sticker"),
    LOCATION("Location"),
    LINK("Link"),
    AUDIO("Audio"),
    CONTACT("Contact")
}

/**
 * Pure-Kotlin detector for WhatsApp/Slack media placeholders and URLs.
 * Returns deduplicated [MediaTag] values in canonical enum order without modifying message text.
 */
object MediaPlaceholderDetector {
    private val URL_REGEX = Regex(
        "(?:^|[\\s(\\[<\"'])(?:https?://\\S+|www\\.[^\\s.]+\\.[^\\s.]+\\S*)",
        RegexOption.IGNORE_CASE
    )
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val DURATION_OR_META_SUFFIX_REGEX = Regex("\\s*(?:\\([^)]*\\)|·\\s*.+)$")
    private val LEADING_NON_ALNUM_REGEX = Regex("^[^\\p{L}\\p{N}]+")

    private val VOICE_EMOJIS = listOf("🎤", "🎙")
    private val PHOTO_EMOJIS = listOf("📷", "📸", "🖼")
    private val VIDEO_EMOJIS = listOf("🎥", "📹", "🎬", "👾")
    private val DOCUMENT_EMOJIS = listOf("📄", "📎", "📁", "📃")
    private val STICKER_EMOJIS = listOf("🎭")
    private val LOCATION_EMOJIS = listOf("📍", "🗺")
    private val AUDIO_EMOJIS = listOf("🎵", "🎶", "🎧")
    private val CONTACT_EMOJIS = listOf("👤", "📇")

    private val VOICE_PHRASES = listOf(
        "voice message",
        "voice note",
        "voice clip",
        "sent a voice",
        "uploaded a voice"
    )
    private val PHOTO_PHRASES = listOf(
        "view once photo",
        "sent a photo",
        "sent an image",
        "uploaded an image",
        "image omitted",
        "photo omitted"
    )
    private val VIDEO_PHRASES = listOf(
        "view once video",
        "sent a video",
        "sent a gif",
        "uploaded a video",
        "video omitted",
        "gif omitted"
    )
    private val DOCUMENT_PHRASES = listOf(
        "sent a document",
        "sent a file",
        "shared a file",
        "uploaded a file",
        "document omitted",
        "file omitted"
    )
    private val STICKER_PHRASES = listOf(
        "sent a sticker",
        "sticker omitted"
    )
    private val LOCATION_PHRASES = listOf(
        "live location",
        "sent a location",
        "shared a location",
        "location omitted"
    )
    private val AUDIO_PHRASES = listOf(
        "sent an audio",
        "sent audio",
        "audio omitted",
        "uploaded an audio"
    )
    private val CONTACT_PHRASES = listOf(
        "contact card",
        "sent a contact",
        "shared a contact",
        "contact omitted"
    )

    private val STANDALONE_VOICE = setOf("voice", "voice message", "voice note", "ptt")
    private val STANDALONE_PHOTO = setOf("photo", "image", "picture", "photos", "images")
    private val STANDALONE_VIDEO = setOf("video", "gif", "videos")
    private val STANDALONE_DOCUMENT = setOf("document", "file", "pdf")
    private val STANDALONE_STICKER = setOf("sticker")
    private val STANDALONE_LOCATION = setOf("location", "live location")
    private val STANDALONE_AUDIO = setOf("audio")
    private val STANDALONE_CONTACT = setOf("contact", "contact card")

    fun detect(text: String?): List<MediaTag> {
        if (text.isNullOrBlank()) return emptyList()
        val trimmed = text.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        val placeholderCore = extractPlaceholderCore(lower)

        val matched = LinkedHashSet<MediaTag>()

        if (VOICE_EMOJIS.any { trimmed.contains(it) } ||
            VOICE_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_VOICE
        ) {
            matched += MediaTag.VOICE_NOTE
        }

        if (PHOTO_EMOJIS.any { trimmed.contains(it) } ||
            PHOTO_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_PHOTO
        ) {
            matched += MediaTag.PHOTO
        }

        if (VIDEO_EMOJIS.any { trimmed.contains(it) } ||
            VIDEO_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_VIDEO
        ) {
            matched += MediaTag.VIDEO
        }

        if (DOCUMENT_EMOJIS.any { trimmed.contains(it) } ||
            DOCUMENT_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_DOCUMENT
        ) {
            matched += MediaTag.DOCUMENT
        }

        if (STICKER_EMOJIS.any { trimmed.contains(it) } ||
            STICKER_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_STICKER
        ) {
            matched += MediaTag.STICKER
        }

        if (LOCATION_EMOJIS.any { trimmed.contains(it) } ||
            LOCATION_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_LOCATION
        ) {
            matched += MediaTag.LOCATION
        }

        if (URL_REGEX.containsMatchIn(trimmed)) {
            matched += MediaTag.LINK
        }

        if (AUDIO_EMOJIS.any { trimmed.contains(it) } ||
            AUDIO_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_AUDIO
        ) {
            matched += MediaTag.AUDIO
        }

        if (CONTACT_EMOJIS.any { trimmed.contains(it) } ||
            CONTACT_PHRASES.any { lower.contains(it) } ||
            placeholderCore in STANDALONE_CONTACT
        ) {
            matched += MediaTag.CONTACT
        }

        return MediaTag.entries.filter { it in matched }
    }

    private fun extractPlaceholderCore(lower: String): String {
        val strippedPrefix = lower
            .replace(LEADING_NON_ALNUM_REGEX, "")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        return strippedPrefix
            .replace(DURATION_OR_META_SUFFIX_REGEX, "")
            .trim()
    }
}
