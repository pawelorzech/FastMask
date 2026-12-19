package com.fastmask.data.crash

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import com.fastmask.testutil.FakeCrashReporter
import com.fastmask.testutil.FakePreferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException

/** Ordering and fallback guarantees of [CrashReporting] that a plain sequential test cannot see. */
class CrashReportingRaceTest {
    private val crashKey = booleanPreferencesKey("crash_reporting_enabled")
    private val reporter = FakeCrashReporter()

    /** A store whose read snapshots the current value, then waits for [gate] before delivering it. */
    private class SlowReadStore(
        private val inner: FakePreferencesDataStore,
        private val gate: CompletableDeferred<Unit>,
    ) : DataStore<Preferences> {
        override val data: Flow<Preferences> =
            flow {
                val snapshot = inner.snapshot()
                gate.await()
                emit(snapshot)
            }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = inner.updateData(transform)
    }

    @Test
    fun `a slow startup read cannot overwrite a choice made while it was in flight`() =
        runTest {
            val inner = FakePreferencesDataStore()
            val gate = CompletableDeferred<Unit>()
            val crash = CrashReporting(SlowReadStore(inner, gate), reporter, isDebugBuild = false)

            launch { crash.applyAtStartup() }
            runCurrent() // startup is now parked on the read, holding the old value
            launch { crash.setEnabled(false) }
            runCurrent()
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "the user's opt-out must be the last word the SDK hears",
                listOf("collection=true", "collection=false", "delete"),
                reporter.calls,
            )
            assertEquals(false, inner.snapshot()[crashKey])
        }

    @Test
    fun `a transient read failure keeps showing a known opt-out`() =
        runTest {
            val store = FakePreferencesDataStore(preferencesOf(crashKey to false))
            val crash = CrashReporting(store, reporter, isDebugBuild = false)

            assertFalse(crash.enabled.first())
            store.readFailure = IOException("transient")

            assertFalse(
                "an unreadable store must not flip a known opt-out back to enabled",
                crash.enabled.first(),
            )
        }
}
