package com.fastmask.ui.settings

import androidx.annotation.StringRes
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention

data class BackupRestoreScreenUiState(
    val isDemo: Boolean = false,
    val autoBackup: AutoBackupConfig = AutoBackupConfig(),
    val autoBackupInFlight: Boolean = false,
    val showAutoPassphraseDialog: Boolean = false,
    val isChangingAutoPassphrase: Boolean = false,
    val manualBackup: BackupRestoreUiState = BackupRestoreUiState(),
)

sealed interface BackupRestoreAction {
    data object NavigateBack : BackupRestoreAction
    data class ToggleAutoBackup(val enabled: Boolean) : BackupRestoreAction
    data object ChooseFolder : BackupRestoreAction
    data class FolderSelected(val treeUri: String, val displayName: String) : BackupRestoreAction
    data object FolderSelectionFailed : BackupRestoreAction
    data object FolderSelectionCancelled : BackupRestoreAction
    data class SelectFrequency(val frequency: AutoBackupFrequency) : BackupRestoreAction
    data class SelectRetention(val retention: AutoBackupRetention) : BackupRestoreAction
    data object RequestAutoPassphrase : BackupRestoreAction
    data object DismissAutoPassphraseDialog : BackupRestoreAction

    /** Not a data class so `toString()` never prints the passphrase. */
    class SubmitAutoPassphrase(val passphrase: CharArray) : BackupRestoreAction

    data object BackUpNow : BackupRestoreAction
    data class Manual(val action: SettingsAction) : BackupRestoreAction
}

sealed class BackupRestoreEvent {
    data object LaunchChooseFolder : BackupRestoreEvent()
    data class LaunchCreateBackupFile(val suggestedFileName: String) : BackupRestoreEvent()
    data object LaunchOpenBackupFile : BackupRestoreEvent()
    data class ShowSnackbar(@param:StringRes val messageRes: Int) : BackupRestoreEvent()
}
