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
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeBusyIndicator
import com.fastmask.ui.accessibility.politeLiveRegion

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
                    customItem(
                        buttonGroupContent = {
                            val source = remember { MutableInteractionSource() }
                            TextButton(
                                onClick = onPin,
                                enabled = pinEnabled,
                                interactionSource = source,
                                contentPadding = buttonContentPadding,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .animateWidth(source),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(pinText, maxLines = 1, softWrap = false)
                            }
                        },
                        menuContent = { state ->
                            DropdownMenuItem(
                                text = { Text(pinText) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.PushPin,
                                        contentDescription = null,
                                    )
                                },
                                enabled = pinEnabled,
                                onClick = {
                                    state.dismiss()
                                    onPin()
                                },
                            )
                        },
                    )
                }
                if (canUnpin) {
                    customItem(
                        buttonGroupContent = {
                            val source = remember { MutableInteractionSource() }
                            TextButton(
                                onClick = onUnpin,
                                enabled = unpinEnabled,
                                interactionSource = source,
                                contentPadding = buttonContentPadding,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .animateWidth(source),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PushPin,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(unpinText, maxLines = 1, softWrap = false)
                            }
                        },
                        menuContent = { state ->
                            DropdownMenuItem(
                                text = { Text(unpinText) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.PushPin,
                                        contentDescription = null,
                                    )
                                },
                                enabled = unpinEnabled,
                                onClick = {
                                    state.dismiss()
                                    onUnpin()
                                },
                            )
                        },
                    )
                }
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onEnable,
                            enabled = enableEnabled,
                            interactionSource = source,
                            contentPadding = buttonContentPadding,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(enableText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(enableText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                )
                            },
                            enabled = enableEnabled,
                            onClick = {
                                state.dismiss()
                                onEnable()
                            },
                        )
                    },
                )
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onDisable,
                            enabled = disableEnabled,
                            interactionSource = source,
                            contentPadding = buttonContentPadding,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Block,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(disableText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(disableText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Block,
                                    contentDescription = null,
                                )
                            },
                            enabled = disableEnabled,
                            onClick = {
                                state.dismiss()
                                onDisable()
                            },
                        )
                    },
                )
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onArchive,
                            enabled = archiveEnabled,
                            interactionSource = source,
                            contentPadding = buttonContentPadding,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(archiveText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(archiveText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Archive,
                                    contentDescription = null,
                                )
                            },
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.error,
                                leadingIconColor = MaterialTheme.colorScheme.error,
                            ),
                            enabled = archiveEnabled,
                            onClick = {
                                state.dismiss()
                                onArchive()
                            },
                        )
                    },
                )
                }
            }
        }
    }
}
