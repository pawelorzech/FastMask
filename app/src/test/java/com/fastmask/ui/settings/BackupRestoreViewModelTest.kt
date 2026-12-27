package com.fastmask.ui.settings

import com.fastmask.R
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.domain.model.AutoBackupRunOutcome
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupRunner
import com.fastmask.domain.repository.AutoBackupScheduler
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.SettingsBackupRepository
import com.fastmask.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackupRestoreViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun enableFlowWalksFolderThenPassphraseThenSchedulesAndRunsImmediateBackup() = runTest(mainDispatcherRule.dispatcher) {
        val settingsRepo = FakeAutoBackupSettingsRepo()
        val passphraseStore = FakeAutoBackupPassphraseStore()
        val scheduler = RecordingScheduler()
        val runner = RecordingRunner()
        val notifier = RecordingNotifier()
        val viewModel = BackupRestoreViewModel(
            sessionRepository = FakeSessionRepo(Session.ACCOUNT),
            autoBackupSettingsRepository = settingsRepo,
            autoBackupPassphraseStore = passphraseStore,
            autoBackupScheduler = scheduler,
            autoBackupRunner = runner,
            autoBackupAlertNotifier = notifier,
            settingsBackupRepository = FakeManualBackupRepo(),
        )

        val events = mutableListOf<BackupRestoreEvent>()
        val stateJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        val eventJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }
        advanceUntilIdle()

        // 1. Toggle ON without folder -> prompts SAF folder picker.
        viewModel.onAction(BackupRestoreAction.ToggleAutoBackup(true))
        advanceUntilIdle()
        assertEquals(listOf(BackupRestoreEvent.LaunchChooseFolder), events)
        assertFalse(settingsRepo.currentConfig().enabled)

        // 2. Folder chosen without passphrase -> opens set-passphrase dialog.
        viewModel.onAction(BackupRestoreAction.FolderSelected("content://tree/backups", "FastMask Backups"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.showAutoPassphraseDialog)
        assertFalse(viewModel.uiState.value.isChangingAutoPassphrase)

        // 3. Passphrase submitted -> saves passphrase, enables auto backups, schedules WorkManager, runs immediate backup.
        viewModel.onAction(BackupRestoreAction.SubmitAutoPassphrase("my-secret-passphrase".toCharArray()))
        advanceUntilIdle()

        assertTrue(settingsRepo.currentConfig().enabled)
        assertTrue(passphraseStore.hasPassphrase())
        assertEquals(listOf(AutoBackupFrequency.EVERY_TWO_DAYS), scheduler.scheduled)
        assertEquals(1, runner.runCount)
        assertEquals(
            BackupRestoreEvent.ShowSnackbar(R.string.auto_backup_saved_snackbar),
            events.last(),
        )

        // 4. Changing frequency while enabled reschedules WorkManager.
        viewModel.onAction(BackupRestoreAction.SelectFrequency(AutoBackupFrequency.DAILY))
        advanceUntilIdle()
        assertEquals(listOf(AutoBackupFrequency.EVERY_TWO_DAYS, AutoBackupFrequency.DAILY), scheduler.scheduled)

        // 5. Toggling OFF disables, cancels schedule, and cancels failure alert.
        viewModel.onAction(BackupRestoreAction.ToggleAutoBackup(false))
        advanceUntilIdle()
        assertFalse(settingsRepo.currentConfig().enabled)
        assertEquals(1, scheduler.cancelCount)
        assertEquals(1, notifier.cancelCount)

        stateJob.cancel()
        eventJob.cancel()
    }

    @Test
    fun folderRecoveryAfterPermissionLostTriggersImmediateRetry() = runTest {
        val settingsRepo = FakeAutoBackupSettingsRepo(
            AutoBackupConfig(
                enabled = true,
                folderUri = "content://tree/old",
                folderDisplayName = "Old",
                hasPassphrase = true,
                lastFailureReason = AutoBackupFailureReason.FOLDER_PERMISSION_LOST,
            ),
        )
        val runner = RecordingRunner()
        val viewModel = BackupRestoreViewModel(
            sessionRepository = FakeSessionRepo(Session.ACCOUNT),
            autoBackupSettingsRepository = settingsRepo,
            autoBackupPassphraseStore = FakeAutoBackupPassphraseStore(initiallySet = true),
            autoBackupScheduler = RecordingScheduler(),
            autoBackupRunner = runner,
            autoBackupAlertNotifier = RecordingNotifier(),
            settingsBackupRepository = FakeManualBackupRepo(),
        )

        val stateJob = backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()

        viewModel.onAction(BackupRestoreAction.FolderSelected("content://tree/new", "Documents/FastMask"))
        advanceUntilIdle()

        assertEquals("Documents/FastMask", settingsRepo.currentConfig().folderDisplayName)
        assertEquals(1, runner.runCount)
        stateJob.cancel()
    }

    private class FakeSessionRepo(initial: Session) : SessionRepository {
        private val _session = MutableStateFlow(initial)
        override val session: StateFlow<Session> = _session
        override val accountGeneration: Long = 1L
        override val tutorialCompleted: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun current(): Session = _session.value
        override suspend fun currentSnapshot(): SessionSnapshot = SessionSnapshot(_session.value, accountGeneration)
        override suspend fun runIfCurrentAccount(expectedGeneration: Long, action: suspend () -> Unit): Boolean {
            if (_session.value != Session.ACCOUNT || accountGeneration != expectedGeneration) return false
            action()
            return true
        }
        override suspend fun signIn(token: String): Result<Unit> = Result.success(Unit)
        override suspend fun enterDemo() { _session.value = Session.DEMO }
        override suspend fun signOut() { _session.value = Session.SIGNED_OUT }
        override suspend fun completeTutorial() = Unit
    }

    private class FakeAutoBackupSettingsRepo(
        initial: AutoBackupConfig = AutoBackupConfig(),
    ) : AutoBackupSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val config: Flow<AutoBackupConfig> = state
        override suspend fun currentConfig(): AutoBackupConfig = state.value
        override suspend fun setEnabled(enabled: Boolean) { state.value = state.value.copy(enabled = enabled) }
        override suspend fun setFolder(uri: String, displayName: String) {
            state.value = state.value.copy(folderUri = uri, folderDisplayName = displayName)
        }
        override suspend fun clearFolder() {
            state.value = state.value.copy(folderUri = null, folderDisplayName = null)
        }
        override suspend fun setFrequency(frequency: AutoBackupFrequency) {
            state.value = state.value.copy(frequency = frequency)
        }
        override suspend fun setRetention(retention: AutoBackupRetention) {
            state.value = state.value.copy(retention = retention)
        }
        override suspend fun recordSuccess(epochMs: Long, pinnedCount: Int, watchedCount: Int) {
            state.value = state.value.copy(
                lastBackupEpochMs = epochMs,
                lastBackupPinnedCount = pinnedCount,
                lastBackupWatchedCount = watchedCount,
                lastFailureReason = null,
            )
        }
        override suspend fun recordFailure(reason: AutoBackupFailureReason, epochMs: Long) {
            state.value = state.value.copy(lastFailureReason = reason, lastFailureEpochMs = epochMs)
        }
        override suspend fun clearFailure() { state.value = state.value.copy(lastFailureReason = null) }
        override suspend fun clearAll() { state.value = AutoBackupConfig() }
    }

    private class FakeAutoBackupPassphraseStore(initiallySet: Boolean = false) : AutoBackupPassphraseStore {
        private val _flow = MutableStateFlow(initiallySet)
        override val hasPassphraseFlow: Flow<Boolean> = _flow
        override fun savePassphrase(passphrase: CharArray): Boolean {
            passphrase.fill('\u0000')
            _flow.value = true
            return true
        }
        override fun readPassphrase(): CharArray? = if (_flow.value) "passphrase".toCharArray() else null
        override fun hasPassphrase(): Boolean = _flow.value
        override fun clearPassphrase() { _flow.value = false }
    }

    private class RecordingScheduler : AutoBackupScheduler {
        val scheduled = mutableListOf<AutoBackupFrequency>()
        var cancelCount = 0
        override fun schedule(frequency: AutoBackupFrequency) { scheduled += frequency }
        override fun cancel() { cancelCount++ }
    }

    private class RecordingRunner : AutoBackupRunner {
        var runCount = 0
        override suspend fun runBackup(requireEnabled: Boolean): AutoBackupRunOutcome {
            runCount++
            return AutoBackupRunOutcome.Success(createdAtEpochMs = 1_798_099_200_000L, pinnedCount = 5, watchedCount = 2)
        }
    }

    private class RecordingNotifier : AutoBackupAlertNotifier {
        var cancelCount = 0
        override fun showBackupFailed(reason: AutoBackupFailureReason): Boolean = true
        override fun cancelFailureAlert() { cancelCount++ }
    }

    private class FakeManualBackupRepo : SettingsBackupRepository {
        override suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray> = Result.success(byteArrayOf())
        override fun hasValidEnvelopeHeader(bytes: ByteArray): Boolean = false
        override suspend fun decryptBackup(bytes: ByteArray, passphrase: CharArray): BackupDecryptResult =
            BackupDecryptResult.InvalidFormat
        override suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult =
            BackupRestoreResult.Restored
    }
}
