package com.qrf.app.domain

import com.qrf.app.domain.triage.MediaPlaceholderDetector
import com.qrf.app.domain.triage.MediaTag
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPlaceholderDetectorTest {

    @Test
    fun `domain MediaPlaceholderDetector has zero android imports`() {
        val file = File("src/main/java/com/qrf/app/domain/triage/MediaPlaceholderDetector.kt")
        assertTrue("Missing ${file.path}", file.exists())
        assertFalse(
            "MediaPlaceholderDetector.kt must not import android.*",
            file.readText().contains("import android.")
        )
    }

    @Test
    fun `detects WhatsApp and Slack media placeholders and links`() {
        assertEquals(listOf(MediaTag.VOICE_NOTE), MediaPlaceholderDetector.detect("🎤 Voice message"))
        assertEquals(listOf(MediaTag.VOICE_NOTE), MediaPlaceholderDetector.detect("Voice message (0:18)"))
        assertEquals(listOf(MediaTag.PHOTO), MediaPlaceholderDetector.detect("📷 Photo"))
        assertEquals(listOf(MediaTag.PHOTO), MediaPlaceholderDetector.detect("uploaded an image: screenshot.png"))
        assertEquals(listOf(MediaTag.VIDEO), MediaPlaceholderDetector.detect("🎥 Video"))
        assertEquals(listOf(MediaTag.VIDEO), MediaPlaceholderDetector.detect("GIF"))
        assertEquals(listOf(MediaTag.DOCUMENT), MediaPlaceholderDetector.detect("📄 Document"))
        assertEquals(listOf(MediaTag.DOCUMENT), MediaPlaceholderDetector.detect("📄 Q4-Report.pdf · 4 pages"))
        assertEquals(listOf(MediaTag.STICKER), MediaPlaceholderDetector.detect("Sticker"))
        assertEquals(listOf(MediaTag.LOCATION), MediaPlaceholderDetector.detect("Location"))
        assertEquals(listOf(MediaTag.LOCATION), MediaPlaceholderDetector.detect("📍 Live location"))
        assertEquals(listOf(MediaTag.CONTACT), MediaPlaceholderDetector.detect("Contact card"))
        assertEquals(listOf(MediaTag.AUDIO), MediaPlaceholderDetector.detect("Audio"))
        assertEquals(listOf(MediaTag.AUDIO), MediaPlaceholderDetector.detect("🎵 Audio (1:05)"))
        assertEquals(listOf(MediaTag.LINK), MediaPlaceholderDetector.detect("See https://example.com/status"))
        assertEquals(listOf(MediaTag.LINK), MediaPlaceholderDetector.detect("Mirror: http://intranet.local/docs"))
        assertEquals(listOf(MediaTag.LINK), MediaPlaceholderDetector.detect("Visit www.example.com"))
    }

    @Test
    fun `deduplicates and orders multiple tags cleanly`() {
        assertEquals(
            listOf(MediaTag.PHOTO, MediaTag.LINK),
            MediaPlaceholderDetector.detect("📷 Photo https://example.com/a https://example.com/b")
        )
        assertEquals(
            listOf(MediaTag.VOICE_NOTE),
            MediaPlaceholderDetector.detect("🎤 Voice message 🎤")
        )
    }

    @Test
    fun `ignores blank input and ordinary chat prose without false positives`() {
        assertTrue(MediaPlaceholderDetector.detect(null).isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("   ").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("Please share your location when you arrive").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("Did you watch the video from yesterday?").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("The audio sounded fine on the call").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("Review the document before 5pm").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("awww...").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("ewww...").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("www...").isEmpty())
        assertTrue(MediaPlaceholderDetector.detect("awww.so").isEmpty())
    }

    @Test
    fun `MediaTag exposes expected labels`() {
        assertEquals("Voice note", MediaTag.VOICE_NOTE.label)
        assertEquals("Photo", MediaTag.PHOTO.label)
        assertEquals("Video", MediaTag.VIDEO.label)
        assertEquals("Document", MediaTag.DOCUMENT.label)
        assertEquals("Sticker", MediaTag.STICKER.label)
        assertEquals("Location", MediaTag.LOCATION.label)
        assertEquals("Link", MediaTag.LINK.label)
        assertEquals("Audio", MediaTag.AUDIO.label)
        assertEquals("Contact", MediaTag.CONTACT.label)
    }
}
