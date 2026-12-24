package com.fastmask.data.crash

import com.fastmask.testutil.FakeCrashReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GlitchtipReporterTest {

    @Test
    fun `GlitchTip runs only when the user allows reports and the build has a DSN`() {
        val dsn = "https://key@errors.orzech.me/1"
        assertTrue(GlitchtipReporter.shouldRun(enabled = true, dsn = dsn, debugBuild = false))
        assertFalse(GlitchtipReporter.shouldRun(enabled = false, dsn = dsn, debugBuild = false))
        assertFalse(GlitchtipReporter.shouldRun(enabled = true, dsn = "", debugBuild = false))
        assertFalse(GlitchtipReporter.shouldRun(enabled = true, dsn = "  ", debugBuild = false))
        assertFalse(GlitchtipReporter.shouldRun(enabled = true, dsn = dsn, debugBuild = true))
    }

    @Test
    fun `the composite reaches every backend even when the first one throws`() {
        val broken = FakeCrashReporter().apply { failure = IllegalStateException("no FirebaseApp") }
        val healthy = FakeCrashReporter()

        try {
            CompositeCrashReporter(broken, healthy).setCollectionEnabled(false)
            fail("the first failure must be rethrown")
        } catch (expected: IllegalStateException) {
            assertEquals("no FirebaseApp", expected.message)
        }

        assertEquals(listOf("collection=false"), healthy.calls)
    }

    @Test
    fun `the composite passes both switches on in order`() {
        val first = FakeCrashReporter()
        val second = FakeCrashReporter()

        CompositeCrashReporter(first, second).apply {
            setCollectionEnabled(false)
            deleteUnsentReports()
        }

        assertEquals(listOf("collection=false", "delete"), first.calls)
        assertEquals(listOf("collection=false", "delete"), second.calls)
    }
}
