package com.fastmask.data.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationGuardTest {

    @Test
    fun `an older request finishing after a newer one does not overwrite it`() {
        val guard = GenerationGuard()
        val slow = guard.nextTicket()
        val fast = guard.nextTicket()

        assertTrue(guard.claimWrite(fast))
        assertFalse(guard.claimWrite(slow))
    }

    @Test
    fun `requests finishing in start order each write`() {
        val guard = GenerationGuard()
        val first = guard.nextTicket()
        val second = guard.nextTicket()

        assertTrue(guard.claimWrite(first))
        assertTrue(guard.claimWrite(second))
    }

    @Test
    fun `a snapshot taken before a clear is no longer current`() {
        val guard = GenerationGuard()
        val snapshot = guard.current()

        guard.advance()

        assertFalse(guard.isCurrent(snapshot))
    }
}
