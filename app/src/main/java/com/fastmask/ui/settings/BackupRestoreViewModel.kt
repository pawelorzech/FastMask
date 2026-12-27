package com.fastmask.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.domain.model.AutoBackupRunOutcome
import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupRunner
import com.fastmask.domain.repository.AutoBackupScheduler
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class BackupRestoreViewModel @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val autoBackupSettingsRepository: AutoBackupSettingsRepository,
    private val autoBackupPassphraseStore: AutoBackupPassphraseStore,
    private val autoBackupScheduler: AutoBackupScheduler,
    private val autoBackupRunner: AutoBackupRunner,
    private val autoBackupAlertNotifier: AutoBackupAlertNotifier,
    settingsBackupRepository: SettingsBackupRepository,
) : ViewModel() {

    private val _events = Channel<BackupRestoreEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private val manualCoordinator = SettingsBackupCoordinator(
        backupRepository = settingsBackupRepository,
        sessionRepository = sessionRepository,
        scope = viewModelScope,
        sendEvent = { event ->
            when (event) {
                is SettingsEvent.LaunchCreateBackupFile ->
                    _events.send(BackupRestoreEvent.LaunchCreateBackupFile(event.suggestedFileName))
                is SettingsEvent.LaunchOpenBackupFile ->
                    _events.send(BackupRestoreEvent.LaunchOpenBackupFile)
                is SettingsEvent.ShowSnackbar ->
                    _events.send(BackupRestoreEvent.ShowSnackbar(event.messageRes))
                else -> Unit
            }
        },
    )

    private data class LocalState(
        val autoBackupInFlight: Boolean = false,
        val showAutoPassphraseDialog: Boolean = false,
        val isChangingAutoPassphrase: Boolean = false,
    )

    private val localState = MutableStateFlow(LocalState())
    private var pendingEnableAfterSetup = false

    val uiState: StateFlow<BackupRestoreScreenUiState> = combine(
        sessionRepository.session,
        autoBackupSettingsRepository.config,
        localState,
        manualCoordinator.state,
    ) { session, config, local, manual ->
        BackupRestoreScreenUiState(
            isDemo = session != Session.ACCOUNT,
            autoBackup = config,
            autoBackupInFlight = local.autoBackupInFlight,
            showAutoPassphraseDialog = local.showAutoPassphraseDialog,
            isChangingAutoPassphrase = local.isChangingAutoPassphrase,
            manualBackup = manual,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BackupRestoreScreenUiState(),
    )

    fun onAction(action: BackupRestoreAction) {
        when (action) {
            BackupRestoreAction.NavigateBack -> Unit
            is BackupRestoreAction.ToggleAutoBackup -> onToggleAutoBackup(action.enabled)
            BackupRestoreAction.ChooseFolder -> onChooseFolder()
            is BackupRestoreAction.FolderSelected -> onFolderSelected(action.treeUri, action.displayName)
            BackupRestoreAction.FolderSelectionFailed -> onFolderSelectionFailed()
            BackupRestoreAction.FolderSelectionCancelled -> pendingEnableAfterSetup = false
            is BackupRestoreAction.SelectFrequency -> onSelectFrequency(action.frequency)
            is BackupRestoreAction.SelectRetention -> onSelectRetention(action.retention)
            BackupRestoreAction.RequestAutoPassphrase -> onRequestAutoPassphrase()
            BackupRestoreAction.DismissAutoPassphraseDialog -> onDismissAutoPassphraseDialog()
            is BackupRestoreAction.SubmitAutoPassphrase -> onSubmitAutoPassphrase(action.passphrase)
            BackupRestoreAction.BackUpNow -> onBackUpNow()
            is BackupRestoreAction.Manual -> manualCoordinator.handleAction(action.action)
        }
    }

    private fun onToggleAutoBackup(enabled: Boolean) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        if (!enabled) {
            pendingEnableAfterSetup = false
            viewModelScope.launch {
                autoBackupSettingsRepository.setEnabled(false)
                autoBackupScheduler.cancel()
                autoBackupAlertNotifier.cancelFailureAlert()
            }
            return
        }
        val config = uiState.value.autoBackup
        when {
            config.folderUri.isNullOrBlank() -> {
                pendingEnableAfterSetup = true
                viewModelScope.launch { _events.send(BackupRestoreEvent.LaunchChooseFolder) }
            }
            !config.hasPassphrase -> {
                pendingEnableAfterSetup = true
                localState.update {
                    it.copy(showAutoPassphraseDialog = true, isChangingAutoPassphrase = false)
                }
            }
            else -> {
                pendingEnableAfterSetup = false
                enableScheduleAndRunImmediate(config.frequency)
            }
        }
    }

    private fun onChooseFolder() {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch { _events.send(BackupRestoreEvent.LaunchChooseFolder) }
    }

    private fun onFolderSelected(treeUri: String, displayName: String) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch {
            autoBackupSettingsRepository.setFolder(treeUri, displayName)
            val current = autoBackupSettingsRepository.currentConfig()
            if (pendingEnableAfterSetup) {
                if (!current.hasPassphrase) {
                    localState.update {
                        it.copy(showAutoPassphraseDialog = true, isChangingAutoPassphrase = false)
                    }
                } else {
                    pendingEnableAfterSetup = false
                    enableScheduleAndRunImmediate(current.frequency)
                }
            } else if (current.enabled && current.lastFailureReason == AutoBackupFailureReason.FOLDER_PERMISSION_LOST) {
                runAutoBackupNow()
            }
        }
    }

    private fun onFolderSelectionFailed() {
        pendingEnableAfterSetup = false
        viewModelScope.launch {
            _events.send(BackupRestoreEvent.ShowSnackbar(R.string.auto_backup_folder_failed_snackbar))
        }
    }

    private fun onSelectFrequency(frequency: AutoBackupFrequency) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch {
            autoBackupSettingsRepository.setFrequency(frequency)
            if (autoBackupSettingsRepository.currentConfig().enabled) {
                autoBackupScheduler.schedule(frequency)
            }
        }
    }

    private fun onSelectRetention(retention: AutoBackupRetention) {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch {
            autoBackupSettingsRepository.setRetention(retention)
        }
    }

    private fun onRequestAutoPassphrase() {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        val hasExisting = uiState.value.autoBackup.hasPassphrase
        localState.update {
            it.copy(showAutoPassphraseDialog = true, isChangingAutoPassphrase = hasExisting)
        }
    }

    private fun onDismissAutoPassphraseDialog() {
        pendingEnableAfterSetup = false
        localState.update { it.copy(showAutoPassphraseDialog = false) }
    }

    private fun onSubmitAutoPassphrase(passphrase: CharArray) {
        if (passphrase.size < MIN_BACKUP_PASSPHRASE_LENGTH) {
            passphrase.fill('\u0000')
            return
        }
        localState.update { it.copy(showAutoPassphraseDialog = false) }
        viewModelScope.launch {
            val saved = try {
                autoBackupPassphraseStore.savePassphrase(passphrase)
            } finally {
                passphrase.fill('\u0000')
            }
            if (!saved) {
                pendingEnableAfterSetup = false
                _events.send(BackupRestoreEvent.ShowSnackbar(R.string.auto_backup_passphrase_failed_snackbar))
                return@launch
            }
            val current = autoBackupSettingsRepository.currentConfig()
            if (pendingEnableAfterSetup && !current.folderUri.isNullOrBlank()) {
                pendingEnableAfterSetup = false
                enableScheduleAndRunImmediate(current.frequency)
            } else if (current.enabled && current.lastFailureReason == AutoBackupFailureReason.PASSPHRASE_MISSING) {
                runAutoBackupNow()
            } else {
                _events.send(BackupRestoreEvent.ShowSnackbar(R.string.auto_backup_passphrase_saved_snackbar))
            }
        }
    }

    private fun onBackUpNow() {
        if (sessionRepository.session.value != Session.ACCOUNT) return
        val state = uiState.value
        if (state.autoBackupInFlight || state.manualBackup.backupInFlight || state.manualBackup.restoreInFlight) return
        val config = state.autoBackup
        when {
            config.folderUri.isNullOrBlank() -> {
                viewModelScope.launch { _events.send(BackupRestoreEvent.LaunchChooseFolder) }
            }
            !config.hasPassphrase -> {
                localState.update {
                    it.copy(showAutoPassphraseDialog = true, isChangingAutoPassphrase = false)
                }
            }
            else -> {
                viewModelScope.launch { runAutoBackupNow() }
            }
        }
    }

    private fun enableScheduleAndRunImmediate(frequency: AutoBackupFrequency) {
        viewModelScope.launch {
            autoBackupSettingsRepository.setEnabled(true)
            autoBackupScheduler.schedule(frequency)
            runAutoBackupNow()
        }
    }

    private suspend fun runAutoBackupNow() {
        if (localState.value.autoBackupInFlight) return
        localState.update { it.copy(autoBackupInFlight = true) }
        try {
            when (autoBackupRunner.runBackup()) {
                is AutoBackupRunOutcome.Success ->
                    _events.send(BackupRestoreEvent.ShowSnackbar(R.string.auto_backup_saved_snackbar))
                is AutoBackupRunOutcome.Failure -> Unit
                AutoBackupRunOutcome.SkippedNotSignedIn,
                AutoBackupRunOutcome.SkippedDisabled,
                -> Unit
            }
        } finally {
            localState.update { it.copy(autoBackupInFlight = false) }
        }
    }

    override fun onCleared() {
        manualCoordinator.clear()
        super.onCleared()
    }
}
