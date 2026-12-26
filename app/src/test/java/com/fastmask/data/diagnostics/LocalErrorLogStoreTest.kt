package com.fastmask.data.diagnostics

import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.testutil.FakePreferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LocalErrorLogStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun createStore(
        dataStore: FakePreferencesDataStore = FakePreferencesDataStore(),
        logFile: File = File(temp.root, "local_error_logs.json"),
        scope: TestScope,
        clock: () -> Long = { 1_700_000_000_000L },
    ): LocalErrorLogStore = LocalErrorLogStore(
        dataStore = dataStore,
        logFile = logFile,
        ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        appScope = scope,
        nowEpochMs = clock,
    )

    @Test
    fun `defaults to disabled and writes nothing to disk when disabled`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)

        assertFalse(store.enabled.first())
        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            throwable = IOException("network error"),
        )

        assertFalse(logFile.exists())
        assertTrue(store.entries.first().isEmpty())
    }

    @Test
    fun `records redacted entries to disk when enabled and reloads across instances`() = runTest {
        val dataStore = FakePreferencesDataStore()
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(dataStore = dataStore, logFile = logFile, scope = this)

        store.setEnabled(true)
        assertTrue(store.enabled.first())

        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            throwable = ServerErrorException(
                RuntimeException("Failed for alice@example.com with Bearer secret_xyz_123"),
            ),
            httpStatusOverride = 503,
        )

        assertTrue(logFile.exists())
        val rawFileContents = logFile.readText()
        assertFalse(rawFileContents.contains("alice@example.com"))
        assertFalse(rawFileContents.contains("secret_xyz_123"))

        val entries = store.entries.first()
        assertEquals(1, entries.size)
        assertEquals(LocalErrorSubsystem.SYNC, entries.first().subsystem)
        assertEquals(503, entries.first().httpStatus)
        assertEquals("Server unavailable", entries.first().category)
        assertEquals("ServerErrorException", entries.first().exceptionClass)

        // A fresh instance reading the same file should load the persisted entries.
        val reloaded = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        val reloadedEntries = reloaded.entries.first()
        assertEquals(1, reloadedEntries.size)
        assertEquals(entries.first().id, reloadedEntries.first().id)
    }

    @Test
    fun `caps stored entries at 200 newest items`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        var tick = 1_700_000_000_000L
        val store = createStore(logFile = logFile, scope = this, clock = { tick++ })
        store.setEnabled(true)

        repeat(215) { index ->
            store.record(
                subsystem = LocalErrorSubsystem.WATCH,
                source = "Watch Sync",
                throwable = RateLimitedException("Rate limited"),
                messageOverride = "Error #$index",
            )
        }

        val entries = store.entries.first()
        assertEquals(LocalErrorLogStore.MAX_ENTRIES, entries.size)
        assertEquals("Error #214", entries.first().message)
        assertEquals("Error #15", entries.last().message)
    }

    @Test
    fun `disabling logging immediately deletes the local log file and clears entries`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)
        store.setEnabled(true)
        store.record(
            subsystem = LocalErrorSubsystem.BACKUP,
            source = "Backup Restore",
            throwable = IOException("Corrupt archive"),
        )
        assertTrue(logFile.exists())
        assertEquals(1, store.entries.first().size)

        store.setEnabled(false)

        assertFalse(store.enabled.first())
        assertFalse(logFile.exists())
        assertTrue(store.entries.first().isEmpty())
    }

    @Test
    fun `clear immediately deletes the local log file while keeping logging enabled`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)
        store.setEnabled(true)
        store.record(
            subsystem = LocalErrorSubsystem.QUICK_MASK,
            source = "Quick Mask",
            throwable = IOException("Timed out"),
        )
        assertTrue(logFile.exists())

        store.clear()

        assertTrue(store.enabled.first())
        assertFalse(logFile.exists())
        assertTrue(store.entries.first().isEmpty())
    }
}
