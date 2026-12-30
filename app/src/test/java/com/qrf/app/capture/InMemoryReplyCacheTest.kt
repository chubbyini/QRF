package com.qrf.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class InMemoryReplyCacheTest {

    @Test
    fun `normalizeCallerKey trims, collapses whitespace, and lowercases`() {
        assertEquals("ada obi", InMemoryReplyCache.normalizeCallerKey("  Ada   OBI  "))
        assertEquals("+2348012345678", InMemoryReplyCache.normalizeCallerKey(" +2348012345678 "))
        assertEquals("", InMemoryReplyCache.normalizeCallerKey("   "))
    }

    @Test
    fun `buildCallerKeys normalizes and deduplicates non-blank keys`() {
        assertEquals(
            setOf("ada obi", "+2348012345678"),
            InMemoryReplyCache.buildCallerKeys(
                threadTitle = "  Ada   Obi ",
                sender = "ada obi",
                normalizedPhone = " +2348012345678 "
            )
        )
        assertEquals(
            emptySet<String>(),
            InMemoryReplyCache.buildCallerKeys(
                threadTitle = "   ",
                sender = null,
                normalizedPhone = ""
            )
        )
    }

    @Test
    fun `buildCandidateCallerKeys prefers normalizedPhone before callerTitle and deduplicates`() {
        assertEquals(
            listOf("+2348012345678", "ada obi"),
            InMemoryReplyCache.buildCandidateCallerKeys(
                callerTitle = " Ada Obi ",
                normalizedPhone = "+2348012345678"
            )
        )
        assertEquals(
            listOf("+2348012345678"),
            InMemoryReplyCache.buildCandidateCallerKeys(
                callerTitle = "+2348012345678",
                normalizedPhone = "+2348012345678"
            )
        )
    }

    @Test
    fun `hasCallerReply and hasReply return false for missing or blank keys and after clear`() {
        val cache = InMemoryReplyCache()
        assertFalse(cache.hasCallerReply("com.whatsapp", 0, "   "))
        assertFalse(cache.hasCallerReply("com.whatsapp", 0, "Ada Obi"))
        assertFalse(cache.hasReply(1L, "thread_1"))
        cache.remove(1L, "thread_1")
        cache.clear()
        assertFalse(cache.hasCallerReply("com.whatsapp", 0, "Ada Obi"))
    }
}
