package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import com.fastmask.ui.adaptive.HingeAwareAlertDialog

@Composable
internal fun BackupPassphraseDialog(
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    // Kept in memory only (remember, never rememberSaveable) so passphrases are never written to saved state.
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var attemptedSubmit by remember { mutableStateOf(false) }

    val tooShort = passphrase.length < MIN_BACKUP_PASSPHRASE_LENGTH
    val mismatch = passphrase != confirmPassphrase
    val showLengthError = (attemptedSubmit || passphrase.isNotEmpty()) && tooShort
    val showMismatchError = (attemptedSubmit || confirmPassphrase.isNotEmpty()) && !tooShort && mismatch
    val canSubmit = !tooShort && !mismatch

    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(stringResource(R.string.backup_passphrase_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.backup_passphrase_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PassphraseField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = stringResource(R.string.backup_passphrase_label),
                    visible = showPassphrase,
                    onToggleVisibility = { showPassphrase = !showPassphrase },
                    isError = showLengthError,
                    supportingText = if (showLengthError) {
                        stringResource(R.string.backup_passphrase_error_short)
                    } else {
                        null
                    },
                    imeAction = ImeAction.Next,
                )
                PassphraseField(
                    value = confirmPassphrase,
                    onValueChange = { confirmPassphrase = it },
                    label = stringResource(R.string.backup_passphrase_confirm_label),
                    visible = showPassphrase,
                    onToggleVisibility = { showPassphrase = !showPassphrase },
                    isError = showMismatchError,
                    supportingText = if (showMismatchError) {
                        stringResource(R.string.backup_passphrase_error_mismatch)
                    } else {
                        null
                    },
                    imeAction = ImeAction.Done,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    attemptedSubmit = true
                    if (canSubmit) {
                        val chars = passphrase.toCharArray()
                        passphrase = ""
                        confirmPassphrase = ""
                        onConfirm(chars)
                    }
                },
                enabled = canSubmit,
            ) {
                Text(stringResource(R.string.backup_passphrase_continue))
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    passphrase = ""
                    confirmPassphrase = ""
                    onDismiss()
                },
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
internal fun RestorePassphraseDialog(
    fileName: String,
    errorRes: Int?,
    isDecrypting: Boolean,
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }

    HingeAwareAlertDialog(
        onDismissRequest = { if (!isDecrypting) onDismiss() },
        icon = { Icon(Icons.Outlined.LockOpen, contentDescription = null) },
        title = { Text(stringResource(R.string.restore_passphrase_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.restore_passphrase_dialog_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PassphraseField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = stringResource(R.string.backup_passphrase_label),
                    visible = showPassphrase,
                    onToggleVisibility = { showPassphrase = !showPassphrase },
                    isError = errorRes != null,
                    supportingText = errorRes?.let { stringResource(it) },
                    enabled = !isDecrypting,
                    imeAction = ImeAction.Done,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (passphrase.isNotEmpty() && !isDecrypting) {
                        onConfirm(passphrase.toCharArray())
                    }
                },
                enabled = passphrase.isNotEmpty() && !isDecrypting,
            ) {
                Text(
                    if (isDecrypting) {
                        stringResource(R.string.state_working)
                    } else {
                        stringResource(R.string.restore_passphrase_unlock)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    passphrase = ""
                    onDismiss()
                },
                enabled = !isDecrypting,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun PassphraseField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    visible: Boolean,
    onToggleVisibility: () -> Unit,
    isError: Boolean,
    supportingText: String?,
    imeAction: ImeAction,
    enabled: Boolean = true,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        isError = isError,
        supportingText = supportingText?.let { text -> { Text(text) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        trailingIcon = {
            IconButton(onClick = onToggleVisibility, enabled = enabled) {
                Icon(
                    imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(
                        if (visible) R.string.backup_passphrase_hide else R.string.backup_passphrase_show,
                    ),
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun SettingsBackupDialogHost(
    backupState: BackupRestoreUiState,
    onAction: (SettingsAction) -> Unit,
) {
    if (backupState.showBackupPassphraseDialog) {
        BackupPassphraseDialog(
            onConfirm = { onAction(SettingsAction.SubmitBackupPassphrase(it)) },
            onDismiss = { onAction(SettingsAction.DismissBackupPassphraseDialog) },
        )
    }

    val restoreFileName = backupState.restorePassphraseFileName
    if (restoreFileName != null) {
        RestorePassphraseDialog(
            fileName = restoreFileName,
            errorRes = backupState.restorePassphraseErrorRes,
            isDecrypting = backupState.restoreDecrypting,
            onConfirm = { onAction(SettingsAction.SubmitRestorePassphrase(it)) },
            onDismiss = { onAction(SettingsAction.DismissRestorePassphraseDialog) },
        )
    }

    val previewSummary = backupState.restorePreviewSummary
    val previewFileName = backupState.restorePreviewFileName
    if (previewSummary != null && previewFileName != null) {
        RestoreBackupBottomSheet(
            fileName = previewFileName,
            summary = previewSummary,
            selectedMode = backupState.restoreSelectedMode,
            isApplying = backupState.restoreApplying,
            onSelectMode = { onAction(SettingsAction.SelectRestoreMode(it)) },
            onConfirm = { onAction(SettingsAction.ConfirmRestore) },
            onDismiss = { onAction(SettingsAction.DismissRestorePreview) },
        )
    }
}
