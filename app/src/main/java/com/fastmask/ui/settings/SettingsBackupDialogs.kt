package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.components.expressive.ExpressiveTextField

@Composable
internal fun BackupPassphraseDialog(
    onConfirm: (CharArray) -> Unit,
    onDismiss: () -> Unit,
    @StringRes titleRes: Int = R.string.backup_passphrase_dialog_title,
    @StringRes messageRes: Int = R.string.backup_passphrase_dialog_message,
    @StringRes confirmTextRes: Int = R.string.backup_passphrase_continue,
) {
    // Kept in memory only (remember, never rememberSaveable) so passphrases are never written to saved state.
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var attemptedSubmit by remember { mutableStateOf(false) }
    var passphraseHadFocus by remember { mutableStateOf(false) }
    var passphraseBlurredWithText by remember { mutableStateOf(false) }
    val confirmFocusRequester = remember { FocusRequester() }

    val tooShort = passphrase.length < MIN_BACKUP_PASSPHRASE_LENGTH
    val mismatch = passphrase != confirmPassphrase
    val showLengthError = (attemptedSubmit || passphraseBlurredWithText || confirmPassphrase.isNotEmpty()) && tooShort
    val showMismatchError = (attemptedSubmit || confirmPassphrase.isNotEmpty()) && !tooShort && mismatch
    val canSubmit = !tooShort && !mismatch

    val submit = {
        attemptedSubmit = true
        if (canSubmit) {
            val chars = passphrase.toCharArray()
            passphrase = ""
            confirmPassphrase = ""
            onConfirm(chars)
        }
    }

    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(stringResource(titleRes)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(messageRes),
                    style = MaterialTheme.typography.bodyMedium,
                )
                PassphraseField(
                    value = passphrase,
                    onValueChange = {
                        passphrase = it
                        if (it.isEmpty()) passphraseBlurredWithText = false
                    },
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
                    keyboardActions = KeyboardActions(
                        onNext = { confirmFocusRequester.requestFocus() },
                    ),
                    modifier = Modifier.onFocusChanged { focusState ->
                        if (focusState.isFocused) {
                            passphraseHadFocus = true
                        } else if (passphraseHadFocus && passphrase.isNotEmpty()) {
                            passphraseBlurredWithText = true
                        }
                    },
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
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.focusRequester(confirmFocusRequester),
                )
            }
        },
        confirmButton = {
            DialogTextButton(
                text = stringResource(confirmTextRes),
                onClick = submit,
                enabled = canSubmit,
            )
        },
        dismissButton = {
            DialogTextButton(
                text = stringResource(R.string.action_cancel),
                onClick = {
                    passphrase = ""
                    confirmPassphrase = ""
                    onDismiss()
                },
            )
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

    val canSubmit = passphrase.isNotEmpty() && !isDecrypting
    val submit = {
        if (canSubmit) {
            onConfirm(passphrase.toCharArray())
        }
    }

    HingeAwareAlertDialog(
        onDismissRequest = { if (!isDecrypting) onDismiss() },
        icon = { Icon(Icons.Outlined.LockOpen, contentDescription = null) },
        title = { Text(stringResource(R.string.restore_passphrase_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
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
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
        },
        confirmButton = {
            DialogTextButton(
                onClick = submit,
                enabled = canSubmit,
            ) {
                ButtonLoadingLabel(
                    loading = isDecrypting,
                    loadingDescription = stringResource(R.string.state_working),
                    label = stringResource(R.string.restore_passphrase_unlock),
                )
            }
        },
        dismissButton = {
            DialogTextButton(
                text = stringResource(R.string.action_cancel),
                onClick = {
                    passphrase = ""
                    onDismiss()
                },
                enabled = !isDecrypting,
            )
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
    modifier: Modifier = Modifier,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    enabled: Boolean = true,
) {
    ExpressiveTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        label = label,
        supportingText = supportingText?.let { text -> { Text(text) } },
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
        isError = isError,
        errorText = if (isError) supportingText else null,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = imeAction,
        ),
        keyboardActions = keyboardActions,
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

    RestoreBackupBottomSheet(
        fileName = backupState.restorePreviewFileName,
        summary = backupState.restorePreviewSummary,
        selectedMode = backupState.restoreSelectedMode,
        isApplying = backupState.restoreApplying,
        onSelectMode = { onAction(SettingsAction.SelectRestoreMode(it)) },
        onConfirm = { onAction(SettingsAction.ConfirmRestore) },
        onDismiss = { onAction(SettingsAction.DismissRestorePreview) },
    )
}
