package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.WatchInterval
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.components.DialogTextButton

@Composable
internal fun SettingsNotificationsSection(
    isDemo: Boolean,
    notificationStatus: SettingsNotificationStatus,
    watchInterval: WatchInterval,
    watchedCount: Int,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    SettingsSection(title = stringResource(R.string.settings_notifications_section)) {
        add { index, count ->
            // Not gated on Pro: every user can recover Quick Mask Undo and watched mask alerts.
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_notifications_title),
                supporting = if (isDemo) {
                    stringResource(R.string.settings_watch_alerts_demo)
                } else {
                    when (notificationStatus) {
                        SettingsNotificationStatus.APP_OFF ->
                            stringResource(R.string.settings_notifications_off)
                        SettingsNotificationStatus.CHANNELS_OFF ->
                            stringResource(R.string.settings_notifications_channels_off)
                        SettingsNotificationStatus.QUICK_MASK_ONLY ->
                            stringResource(R.string.settings_notifications_quick_mask_only)
                        SettingsNotificationStatus.WATCHED_ALERTS_ONLY -> if (watchedCount == 0) {
                            stringResource(R.string.settings_notifications_watched_only)
                        } else {
                            stringResource(R.string.settings_notifications_watched_only_count, watchedCount)
                        }
                        SettingsNotificationStatus.ALL_ON -> if (watchedCount == 0) {
                            stringResource(R.string.settings_notifications_on)
                        } else {
                            stringResource(R.string.settings_notifications_on_watched, watchedCount)
                        }
                    }
                },
                leading = {
                    Icon(
                        imageVector = if (isDemo) {
                            Icons.Outlined.NotificationsOff
                        } else {
                            when (notificationStatus) {
                                SettingsNotificationStatus.ALL_ON -> Icons.Outlined.Notifications
                                SettingsNotificationStatus.QUICK_MASK_ONLY,
                                SettingsNotificationStatus.WATCHED_ALERTS_ONLY,
                                -> Icons.Outlined.NotificationsPaused
                                SettingsNotificationStatus.CHANNELS_OFF,
                                SettingsNotificationStatus.APP_OFF,
                                -> Icons.Outlined.NotificationsOff
                            }
                        },
                        contentDescription = null,
                    )
                },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = { onAction(SettingsAction.NotificationsClicked()) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_watch_interval_title),
                supporting = if (isDemo) {
                    stringResource(R.string.settings_watch_alerts_demo)
                } else {
                    stringResource(watchInterval.labelRes)
                },
                leading = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = { onOpenDialog(SettingsDialog.WATCH_INTERVAL) },
            )
        }
    }
}

@Composable
internal fun WatchIntervalPickerDialog(
    selected: WatchInterval,
    onSelect: (WatchInterval) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_watch_interval_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                WatchInterval.entries.forEach { interval ->
                    val isSelected = interval == selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                                    onSelect(interval)
                                },
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(interval.labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            DialogTextButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}
