package com.fastmask.ui.list

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressWrapTest {

    private fun visible(s: String) = s.replace(WORD_JOINER.toString(), "")

    @Test
    fun `display text reads exactly like the local part`() {
        listOf("sharp.flame138", "my_site-x.y", "nodomain", "sharp…138").forEach {
            assertEquals(it, visible(joinedLocal(it)))
        }
    }

    @Test
    fun `punctuation and ellipsis in the local part are glued with word joiners`() {
        val display = joinedLocal("my_site-x.y…z")
        Regex("[._\\-…]").findAll(display).forEach { m ->
            assertEquals(WORD_JOINER, display[m.range.first - 1])
            assertEquals(WORD_JOINER, display[m.range.first + 1])
        }
    }

    @Test
    fun `alphanumeric local part needs no word joiners`() {
        assertEquals("plain123", joinedLocal("plain123"))
    }
}
