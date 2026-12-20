package com.fastmask.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.ui.adaptive.HingeAwareAlertDialog

@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    dismissText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
    confirmHaptic: Boolean = destructive,
    icon: ImageVector? = null,
) {
    val haptic = LocalHapticFeedback.current
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = icon?.let { vector -> { Icon(imageVector = vector, contentDescription = null) } },
        title = { Text(text = title) },
        text = { Text(text = message) },
        confirmButton = {
            DialogTextButton(
                text = confirmText,
                onClick = {
                    if (confirmHaptic) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    onConfirm()
                },
                color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
        },
        dismissButton = {
            DialogTextButton(text = dismissText, onClick = onDismiss)
        },
    )
}

@Composable
fun ArchiveMaskDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        icon = Icons.Filled.Archive,
        title = stringResource(R.string.email_detail_delete_dialog_title),
        message = stringResource(R.string.email_detail_delete_dialog_message),
        confirmText = stringResource(R.string.email_detail_delete_confirm),
        dismissText = stringResource(R.string.action_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

@Composable
fun DiscardChangesDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = stringResource(R.string.discard_changes_title),
        message = stringResource(R.string.discard_changes_message),
        confirmText = stringResource(R.string.discard_changes_confirm),
        dismissText = stringResource(R.string.discard_changes_cancel),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
