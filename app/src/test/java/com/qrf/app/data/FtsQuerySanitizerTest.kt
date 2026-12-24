package com.qrf.app.data

import com.qrf.app.data.worker.FtsQuerySanitizer
import org.junit.Assert.assertEquals
import org.junit.Test

class FtsQuerySanitizerTest {

    @Test
    fun `punctuation and FTS operators are safely quoted without syntax errors`() {
        assertEquals("\"foo@bar-baz\"", FtsQuerySanitizer.toSafeMatchQuery("foo@bar-baz*"))
        assertEquals("\"OTP\" \"482\"", FtsQuerySanitizer.toSafeMatchQuery("OTP: 482\""))
        assertEquals("", FtsQuerySanitizer.toSafeMatchQuery("   *-\"  "))
    }

    @Test
    fun `empty and whitespace queries return empty string`() {
        assertEquals("", FtsQuerySanitizer.toSafeMatchQuery(""))
        assertEquals("", FtsQuerySanitizer.toSafeMatchQuery("   \t\n  "))
    }

    @Test
    fun `embedded quotes and boolean keywords are safely isolated`() {
        assertEquals("\"foo\" \"bar\"", FtsQuerySanitizer.toSafeMatchQuery("foo\"bar"))
        assertEquals("\"OR\" \"AND\" \"NOT\"", FtsQuerySanitizer.toSafeMatchQuery("OR AND NOT"))
        assertEquals("\"NEAR/3\" \"alert\"", FtsQuerySanitizer.toSafeMatchQuery("(NEAR/3) ^alert:"))
    }

    @Test
    fun `unicode letters and digits are preserved while surrounding punctuation is stripped`() {
        assertEquals("\"café\" \"500\"", FtsQuerySanitizer.toSafeMatchQuery("«café», ₦500!"))
    }
}
