package com.fastmask.ui.settings

import com.fastmask.R
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Coordinates the multi-step encrypted backup & restore UI flows for [SettingsViewModel].
 *
 * Keeps transient passphrases (`CharArray`) and encrypted archive bytes strictly in memory
 * and zeroes them on completion, cancellation, or ViewModel teardown.
 */
internal class SettingsBackupCoordinator(
    private val backupRepository: SettingsBackupRepository,
    private val sessionRepository: SessionRepository,
    private val scope: CoroutineScope,
    private val sendEvent: suspend (SettingsEvent) -> Unit,
) {
    private val _state = MutableStateFlow(BackupRestoreUiState())
    val state: StateFlow<BackupRestoreUiState> = _state.asStateFlow()

    private class PendingBackupDestination(
        val writeBytes: suspend (ByteArray) -> Boolean,
        val discard: suspend (onlyIfEmpty: Boolean) -> Unit,
    )

    private var pendingBackupPassphrase: CharArray? = null
    private var pendingBackupDestination: PendingBackupDestination? = null
    private var pendingRestoreBytes: ByteArray? = null
    private var pendingRestoreFileName: String? = null
    private var pendingDecryptedBackup: DecryptedBackup? = null

    fun handleAction(action: SettingsAction): Boolean {
        when (action) {
            SettingsAction.RequestBackup -> onRequestBackup()
            SettingsAction.DismissBackupPassphraseDialog -> onDismissBackupPassphraseDialog()
            is SettingsAction.SubmitBackupPassphrase -> onSubmitBackupPassphrase(action.passphrase)
            is SettingsAction.BackupDestinationSelected ->
                onBackupDestinationSelected(action.writeBytes, action.discard)
            SettingsAction.BackupDestinationCancelled -> onBackupDestinationCancelled()
            SettingsAction.RequestRestore -> onRequestRestore()
            is SettingsAction.RestoreFileSelected -> onRestoreFileSelected(action.readFile)
            is SettingsAction.RestoreFileLoaded -> onRestoreFileLoaded(action.fileName, action.bytes)
            SettingsAction.RestoreFileReadFailed -> onRestoreFileReadFailed()
            SettingsAction.DismissRestorePassphraseDialog -> onDismissRestorePassphraseDialog()
            is SettingsAction.SubmitRestorePassphrase -> onSubmitRestorePassphrase(action.passphrase)
            is SettingsAction.SelectRestoreMode -> onSelectRestoreMode(action.mode)
            SettingsAction.ConfirmRestore -> onConfirmRestore()
            SettingsAction.DismissRestorePreview -> onDismissRestorePreview()
            else -> return false
        }
        return true
    }

    fun onRequestBackup() {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        if (_state.value.backupInFlight || _state.value.restoreInFlight) return
        clearPendingBackupPassphrase()
        discardPendingBackupDestination()
        _state.update { it.copy(showBackupPassphraseDialog = true) }
    }

    fun onDismissBackupPassphraseDialog() {
        clearPendingBackupPassphrase()
        discardPendingBackupDestination()
        _state.update { it.copy(showBackupPassphraseDialog = false) }
    }

    fun onSubmitBackupPassphrase(passphrase: CharArray) {
        if (passphrase.size < MIN_BACKUP_PASSPHRASE_LENGTH) {
            passphrase.fill('\u0000')
            return
        }
        clearPendingBackupPassphrase()
        _state.update { it.copy(showBackupPassphraseDialog = false) }
        val destination = pendingBackupDestination
        if (destination != null) {
            pendingBackupDestination = null
            if (_state.value.backupInFlight || _state.value.restoreInFlight || sessionRepository.session.value != Session.ACCOUNT) {
                passphrase.fill('\u0000')
                scope.launch(NonCancellable) { runSuspendCatching { destination.discard(true) } }
                return
            }
            writeEncryptedBackup(passphrase, destination)
            return
        }
        pendingBackupPassphrase = passphrase
        scope.launch {
            sendEvent(SettingsEvent.LaunchCreateBackupFile(suggestedBackupFileName()))
        }
    }

    fun onBackupDestinationCancelled() {
        clearPendingBackupPassphrase()
        discardPendingBackupDestination()
    }

    fun onBackupDestinationSelected(
        writeBytes: suspend (ByteArray) -> Boolean,
        discard: suspend (onlyIfEmpty: Boolean) -> Unit = {},
    ) {
        val passphrase = pendingBackupPassphrase
        pendingBackupPassphrase = null
        val destination = PendingBackupDestination(writeBytes, discard)
        if (_state.value.backupInFlight || _state.value.restoreInFlight || sessionRepository.session.value != Session.ACCOUNT) {
            passphrase?.fill('\u0000')
            scope.launch(NonCancellable) { runSuspendCatching { destination.discard(true) } }
            return
        }
        if (passphrase == null) {
            // Process death behind CreateDocument cleared the in-memory passphrase; keep the
            // destination and re-prompt instead of discarding the picked document.
            discardPendingBackupDestination()
            pendingBackupDestination = destination
            _state.update { it.copy(showBackupPassphraseDialog = true) }
            return
        }
        discardPendingBackupDestination()
        writeEncryptedBackup(passphrase, destination)
    }

    private fun writeEncryptedBackup(passphrase: CharArray, destination: PendingBackupDestination) {
        _state.update { it.copy(backupInFlight = true) }
        scope.launch {
            try {
                val encrypted = backupRepository.createEncryptedBackup(passphrase)
                val bytes = encrypted.getOrNull()
                val written = bytes != null && runCatching { destination.writeBytes(bytes) }.getOrDefault(false)
                val messageRes = if (written) {
                    R.string.backup_saved_snackbar
                } else {
                    R.string.backup_failed_snackbar
                }
                // Without bytes nothing was written, so an existing file the user picked stays.
                if (!written) runSuspendCatching { destination.discard(bytes == null) }
                sendEvent(SettingsEvent.ShowSnackbar(messageRes))
            } finally {
                passphrase.fill('\u0000')
                _state.update { it.copy(backupInFlight = false) }
            }
        }
    }

    fun onRequestRestore() {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        if (_state.value.backupInFlight || _state.value.restoreInFlight) return
        scope.launch {
            sendEvent(SettingsEvent.LaunchOpenBackupFile)
        }
    }

    fun onRestoreFileSelected(readFile: suspend () -> Pair<String, ByteArray>?) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        if (_state.value.backupInFlight || _state.value.restoreInFlight) return
        _state.update { it.copy(restoreInFlight = true) }
        scope.launch {
            val loaded = try {
                runSuspendCatching { readFile() }.getOrNull()
            } finally {
                _state.update { it.copy(restoreInFlight = false) }
            }
            if (loaded != null) {
                onRestoreFileLoaded(loaded.first, loaded.second)
            } else {
                onRestoreFileReadFailed()
            }
        }
    }

    fun onRestoreFileReadFailed() {
        clearPendingRestoreData()
        scope.launch {
            sendEvent(SettingsEvent.ShowSnackbar(R.string.restore_error_read_failed))
        }
    }

    fun onRestoreFileLoaded(fileName: String, bytes: ByteArray) {
        clearPendingRestoreData()
        if (!backupRepository.hasValidEnvelopeHeader(bytes)) {
            bytes.fill(0)
            scope.launch {
                sendEvent(SettingsEvent.ShowSnackbar(R.string.restore_error_invalid_file))
            }
            return
        }
        pendingRestoreBytes = bytes
        pendingRestoreFileName = fileName
        _state.update {
            it.copy(
                restorePassphraseFileName = fileName,
                restorePassphraseErrorRes = null,
                restoreDecrypting = false,
            )
        }
    }

    fun onDismissRestorePassphraseDialog() {
        if (_state.value.restoreDecrypting) return
        clearPendingRestoreData()
        _state.update {
            it.copy(
                restorePassphraseFileName = null,
                restorePassphraseErrorRes = null,
                restoreDecrypting = false,
            )
        }
    }

    fun onSubmitRestorePassphrase(passphrase: CharArray) {
        val bytes = pendingRestoreBytes
        val fileName = pendingRestoreFileName
        if (bytes == null || fileName == null || _state.value.restoreDecrypting) {
            passphrase.fill('\u0000')
            return
        }
        _state.update { it.copy(restoreDecrypting = true, restorePassphraseErrorRes = null) }
        scope.launch {
            try {
                when (val result = backupRepository.decryptBackup(bytes, passphrase)) {
                    is BackupDecryptResult.Success -> {
                        bytes.fill(0)
                        pendingRestoreBytes = null
                        pendingDecryptedBackup = result.backup
                        val initialMode = if (result.backup.summary.isDifferentAccount) {
                            RestoreMode.PREFERENCES_ONLY
                        } else {
                            RestoreMode.MERGE
                        }
                        _state.update {
                            it.copy(
                                restorePassphraseFileName = null,
                                restorePassphraseErrorRes = null,
                                restoreDecrypting = false,
                                restorePreviewFileName = fileName,
                                restorePreviewSummary = result.backup.summary,
                                restoreSelectedMode = initialMode,
                                restoreApplying = false,
                            )
                        }
                    }
                    BackupDecryptResult.WrongPassphrase -> {
                        _state.update {
                            it.copy(
                                restoreDecrypting = false,
                                restorePassphraseErrorRes = R.string.restore_error_wrong_passphrase,
                            )
                        }
                    }
                    BackupDecryptResult.InvalidFormat -> {
                        clearPendingRestoreData()
                        _state.update {
                            it.copy(
                                restorePassphraseFileName = null,
                                restorePassphraseErrorRes = null,
                                restoreDecrypting = false,
                            )
                        }
                        sendEvent(SettingsEvent.ShowSnackbar(R.string.restore_error_invalid_file))
                    }
                }
            } finally {
                passphrase.fill('\u0000')
            }
        }
    }

    fun onSelectRestoreMode(mode: RestoreMode) {
        if (_state.value.restoreApplying) return
        val summary = _state.value.restorePreviewSummary ?: return
        if (summary.isDifferentAccount) return
        _state.update { it.copy(restoreSelectedMode = mode) }
    }

    fun onDismissRestorePreview() {
        if (_state.value.restoreApplying) return
        clearPendingRestoreData()
        _state.update {
            it.copy(
                restorePreviewFileName = null,
                restorePreviewSummary = null,
                restoreApplying = false,
            )
        }
    }

    fun onConfirmRestore() {
        val backup = pendingDecryptedBackup ?: return
        if (_state.value.restoreApplying) return
        val mode = if (backup.summary.isDifferentAccount) {
            RestoreMode.PREFERENCES_ONLY
        } else {
            _state.value.restoreSelectedMode
        }
        _state.update { it.copy(restoreApplying = true, restoreInFlight = true) }
        scope.launch {
            try {
                when (val result = backupRepository.applyRestore(backup, mode)) {
                    is BackupRestoreResult.AccountChanged -> {
                        pendingDecryptedBackup = result.updatedBackup
                        val refreshedMode = if (result.updatedBackup.summary.isDifferentAccount) {
                            RestoreMode.PREFERENCES_ONLY
                        } else {
                            RestoreMode.MERGE
                        }
                        _state.update {
                            it.copy(
                                restorePreviewSummary = result.updatedBackup.summary,
                                restoreSelectedMode = refreshedMode,
                                restoreApplying = false,
                                restoreInFlight = false,
                            )
                        }
                        sendEvent(SettingsEvent.ShowSnackbar(R.string.restore_account_changed_snackbar))
                    }
                    BackupRestoreResult.Restored,
                    BackupRestoreResult.NotSignedIn,
                    BackupRestoreResult.Failed -> {
                        clearPendingRestoreData()
                        _state.update {
                            it.copy(
                                restorePreviewFileName = null,
                                restorePreviewSummary = null,
                                restoreApplying = false,
                                restoreInFlight = false,
                            )
                        }
                        val messageRes = if (result == BackupRestoreResult.Restored) {
                            R.string.restore_completed_snackbar
                        } else {
                            R.string.restore_error_failed
                        }
                        sendEvent(SettingsEvent.ShowSnackbar(messageRes))
                    }
                }
            } finally {
                _state.update { it.copy(restoreApplying = false, restoreInFlight = false) }
            }
        }
    }

    fun clear() {
        clearPendingBackupPassphrase()
        discardPendingBackupDestination()
        clearPendingRestoreData()
    }

    private fun clearPendingBackupPassphrase() {
        pendingBackupPassphrase?.fill('\u0000')
        pendingBackupPassphrase = null
    }

    private fun discardPendingBackupDestination() {
        val destination = pendingBackupDestination ?: return
        pendingBackupDestination = null
        scope.launch(NonCancellable) {
            runSuspendCatching { destination.discard(true) }
        }
    }

    private fun clearPendingRestoreData() {
        pendingRestoreBytes?.fill(0)
        pendingRestoreBytes = null
        pendingRestoreFileName = null
        pendingDecryptedBackup = null
    }
}
