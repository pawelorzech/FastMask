package com.fastmask.ui.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiddleTruncationTest {

    private val longA = "aleksandra_wisniewska_kowalczyk_newsletter_2026_listopad_wyprzed.k3fz"
    private val longB = "aleksandra_wisniewska_kowalczyk_newsletter_2026_listopad_wyprzed.k3fa"
    private fun upTo(n: Int): (String) -> Boolean = { it.length <= n }

    @Test
    fun `text that fits is left whole`() {
        assertEquals("warm.silk862", middleTruncated("warm.silk862", upTo(20)))
    }

    @Test
    fun `cut keeps the most text that fits, with the ellipsis in the middle`() {
        val cut = middleTruncated(longA, upTo(20))
        assertEquals(20, cut.length)
        assertTrue(cut.startsWith("aleksandr"))
        assertTrue(cut.endsWith("wyprzed.k3fz".takeLast(10)))
        assertEquals(1, cut.count { it == MIDDLE_ELLIPSIS })
    }

    @Test
    fun `masks sharing a long prefix stay distinguishable`() {
        assertNotEquals(middleTruncated(longA, upTo(16)), middleTruncated(longB, upTo(16)))
    }

    @Test
    fun `the extra kept character goes to the end`() {
        assertEquals("ab…xyz", middleCut("abcdefxyz", 5))
    }

    @Test
    fun `nothing fits leaves just the ellipsis`() {
        assertEquals(MIDDLE_ELLIPSIS.toString(), middleTruncated(longA) { it.length <= 1 })
    }
}
