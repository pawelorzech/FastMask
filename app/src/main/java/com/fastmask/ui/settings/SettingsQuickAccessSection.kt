package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.ShareToFastMaskBottomSheet
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.components.expressive.SegmentedGroup

@Composable
internal fun SettingsQuickAccessSection(
    isDemo: Boolean,
    pinningCapabilities: QuickAccessPinningCapabilities,
    appLockEnabled: Boolean?,
    widgetShowAddresses: Boolean?,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
    defaultPrefix: String = "",
    autoOpenPinningSheet: Boolean = false,
) {
    var showPinningSheet by rememberSaveable { mutableStateOf(false) }
    var consumedAutoOpenPinning by rememberSaveable { mutableStateOf(false) }
    var showShareGuidanceSheet by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isDemo) {
        if (isDemo) showPinningSheet = false
    }

    LaunchedEffect(autoOpenPinningSheet, isDemo) {
        if (autoOpenPinningSheet && !isDemo && !consumedAutoOpenPinning) {
            consumedAutoOpenPinning = true
            showPinningSheet = true
        }
    }

    val pinningSheetVisible = showPinningSheet && !isDemo
    LaunchedEffect(pinningSheetVisible) {
        if (pinningSheetVisible) {
            onAction(SettingsAction.QuickAccessPinningOpened)
        }
    }

    QuickAccessPinningBottomSheet(
        visible = pinningSheetVisible,
        pinningCapabilities = pinningCapabilities,
        onAction = onAction,
        onOpenDialog = onOpenDialog,
        onDismiss = { showPinningSheet = false },
    )

    ShareToFastMaskBottomSheet(
        visible = showShareGuidanceSheet,
        onDismiss = { showShareGuidanceSheet = false },
    )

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
                label = stringResource(R.string.settings_default_prefix_title),
                supporting = defaultPrefix.ifEmpty { stringResource(R.string.settings_default_prefix_empty) },
                leading = { Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.DEFAULT_PREFIX) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_pin_title),
                supporting = stringResource(R.string.settings_quick_access_pin_description),
                leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = { showPinningSheet = true },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_quick_access_share_title),
                supporting = stringResource(R.string.settings_quick_access_share_description),
                leading = { Icon(Icons.Outlined.Share, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { showShareGuidanceSheet = true },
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
    }
}

@Composable
private fun QuickAccessPinningBottomSheet(
    visible: Boolean,
    pinningCapabilities: QuickAccessPinningCapabilities,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
    onDismiss: () -> Unit,
) {
    ExpressiveModalBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        skipPartiallyExpanded = true,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        val select: (() -> Unit) -> Unit = { perform ->
            if (isActive) {
                requestDismissAndRun(perform)
            }
        }
        QuickAccessPinningSheetContent(
            pinningCapabilities = pinningCapabilities,
            onAddQuickSettingsTile = {
                select {
                    if (pinningCapabilities.canRequestAddTile) {
                        onAction(
                            SettingsAction.AddQuickSettingsTile {
                                onOpenDialog(SettingsDialog.TILE_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.TILE_MANUAL)
                    }
                }
            },
            onAddCustomMaskTile = {
                select {
                    if (pinningCapabilities.canRequestAddTile) {
                        onAction(
                            SettingsAction.AddCustomMaskTile {
                                onOpenDialog(SettingsDialog.CUSTOM_TILE_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.CUSTOM_TILE_MANUAL)
                    }
                }
            },
            onPinShortcut = {
                select {
                    if (pinningCapabilities.canPinShortcut) {
                        onAction(
                            SettingsAction.PinShortcut {
                                onOpenDialog(SettingsDialog.SHORTCUT_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.SHORTCUT_MANUAL)
                    }
                }
            },
            onPinCustomMaskShortcut = {
                select {
                    if (pinningCapabilities.canPinShortcut) {
                        onAction(
                            SettingsAction.PinCustomMaskShortcut {
                                onOpenDialog(SettingsDialog.CUSTOM_SHORTCUT_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.CUSTOM_SHORTCUT_MANUAL)
                    }
                }
            },
            onPinWidget = {
                select {
                    if (pinningCapabilities.canPinWidget) {
                        onAction(
                            SettingsAction.PinWidget {
                                onOpenDialog(SettingsDialog.WIDGET_MANUAL)
                            },
                        )
                    } else {
                        onOpenDialog(SettingsDialog.WIDGET_MANUAL)
                    }
                }
            },
        )
    }
}

@Composable
private fun QuickAccessPinningSheetContent(
    pinningCapabilities: QuickAccessPinningCapabilities,
    onAddQuickSettingsTile: () -> Unit,
    onAddCustomMaskTile: () -> Unit,
    onPinShortcut: () -> Unit,
    onPinCustomMaskShortcut: () -> Unit,
    onPinWidget: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.settings_quick_access_pin_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .screenHeading(),
        )
        Spacer(Modifier.height(16.dp))
        SegmentedGroup(count = 5) { index ->
            when (index) {
                0 -> SettingsRow(
                    index = index,
                    count = 5,
                    label = stringResource(R.string.settings_quick_access_tile_title),
                    supporting = stringResource(
                        if (pinningCapabilities.canRequestAddTile) {
                            R.string.settings_quick_access_tile_description
                        } else {
                            R.string.settings_quick_access_tile_manual_summary
                        },
                    ),
                    leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = onAddQuickSettingsTile,
                )
                1 -> SettingsRow(
                    index = index,
                    count = 5,
                    label = stringResource(R.string.settings_quick_access_custom_tile_title),
                    supporting = stringResource(
                        if (pinningCapabilities.canRequestAddTile) {
                            R.string.settings_quick_access_custom_tile_description
                        } else {
                            R.string.settings_quick_access_custom_tile_manual_summary
                        },
                    ),
                    leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = onAddCustomMaskTile,
                )
                2 -> SettingsRow(
                    index = index,
                    count = 5,
                    label = stringResource(R.string.settings_quick_access_shortcut_title),
                    supporting = stringResource(
                        if (pinningCapabilities.canPinShortcut) {
                            R.string.settings_quick_access_shortcut_description
                        } else {
                            R.string.settings_quick_access_shortcut_manual_summary
                        },
                    ),
                    leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = onPinShortcut,
                )
                3 -> SettingsRow(
                    index = index,
                    count = 5,
                    label = stringResource(R.string.settings_quick_access_custom_shortcut_title),
                    supporting = stringResource(
                        if (pinningCapabilities.canPinShortcut) {
                            R.string.settings_quick_access_custom_shortcut_description
                        } else {
                            R.string.settings_quick_access_custom_shortcut_manual_summary
                        },
                    ),
                    leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = onPinCustomMaskShortcut,
                )
                else -> SettingsRow(
                    index = index,
                    count = 5,
                    label = stringResource(R.string.settings_quick_access_widget_title),
                    supporting = stringResource(
                        if (pinningCapabilities.canPinWidget) {
                            R.string.settings_quick_access_widget_description
                        } else {
                            R.string.settings_quick_access_widget_manual_summary
                        },
                    ),
                    leading = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
                    trailing = { ChevronIcon() },
                    onClick = onPinWidget,
                )
            }
        }
    }
}
