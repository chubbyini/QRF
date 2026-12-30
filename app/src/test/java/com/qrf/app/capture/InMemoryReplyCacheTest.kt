package com.qrf.app.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class InMemoryReplyCacheTest {

    @Test
    fun `normalizeCallerKey trims, collapses whitespace, and lowercases`() {
        assertEquals("ada obi", InMemoryReplyCache.normalizeCallerKey("  Ada   OBI  "))
        assertEquals("+2348012345678", InMemoryReplyCache.normalizeCallerKey(" +2348012345678 "))
        assertEquals("", InMemoryReplyCache.normalizeCallerKey("   "))
    }
}
