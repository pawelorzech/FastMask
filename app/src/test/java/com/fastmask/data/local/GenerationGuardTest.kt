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

    @Test
    fun `reverse-completing patches for different records both claim`() {
        val guard = GenerationGuard()
        val maskA = guard.nextTicket()
        val maskB = guard.nextTicket()

        assertTrue(guard.claimRecordWrite("m2", maskB))
        assertTrue(guard.claimRecordWrite("m1", maskA))
    }

    @Test
    fun `reverse-completing patches for the same record drop the older one`() {
        val guard = GenerationGuard()
        val older = guard.nextTicket()
        val newer = guard.nextTicket()

        assertTrue(guard.claimRecordWrite("m1", newer))
        assertFalse(guard.claimRecordWrite("m1", older))
    }

    @Test
    fun `an older full refresh does not overwrite a newer record patch`() {
        val guard = GenerationGuard()
        val refresh = guard.nextTicket()
        val patch = guard.nextTicket()

        assertTrue(guard.claimRecordWrite("m1", patch))
        assertFalse(guard.claimWrite(refresh))
    }

    @Test
    fun `an older record patch does not overwrite a newer full refresh`() {
        val guard = GenerationGuard()
        val patch = guard.nextTicket()
        val refresh = guard.nextTicket()

        assertTrue(guard.claimWrite(refresh))
        assertFalse(guard.claimRecordWrite("m1", patch))
    }
}
