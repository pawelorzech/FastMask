package com.fastmask.ui.list

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ButtonGroupScope
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeBusyIndicator
import com.fastmask.ui.accessibility.politeLiveRegion

@Composable
internal fun ListBulkActionBar(
    uiState: MaskedEmailListUiState,
    selectionActions: ListSelectionActions,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()

    AnimatedVisibility(
        visible = uiState.isSelectionMode,
        enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
        exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
        modifier = modifier,
    ) {
        BulkActionBar(
            hasSelection = uiState.selectedIds.isNotEmpty(),
            canPin = uiState.canBulkPin,
            canUnpin = uiState.canBulkUnpin,
            canEnable = uiState.canBulkEnable,
            canDisable = uiState.canBulkDisable,
            canArchive = uiState.canBulkArchive,
            isUpdating = uiState.isBulkUpdating,
            isOffline = uiState.cachedAt != null,
            onPin = { selectionActions.onBulkPin?.invoke() },
            onUnpin = { selectionActions.onBulkUnpin?.invoke() },
            onEnable = { selectionActions.onBulkEnable?.invoke() },
            onDisable = { selectionActions.onBulkDisable?.invoke() },
            onArchive = { selectionActions.onBulkRequestArchive?.invoke() },
        )
    }
}

@Composable
internal fun BulkActionBar(
    hasSelection: Boolean,
    canPin: Boolean,
    canUnpin: Boolean,
    canEnable: Boolean,
    canDisable: Boolean,
    canArchive: Boolean,
    isUpdating: Boolean,
    isOffline: Boolean,
    onPin: () -> Unit,
    onUnpin: () -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pinText = stringResource(R.string.action_pin)
    val unpinText = stringResource(R.string.action_unpin)
    val enableText = stringResource(R.string.list_bulk_enable)
    val disableText = stringResource(R.string.list_bulk_disable)
    val archiveText = stringResource(R.string.email_detail_delete_confirm)
    val pinEnabled = hasSelection && canPin && !isUpdating
    val unpinEnabled = hasSelection && canUnpin && !isUpdating
    val enableEnabled = hasSelection && canEnable && !isUpdating && !isOffline
    val disableEnabled = hasSelection && canDisable && !isUpdating && !isOffline
    val archiveEnabled = hasSelection && canArchive && !isUpdating && !isOffline
    val buttonContentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bulk_action_bar"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            if (isUpdating) {
                val workingDescription = stringResource(R.string.state_working)
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .politeBusyIndicator(workingDescription),
                )
            }
            if (!hasSelection) {
                Text(
                    text = stringResource(R.string.list_bulk_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .testTag("bulk_empty_hint"),
                )
            } else if (isOffline) {
                Text(
                    text = stringResource(R.string.list_bulk_offline_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .testTag("bulk_offline_hint")
                        .politeLiveRegion(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                ButtonGroup(
                    overflowIndicator = { menuState ->
                        ButtonGroupDefaults.OverflowIndicator(
                            menuState = menuState,
                            modifier = Modifier.testTag("bulk_action_overflow"),
                        )
                    },
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                ) {
                    if (canPin || !canUnpin) {
                        bulkActionItem(
                            label = pinText,
                            icon = Icons.Filled.PushPin,
                            enabled = pinEnabled,
                            onClick = onPin,
                            contentPadding = buttonContentPadding,
                        )
                    }
                    if (canUnpin) {
                        bulkActionItem(
                            label = unpinText,
                            icon = Icons.Outlined.PushPin,
                            enabled = unpinEnabled,
                            onClick = onUnpin,
                            contentPadding = buttonContentPadding,
                        )
                    }
                    bulkActionItem(
                        label = enableText,
                        icon = Icons.Filled.CheckCircle,
                        enabled = enableEnabled,
                        onClick = onEnable,
                        contentPadding = buttonContentPadding,
                    )
                    bulkActionItem(
                        label = disableText,
                        icon = Icons.Filled.Block,
                        enabled = disableEnabled,
                        onClick = onDisable,
                        contentPadding = buttonContentPadding,
                    )
                    bulkActionItem(
                        label = archiveText,
                        icon = Icons.Filled.Archive,
                        enabled = archiveEnabled,
                        onClick = onArchive,
                        contentPadding = buttonContentPadding,
                        destructive = true,
                    )
                }
            }
        }
    }
}

private fun ButtonGroupScope.bulkActionItem(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    contentPadding: PaddingValues,
    destructive: Boolean = false,
) {
    customItem(
        buttonGroupContent = {
            val source = remember { MutableInteractionSource() }
            TextButton(
                onClick = onClick,
                enabled = enabled,
                interactionSource = source,
                contentPadding = contentPadding,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    )
                } else {
                    ButtonDefaults.textButtonColors()
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .animateWidth(source),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(label, maxLines = 1, softWrap = false)
            }
        },
        menuContent = { state ->
            DropdownMenuItem(
                text = { Text(label) },
                leadingIcon = {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                    )
                },
                colors = if (destructive) {
                    MenuDefaults.itemColors(
                        textColor = MaterialTheme.colorScheme.error,
                        leadingIconColor = MaterialTheme.colorScheme.error,
                    )
                } else {
                    MenuDefaults.itemColors()
                },
                enabled = enabled,
                onClick = {
                    state.dismiss()
                    onClick()
                },
            )
        },
    )
}
