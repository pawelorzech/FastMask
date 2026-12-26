package com.fastmask.data.diagnostics

import androidx.datastore.preferences.core.edit
import com.fastmask.data.api.JmapException
import com.fastmask.domain.diagnostics.LocalErrorFormatter
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.testutil.FakePreferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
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
        deleteFile: (File) -> Boolean = { it.delete() },
    ): LocalErrorLogStore = LocalErrorLogStore(
        dataStore = dataStore,
        logFile = logFile,
        ioDispatcher = StandardTestDispatcher(scope.testScheduler),
        appScope = scope,
        nowEpochMs = clock,
        deleteFile = deleteFile,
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
    fun `records allowlisted entries to disk when enabled and reloads across instances`() = runTest {
        val dataStore = FakePreferencesDataStore()
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(dataStore = dataStore, logFile = logFile, scope = this)

        store.setEnabled(true)
        assertTrue(store.enabled.first())

        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            throwable = ServerErrorException(
                RuntimeException("Failed for alice@example.com with Bearer secret_xyz_123 and my unlabeled recovery phrase"),
            ),
            httpStatusOverride = 503,
        )

        assertTrue(logFile.exists())
        val rawFileContents = logFile.readText()
        assertFalse(rawFileContents.contains("alice@example.com"))
        assertFalse(rawFileContents.contains("secret_xyz_123"))
        assertFalse(rawFileContents.contains("unlabeled recovery phrase"))

        val entries = store.entries.first()
        assertEquals(1, entries.size)
        assertEquals(LocalErrorSubsystem.SYNC, entries.first().subsystem)
        assertEquals(503, entries.first().httpStatus)
        assertEquals("Server unavailable", entries.first().category)
        assertEquals("ServerErrorException", entries.first().exceptionClass)
        assertEquals("Upstream JMAP endpoint returned HTTP 503", entries.first().message)

        // A fresh instance reading the same file should load the persisted entries.
        val reloaded = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        val reloadedEntries = reloaded.entries.first()
        assertEquals(1, reloadedEntries.size)
        assertEquals(entries.first().id, reloadedEntries.first().id)
    }

    @Test
    fun `never persists arbitrary throwable messages or parser response snippets`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)
        store.setEnabled(true)

        val secretPhrase = "my private recovery phrase 8841"
        val snippetSecret = "vault-backup-code-9921"
        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Update masked email",
            throwable = JmapException(
                message = "Failed to update: invalidProperties - Notes must not contain $secretPhrase",
                errorType = "invalidProperties",
            ),
        )
        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Mask list sync",
            throwable = JmapException(
                message = "JMAP Error: custom-$secretPhrase",
                errorType = "custom-$secretPhrase",
            ),
        )
        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Mask list sync",
            throwable = SerializationException("Unexpected JSON token at offset 42: {\"raw\":\"$snippetSecret\"}"),
        )

        val rawDisk = logFile.readText()
        val entries = store.entries.first()
        val exported = LocalErrorFormatter.formatForSupport(entries, appVersion = "1.0.0")

        assertFalse(rawDisk.contains(secretPhrase))
        assertFalse(rawDisk.contains(snippetSecret))
        assertFalse(exported.contains(secretPhrase))
        assertFalse(exported.contains(snippetSecret))

        assertEquals(3, entries.size)
        assertEquals("Unexpected response format from server", entries[0].message)
        assertEquals("Invalid response", entries[0].category)
        assertEquals("Fastmail rejected the JMAP request", entries[1].message)
        assertEquals("Fastmail rejected the JMAP request (invalidProperties)", entries[2].message)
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

    @Test
    fun `enqueued recordAsync before clear is dropped when dispatcher runs`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)
        store.setEnabled(true)

        store.recordAsync(
            subsystem = LocalErrorSubsystem.QUICK_MASK,
            source = "Quick Mask action",
            throwable = IOException("Timed out"),
        )

        // Clear immediately before the queued recordAsync coroutine is dispatched.
        store.clear()
        runCurrent()

        assertFalse(logFile.exists())
        assertTrue(store.entries.first().isEmpty())
    }

    @Test
    fun `enqueued recordAsync before disable and re-enable is dropped when dispatcher runs`() = runTest {
        val logFile = File(temp.root, "local_error_logs.json")
        val store = createStore(logFile = logFile, scope = this)
        store.setEnabled(true)

        store.recordAsync(
            subsystem = LocalErrorSubsystem.QUICK_MASK,
            source = "Quick Mask action",
            throwable = IOException("Timed out"),
        )

        // Disable and re-enable before the queued coroutine dispatches.
        store.setEnabled(false)
        store.setEnabled(true)
        runCurrent()

        assertFalse(logFile.exists())
        assertTrue(store.entries.first().isEmpty())
    }

    @Test
    fun `cold start with persisted disabled and seeded leftover files fails closed and purges`() = runTest {
        val dataStore = FakePreferencesDataStore()
        val logFile = File(temp.root, "local_error_logs.json")
        val tmpFile = File(temp.root, "local_error_logs.json.tmp")

        // Seed previous session's log file while enabled, then simulate an interrupted disable
        // where enabled=false was committed to DataStore before the files were deleted.
        val previousStore = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        previousStore.setEnabled(true)
        previousStore.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Mask list sync",
            throwable = IOException("offline"),
        )
        assertTrue(logFile.exists())
        val seededJson = logFile.readText()
        tmpFile.writeText(seededJson)
        dataStore.edit { prefs -> prefs[LocalErrorLogStore.ENABLED_KEY] = false }

        // Cold start: entries must never load or expose the retained file and must purge both files.
        val coldStore = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        assertFalse(coldStore.enabled.first())
        assertTrue(coldStore.entries.first().isEmpty())
        assertFalse(logFile.exists())
        assertFalse(tmpFile.exists())
    }

    @Test
    fun `re-enabling after cold start with leftover files deletes them instead of reloading`() = runTest {
        val dataStore = FakePreferencesDataStore()
        val logFile = File(temp.root, "local_error_logs.json")
        val tmpFile = File(temp.root, "local_error_logs.json.tmp")

        val previousStore = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        previousStore.setEnabled(true)
        previousStore.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Mask list sync",
            throwable = IOException("offline"),
        )
        tmpFile.writeText(logFile.readText())
        dataStore.edit { prefs -> prefs[LocalErrorLogStore.ENABLED_KEY] = false }

        // Cold start and immediately re-enable without collecting entries first.
        val coldStore = createStore(dataStore = dataStore, logFile = logFile, scope = this)
        coldStore.setEnabled(true)

        assertTrue(coldStore.enabled.first())
        assertFalse(logFile.exists())
        assertFalse(tmpFile.exists())
        assertTrue(coldStore.entries.first().isEmpty())
    }

    @Test
    fun `delete failure on disable keeps purge pending, fails closed, and retries on recovery`() = runTest {
        val dataStore = FakePreferencesDataStore()
        val logFile = File(temp.root, "local_error_logs.json")
        var allowDelete = false
        val store = createStore(
            dataStore = dataStore,
            logFile = logFile,
            scope = this,
            deleteFile = { file -> if (allowDelete) file.delete() else false },
        )
        store.setEnabled(true)
        store.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "Mask list sync",
            throwable = IOException("offline"),
        )
        assertTrue(logFile.exists())

        // Disable fails deletion: must throw, mark disabled + purge pending, and expose nothing.
        val disableError = runCatching { store.setEnabled(false) }.exceptionOrNull()
        assertTrue(disableError is IOException)
        assertFalse(store.enabled.first())
        assertTrue(store.entries.first().isEmpty())
        assertTrue(logFile.exists())

        // Re-enabling while leftover file still cannot be deleted must fail closed.
        val reEnableError = runCatching { store.setEnabled(true) }.exceptionOrNull()
        assertTrue(reEnableError is IOException)
        assertFalse(store.enabled.first())
        assertTrue(store.entries.first().isEmpty())

        // Once deletion succeeds, cold-start re-enable deletes the leftover file and starts clean.
        allowDelete = true
        val recoveredStore = createStore(
            dataStore = dataStore,
            logFile = logFile,
            scope = this,
            deleteFile = { file -> file.delete() },
        )
        recoveredStore.setEnabled(true)
        assertTrue(recoveredStore.enabled.first())
        assertFalse(logFile.exists())
        assertTrue(recoveredStore.entries.first().isEmpty())
    }
}

