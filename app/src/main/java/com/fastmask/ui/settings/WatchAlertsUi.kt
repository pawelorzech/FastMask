package com.fastmask.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.NotificationsPaused
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.domain.model.WatchInterval
import com.fastmask.ui.common.labelRes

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
        if (watchedCount == 0 && !isDemo) {
            add { index, count ->
                StaticSegment(index, count) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.settings_watch_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        if (watchedCount > 0 || watchInterval != WatchInterval.DEFAULT) {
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
}
