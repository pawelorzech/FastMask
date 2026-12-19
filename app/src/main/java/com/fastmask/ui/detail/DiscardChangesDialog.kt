package com.fastmask.ui.detail

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.ui.components.ConfirmDialog

/** The same discard-changes confirmation Back shows (rememberDiscardChangesGuard), for other exits from a dirty form. */
@Composable
fun DiscardChangesDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmDialog(
        title = stringResource(R.string.discard_changes_title),
        message = stringResource(R.string.discard_changes_message),
        confirmText = stringResource(R.string.discard_changes_confirm),
        dismissText = stringResource(R.string.discard_changes_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
