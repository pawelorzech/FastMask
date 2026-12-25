package com.fastmask.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.MediumActionButton
import com.fastmask.ui.components.MediumActionButtonStyle

@Composable
internal fun PresentButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = true,
) {
    MediumActionButton(
        text = stringResource(R.string.action_show_full_screen),
        icon = Icons.Filled.Fullscreen,
        onClick = onClick,
        modifier = modifier,
        style = MediumActionButtonStyle.Tonal,
        fillMaxWidth = fillMaxWidth,
    )
}

@Composable
internal fun ShareButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fillMaxWidth: Boolean = false,
) {
    MediumActionButton(
        text = stringResource(R.string.action_share),
        icon = Icons.Outlined.Share,
        onClick = onClick,
        modifier = modifier,
        style = MediumActionButtonStyle.Tonal,
        enabled = enabled,
        fillMaxWidth = fillMaxWidth,
    )
}

@Composable
internal fun PinButton(
    pinned: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MediumActionButton(
        text = stringResource(if (pinned) R.string.action_unpin else R.string.action_pin),
        icon = if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
        onClick = onClick,
        modifier = modifier,
        style = if (pinned) MediumActionButtonStyle.Tonal else MediumActionButtonStyle.Outlined,
        enabled = enabled,
        fillMaxWidth = false,
        labelModifier = Modifier.politeLiveRegion(),
    )
}

@Composable
internal fun WatchButton(
    watching: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MediumActionButton(
        text = stringResource(if (watching) R.string.action_watching else R.string.action_watch),
        icon = if (watching) Icons.Filled.Notifications else Icons.Outlined.Notifications,
        onClick = onClick,
        modifier = modifier,
        style = if (watching) MediumActionButtonStyle.Tonal else MediumActionButtonStyle.Outlined,
        enabled = enabled,
        labelModifier = Modifier.politeLiveRegion(),
    )
}

@Composable
internal fun RotateButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MediumActionButton(
        text = stringResource(R.string.action_rotate_mask),
        icon = Icons.Filled.Autorenew,
        onClick = onClick,
        modifier = modifier,
        style = MediumActionButtonStyle.Outlined,
        enabled = enabled,
    )
}

@Composable
internal fun ArchiveButton(
    deleting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val error = MaterialTheme.colorScheme.error
    val archiveDesc = stringResource(R.string.email_detail_delete)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            // The label is also the accessible name; spelled out so the button
            // stays addressable by name (TalkBack actions, instrumented tests).
            .semantics { contentDescription = archiveDesc },
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
        border = BorderStroke(1.dp, error.copy(alpha = if (enabled) 1f else 0.38f)),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        ButtonLoadingLabel(
            loading = deleting,
            loadingDescription = stringResource(R.string.state_working),
            label = stringResource(R.string.email_detail_delete),
            icon = Icons.Filled.Archive,
            iconSize = ButtonDefaults.iconSizeFor(height),
            iconSpacing = ButtonDefaults.iconSpacingFor(height),
            textStyle = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun DeletePermanentlyButton(
    destroying: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val destroyLabel = stringResource(R.string.email_detail_destroy)
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .testTag("detail_delete_permanently")
            .semantics { contentDescription = destroyLabel },
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.error,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        ButtonLoadingLabel(
            loading = destroying,
            loadingDescription = stringResource(R.string.state_working),
            label = destroyLabel,
            icon = Icons.Filled.DeleteForever,
            iconSize = ButtonDefaults.iconSizeFor(height),
            iconSpacing = ButtonDefaults.iconSpacingFor(height),
            textStyle = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun EditActions(
    saving: Boolean,
    busy: Boolean,
    canSave: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val cancelText = stringResource(R.string.action_cancel)
    val saveText = stringResource(R.string.email_detail_save)
    val workingDesc = stringResource(R.string.state_working)
    ButtonGroup(
        overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        customItem(
            buttonGroupContent = {
                val source = remember { MutableInteractionSource() }
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !busy,
                    interactionSource = source,
                    modifier = Modifier
                        .heightIn(min = height)
                        .animateWidth(source),
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(height),
                ) { Text(text = cancelText, style = MaterialTheme.typography.titleMedium) }
            },
            menuContent = { state ->
                DropdownMenuItem(
                    text = { Text(cancelText) },
                    onClick = { onCancel(); state.dismiss() },
                )
            },
        )
        customItem(
            buttonGroupContent = {
                val source = remember { MutableInteractionSource() }
                Button(
                    onClick = onSave,
                    enabled = canSave && !busy,
                    interactionSource = source,
                    modifier = Modifier
                        .heightIn(min = height)
                        .animateWidth(source),
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(height),
                ) {
                    ButtonLoadingLabel(loading = saving, loadingDescription = workingDesc) {
                        Text(text = saveText, style = MaterialTheme.typography.titleMedium)
                    }
                }
            },
            menuContent = { state ->
                DropdownMenuItem(
                    text = { Text(saveText) },
                    enabled = canSave && !busy,
                    onClick = { onSave(); state.dismiss() },
                )
            },
        )
    }
}
