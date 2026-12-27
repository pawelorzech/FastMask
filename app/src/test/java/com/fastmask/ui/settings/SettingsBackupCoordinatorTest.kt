package com.fastmask.ui.settings

import com.fastmask.R
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.PortableSettingsSnapshot
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.WatchInterval
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSettingsBackupRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsBackupCoordinatorTest {

    @Test
    fun `account change during confirm refreshes preview sheet and requires fresh consent`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val sessions = FakeSessionRepository(initial = Session.ACCOUNT)
        val events = mutableListOf<SettingsEvent>()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = sessions,
            scope = this,
            sendEvent = { events += it },
        )

        val prefs = PortableSettingsSnapshot(
            accent = Accent.PLUM,
            sort = MaskSort.DEFAULT,
            swipeStartToEnd = SwipeAction.DEFAULT_START_TO_END,
            swipeEndToStart = SwipeAction.DEFAULT_END_TO_START,
            widgetShowAddresses = true,
            watchCheckInterval = WatchInterval.ONE_HOUR,
            language = null,
        )
        val previewA = DecryptedBackup(
            summary = BackupSummary(
                createdAtEpochMs = 1_798_099_200_000L,
                pinnedCount = 2,
                watchedCount = 1,
                preferencesCount = 8,
                isDifferentAccount = false,
            ),
            preferences = prefs,
            pinnedOwnerHash = "owner-a",
            pinnedIds = setOf("mask-1", "mask-2"),
            watchedOwnerHash = "owner-a",
            watchedWatermarks = mapOf("mask-1" to 100L),
            previewAccountGeneration = 0L,
        )
        val refreshedForB = DecryptedBackup(
            summary = previewA.summary.copy(isDifferentAccount = true),
            preferences = prefs,
            pinnedOwnerHash = "owner-a",
            pinnedIds = setOf("mask-1", "mask-2"),
            watchedOwnerHash = "owner-a",
            watchedWatermarks = mapOf("mask-1" to 100L),
            previewAccountGeneration = 1L,
        )

        repo.decryptResult = BackupDecryptResult.Success(previewA)
        repo.restoreResult = BackupRestoreResult.AccountChanged(refreshedForB)

        coordinator.onRestoreFileLoaded("backup.fastmask-backup", "FMBK-bytes".toByteArray())
        coordinator.onSubmitRestorePassphrase("secret-pass".toCharArray())
        advanceUntilIdle()

        assertTrue(coordinator.state.value.showRestorePreviewSheet)
        assertFalse(coordinator.state.value.restorePreviewSummary!!.isDifferentAccount)
        assertEquals(RestoreMode.MERGE, coordinator.state.value.restoreSelectedMode)

        // First confirm hits AccountChanged -> preview stays open, updated to different-account warning.
        coordinator.onConfirmRestore()
        advanceUntilIdle()

        assertTrue(coordinator.state.value.showRestorePreviewSheet)
        assertTrue(coordinator.state.value.restorePreviewSummary!!.isDifferentAccount)
        assertEquals(RestoreMode.PREFERENCES_ONLY, coordinator.state.value.restoreSelectedMode)
        assertFalse(coordinator.state.value.restoreApplying)
        assertFalse(coordinator.state.value.restoreInFlight)
        assertEquals(listOf(SettingsEvent.ShowSnackbar(R.string.restore_account_changed_snackbar)), events)

        // User gives fresh consent -> applies PREFERENCES_ONLY with the refreshed backup and closes sheet.
        repo.restoreResult = BackupRestoreResult.Restored
        coordinator.onConfirmRestore()
        advanceUntilIdle()

        assertEquals(RestoreMode.PREFERENCES_ONLY, repo.lastRestoreMode)
        assertEquals(1L, repo.lastRestoredBackup?.previewAccountGeneration)
        assertNull(coordinator.state.value.restorePreviewSummary)
        assertEquals(
            listOf(
                SettingsEvent.ShowSnackbar(R.string.restore_account_changed_snackbar),
                SettingsEvent.ShowSnackbar(R.string.restore_completed_snackbar),
            ),
            events,
        )
    }

    @Test
    fun `a failed backup discards the document the picker created`() = runTest {
        val repo = FakeSettingsBackupRepository().apply { createResult = Result.failure(IllegalStateException()) }
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = {},
        )
        val discards = mutableListOf<Boolean>()

        coordinator.onRequestBackup()
        coordinator.onSubmitBackupPassphrase("secret-pass".toCharArray())
        coordinator.onBackupDestinationSelected(writeBytes = { true }, discard = { discards += it })
        advanceUntilIdle()

        assertEquals(listOf(true), discards)
    }

    @Test
    fun `missing pending passphrase after process recreation re-prompts and writes directly to picked destination`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val events = mutableListOf<SettingsEvent>()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = { events += it },
        )
        val discards = mutableListOf<Boolean>()
        var writtenBytes: ByteArray? = null

        coordinator.onBackupDestinationSelected(
            writeBytes = { bytes ->
                writtenBytes = bytes
                true
            },
            discard = { discards += it },
        )
        advanceUntilIdle()

        assertTrue(coordinator.state.value.showBackupPassphraseDialog)
        assertTrue(discards.isEmpty())
        assertTrue(events.isEmpty())

        coordinator.onSubmitBackupPassphrase("recovered-pass".toCharArray())
        advanceUntilIdle()

        assertFalse(coordinator.state.value.showBackupPassphraseDialog)
        assertFalse(coordinator.state.value.backupInFlight)
        assertTrue(writtenBytes != null)
        assertTrue(discards.isEmpty())
        assertEquals(listOf(SettingsEvent.ShowSnackbar(R.string.backup_saved_snackbar)), events)
    }

    @Test
    fun `dismissing re-prompted backup passphrase dialog discards empty document`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val events = mutableListOf<SettingsEvent>()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = { events += it },
        )
        val discards = mutableListOf<Boolean>()

        coordinator.onBackupDestinationSelected(writeBytes = { true }, discard = { discards += it })
        assertTrue(coordinator.state.value.showBackupPassphraseDialog)

        coordinator.onDismissBackupPassphraseDialog()
        advanceUntilIdle()

        assertFalse(coordinator.state.value.showBackupPassphraseDialog)
        assertEquals(listOf(true), discards)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `clearing coordinator discards pending backup destination`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = {},
        )
        val discards = mutableListOf<Boolean>()

        coordinator.onBackupDestinationSelected(writeBytes = { true }, discard = { discards += it })
        coordinator.clear()
        advanceUntilIdle()

        assertEquals(listOf(true), discards)
    }

    @Test
    fun `restore file selection tracks restoreInFlight blocks concurrent requests and opens passphrase dialog`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val events = mutableListOf<SettingsEvent>()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = { events += it },
        )
        val pendingRead = CompletableDeferred<Pair<String, ByteArray>?>()

        coordinator.handleAction(SettingsAction.RestoreFileSelected { pendingRead.await() })
        assertTrue(coordinator.state.value.restoreInFlight)

        // Concurrent backup or restore taps stay blocked while file read is in flight.
        coordinator.onRequestBackup()
        coordinator.onRequestRestore()
        assertFalse(coordinator.state.value.showBackupPassphraseDialog)
        assertTrue(events.isEmpty())

        pendingRead.complete("backup.fastmask-backup" to "FMBK-bytes".toByteArray())
        advanceUntilIdle()

        assertFalse(coordinator.state.value.restoreInFlight)
        assertEquals("backup.fastmask-backup", coordinator.state.value.restorePassphraseFileName)
    }

    @Test
    fun `restore file selection read failure clears restoreInFlight and shows error snackbar`() = runTest {
        val repo = FakeSettingsBackupRepository()
        val events = mutableListOf<SettingsEvent>()
        val coordinator = SettingsBackupCoordinator(
            backupRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            scope = this,
            sendEvent = { events += it },
        )

        coordinator.handleAction(SettingsAction.RestoreFileSelected { null })
        advanceUntilIdle()

        assertFalse(coordinator.state.value.restoreInFlight)
        assertNull(coordinator.state.value.restorePassphraseFileName)
        assertEquals(listOf(SettingsEvent.ShowSnackbar(R.string.restore_error_read_failed)), events)

        coordinator.handleAction(SettingsAction.RestoreFileSelected { throw IOException("read error") })
        advanceUntilIdle()

        assertFalse(coordinator.state.value.restoreInFlight)
        assertEquals(
            listOf(
                SettingsEvent.ShowSnackbar(R.string.restore_error_read_failed),
                SettingsEvent.ShowSnackbar(R.string.restore_error_read_failed),
            ),
            events,
        )
    }
}
