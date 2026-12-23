package com.fastmask.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.fastmask.R

@Composable
internal fun SettingsQuickAccessSection(
    isDemo: Boolean,
    pinningCapabilities: QuickAccessPinningCapabilities,
    appLockEnabled: Boolean?,
    widgetShowAddresses: Boolean?,
    quickMaskNotificationsEnabled: Boolean,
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
            SettingsInfoRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_share_title),
                supporting = stringResource(R.string.settings_quick_access_share_description),
                leading = { Icon(Icons.Outlined.Share, contentDescription = null) },
            )
        }
        add { index, count ->
            // Not gated on Pro: every user can recover Quick Mask notifications and Undo.
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_mask_notifications),
                supporting = if (quickMaskNotificationsEnabled) {
                    stringResource(R.string.settings_quick_mask_notifications_on)
                } else {
                    stringResource(R.string.settings_quick_mask_notifications_off)
                },
                leading = {
                    Icon(
                        imageVector = if (quickMaskNotificationsEnabled) {
                            Icons.Outlined.Notifications
                        } else {
                            Icons.Outlined.NotificationsOff
                        },
                        contentDescription = null,
                    )
                },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = { onAction(SettingsAction.QuickMaskNotificationsClicked()) },
            )
        }
    }
}
