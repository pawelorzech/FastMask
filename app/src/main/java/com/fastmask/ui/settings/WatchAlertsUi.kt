package com.fastmask.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.domain.model.WatchInterval
import com.fastmask.ui.common.labelRes

@Composable
internal fun SettingsWatchAlertsSection(
    isDemo: Boolean,
    quickMaskNotificationsEnabled: Boolean,
    watchInterval: WatchInterval,
    watchedCount: Int,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    SettingsSection(title = stringResource(R.string.settings_watch_alerts_section)) {
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_watch_alerts_title),
                supporting = when {
                    !quickMaskNotificationsEnabled ->
                        stringResource(R.string.settings_watch_alerts_off)
                    watchedCount == 0 ->
                        stringResource(R.string.settings_watch_alerts_on_none)
                    else ->
                        stringResource(R.string.settings_watch_alerts_on_count, watchedCount)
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
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_watch_interval_title),
                supporting = stringResource(watchInterval.labelRes),
                leading = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
                trailing = { ChevronIcon() },
                enabled = !isDemo,
                onClick = { onOpenDialog(SettingsDialog.WATCH_INTERVAL) },
            )
        }
    }
}
