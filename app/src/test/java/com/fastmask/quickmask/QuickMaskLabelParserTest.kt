package com.fastmask.quickmask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuickMaskLabelParserTest {

    @Test
    fun `blank or null input returns null`() {
        assertNull(QuickMaskLabelParser.parse(null))
        assertNull(QuickMaskLabelParser.parse(""))
        assertNull(QuickMaskLabelParser.parse("   \t\n  "))
    }

    @Test
    fun `domain-only input populates normalized forDomain and leaves description unset`() {
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = null),
            QuickMaskLabelParser.parse("example.com"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://shop.example.com", description = null),
            QuickMaskLabelParser.parse("  https://shop.example.com/signup?ref=1  "),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = null),
            QuickMaskLabelParser.parse("example.com."),
        )
    }

    @Test
    fun `plain text input populates description and leaves forDomain unset`() {
        assertEquals(
            QuickMaskLabelInput(forDomain = null, description = "newsletter signup"),
            QuickMaskLabelParser.parse("newsletter signup"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = null, description = "coffee shop loyalty"),
            QuickMaskLabelParser.parse("  coffee shop loyalty  "),
        )
    }

    @Test
    fun `mixed input splits normalized forDomain and remaining note text`() {
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = "newsletter signup"),
            QuickMaskLabelParser.parse("example.com newsletter signup"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = "newsletter signup"),
            QuickMaskLabelParser.parse("example.com - newsletter signup"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = "newsletter signup"),
            QuickMaskLabelParser.parse("newsletter signup - example.com"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://example.com", description = "Sign up"),
            QuickMaskLabelParser.parse("Sign up: example.com"),
        )
        assertEquals(
            QuickMaskLabelInput(forDomain = "https://news.example.com", description = "weekly digest"),
            QuickMaskLabelParser.parse("weekly (https://news.example.com/list) digest"),
        )
    }
}
