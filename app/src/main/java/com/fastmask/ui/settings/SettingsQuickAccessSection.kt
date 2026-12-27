package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.SystemSearchIndexStatus

@Composable
internal fun SettingsQuickAccessSection(
    isDemo: Boolean,
    pinningCapabilities: QuickAccessPinningCapabilities,
    appLockEnabled: Boolean?,
    widgetShowAddresses: Boolean?,
    systemSearchEnabled: Boolean? = null,
    systemSearchStatus: SystemSearchIndexStatus = SystemSearchIndexStatus(),
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    SettingsSection(title = stringResource(R.string.settings_quick_access_section)) {
        if (isDemo) {
            add { index, count ->
                StaticSegment(index, count) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.settings_quick_access_demo_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_tile_title),
                supporting = if (pinningCapabilities.canRequestAddTile) {
                    stringResource(R.string.settings_quick_access_tile_description)
                } else {
                    stringResource(R.string.settings_quick_access_tile_manual_summary)
                },
                leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = {
                    if (pinningCapabilities.canRequestAddTile) {
                        onAction(
                            SettingsAction.AddQuickSettingsTile {
                                onOpenDialog(SettingsDialog.TILE_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.TILE_MANUAL)
                    }
                },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_custom_tile_title),
                supporting = if (pinningCapabilities.canRequestAddTile) {
                    stringResource(R.string.settings_quick_access_custom_tile_description)
                } else {
                    stringResource(R.string.settings_quick_access_custom_tile_manual_summary)
                },
                leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = {
                    if (pinningCapabilities.canRequestAddTile) {
                        onAction(
                            SettingsAction.AddCustomMaskTile {
                                onOpenDialog(SettingsDialog.CUSTOM_TILE_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.CUSTOM_TILE_MANUAL)
                    }
                },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_shortcut_title),
                supporting = if (pinningCapabilities.canPinShortcut) {
                    stringResource(R.string.settings_quick_access_shortcut_description)
                } else {
                    stringResource(R.string.settings_quick_access_shortcut_manual_summary)
                },
                leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = {
                    if (pinningCapabilities.canPinShortcut) {
                        onAction(
                            SettingsAction.PinShortcut {
                                onOpenDialog(SettingsDialog.SHORTCUT_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.SHORTCUT_MANUAL)
                    }
                },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_custom_shortcut_title),
                supporting = if (pinningCapabilities.canPinShortcut) {
                    stringResource(R.string.settings_quick_access_custom_shortcut_description)
                } else {
                    stringResource(R.string.settings_quick_access_custom_shortcut_manual_summary)
                },
                leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = {
                    if (pinningCapabilities.canPinShortcut) {
                        onAction(
                            SettingsAction.PinCustomMaskShortcut {
                                onOpenDialog(SettingsDialog.CUSTOM_SHORTCUT_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.CUSTOM_SHORTCUT_MANUAL)
                    }
                },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_widget_title),
                supporting = if (pinningCapabilities.canPinWidget) {
                    stringResource(R.string.settings_quick_access_widget_description)
                } else {
                    stringResource(R.string.settings_quick_access_widget_manual_summary)
                },
                leading = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = {
                    if (pinningCapabilities.canPinWidget) {
                        onAction(
                            SettingsAction.PinWidget {
                                onOpenDialog(SettingsDialog.WIDGET_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.WIDGET_MANUAL)
                    }
                },
            )
        }
        if (!isDemo) {
            add { index, count ->
                SettingsToggleRow(
                    index = index,
                    count = count,
                    label = stringResource(R.string.settings_widget_addresses_title),
                    supporting = stringResource(
                        if (appLockEnabled == true) {
                            R.string.settings_widget_addresses_app_lock
                        } else {
                            R.string.settings_widget_addresses_description
                        },
                    ),
                    leading = { Icon(Icons.Outlined.Visibility, contentDescription = null) },
                    checked = widgetShowAddresses,
                    onCheckedChange = { onAction(SettingsAction.ToggleWidgetShowAddresses(it)) },
                    enabled = appLockEnabled == false,
                )
            }
        }
        add { index, count ->
            SettingsToggleRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_system_search_title),
                supporting = stringResource(
                    if (appLockEnabled == true) {
                        R.string.settings_system_search_app_lock
                    } else {
                        R.string.settings_system_search_description
                    },
                ),
                leading = { Icon(Icons.Outlined.Search, contentDescription = null) },
                checked = if (isDemo) false else systemSearchEnabled,
                onCheckedChange = { onAction(SettingsAction.ToggleSystemSearch(it)) },
                enabled = !isDemo && appLockEnabled == false,
            )
        }
        if (!isDemo && appLockEnabled == false && systemSearchEnabled == true) {
            add { index, count ->
                SystemSearchStatusSegment(
                    index = index,
                    count = count,
                    status = systemSearchStatus,
                    onReindex = { onAction(SettingsAction.ReindexSystemSearch) },
                )
            }
        }
        add { index, count ->
            SettingsInfoRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_share_title),
                supporting = stringResource(R.string.settings_quick_access_share_description),
                leading = { Icon(Icons.Outlined.Share, contentDescription = null) },
            )
        }
    }
}

@Composable
private fun SystemSearchStatusSegment(
    index: Int,
    count: Int,
    status: SystemSearchIndexStatus,
    onReindex: () -> Unit,
) {
    StaticSegment(index, count) {
        Icon(
            imageVector = Icons.Outlined.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = pluralStringResource(
                    id = R.plurals.settings_system_search_indexed_count,
                    count = status.indexedCount,
                    status.indexedCount,
                ),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(
                    when {
                        status.isIndexing -> R.string.settings_system_search_indexing_caption
                        status.lastIndexedAt != null -> R.string.settings_system_search_updated_caption
                        else -> R.string.settings_system_search_on_device_caption
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FilledTonalButton(
            onClick = onReindex,
            enabled = !status.isIndexing,
            shape = CircleShape,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(
                    if (status.isIndexing) {
                        R.string.settings_system_search_indexing_action
                    } else {
                        R.string.settings_system_search_reindex_action
                    },
                ),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
