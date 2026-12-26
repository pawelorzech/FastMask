package com.fastmask.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.ProFeature
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.lock.canUseAppLock
import com.fastmask.ui.pro.style

@Composable
internal fun SettingsPrivacyDataSection(
    isDemo: Boolean,
    monetizationEnabled: Boolean,
    isPro: Boolean,
    appLockEnabled: Boolean?,
    appLockTimeout: AppLockTimeout,
    crashReportingEnabled: Boolean?,
    localErrorLogsEnabled: Boolean?,
    exportInFlight: Boolean,
    backupInFlight: Boolean,
    restoreInFlight: Boolean,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    val context = LocalContext.current

    SettingsSection(title = stringResource(R.string.settings_privacy_section)) {
        if (monetizationEnabled || appLockEnabled == true) {
            add { index, count ->
                // An armed lock keeps its switch even without Pro so it can always be turned off.
                when {
                    isPro || appLockEnabled == true -> {
                        SettingsToggleRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_app_lock),
                            supporting = stringResource(R.string.settings_app_lock_description),
                            leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                            // The preference alone: the switch reports the lock that is actually
                            // armed, not the entitlement behind it.
                            checked = appLockEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && isPro && !canUseAppLock(context)) {
                                    onOpenDialog(SettingsDialog.LOCK_UNAVAILABLE)
                                } else {
                                    onAction(SettingsAction.ToggleAppLock(enabled))
                                }
                            },
                        )
                    }
                    appLockEnabled == false -> {
                        SettingsRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_app_lock),
                            supporting = stringResource(R.string.pro_feature_locked),
                            leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                            trailing = { Icon(Icons.Filled.Lock, contentDescription = null) },
                            onClick = { onAction(SettingsAction.ToggleAppLock(true)) },
                        )
                    }
                    else -> {
                        // Still loading from DataStore: hold the switch slot empty rather than
                        // flashing a locked row or an inverted toggle for a lapsed Pro lock.
                        SettingsToggleRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_app_lock),
                            supporting = stringResource(R.string.settings_app_lock_description),
                            leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                            checked = null,
                            onCheckedChange = {},
                        )
                    }
                }
            }
            if (appLockEnabled == true) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_app_lock_timeout),
                        supporting = stringResource(appLockTimeout.labelRes),
                        leading = { Icon(Icons.Outlined.Timer, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        onClick = { onOpenDialog(SettingsDialog.APP_LOCK_TIMEOUT) },
                    )
                }
            }
        }
        add { index, count ->
            // Not gated on Pro: a privacy control every user must reach.
            SettingsToggleRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_crash_reporting),
                supporting = stringResource(R.string.settings_crash_reporting_description),
                leading = { Icon(Icons.Outlined.BugReport, contentDescription = null) },
                checked = crashReportingEnabled,
                onCheckedChange = { onAction(SettingsAction.ToggleCrashReporting(it)) },
            )
        }
        add { index, count ->
            // Not gated on Pro: local diagnostic logging is available to every user.
            SettingsToggleRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_local_error_logs),
                supporting = stringResource(R.string.settings_local_error_logs_description),
                leading = { Icon(Icons.Outlined.Article, contentDescription = null) },
                checked = localErrorLogsEnabled,
                onCheckedChange = { onAction(SettingsAction.ToggleLocalErrorLogs(it)) },
            )
        }
        add { index, count ->
            // Not gated on Pro: every user can inspect, share, or clear local error logs.
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_view_error_logs),
                supporting = stringResource(R.string.settings_view_error_logs_description),
                leading = { Icon(Icons.Outlined.ReceiptLong, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onAction(SettingsAction.OpenErrorLogs) },
            )
        }
    }

    if (!isDemo || monetizationEnabled) {
        SettingsSection(title = stringResource(R.string.settings_data_section)) {
            if (!isDemo) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_backup_title),
                        supporting = stringResource(R.string.settings_backup_description),
                        leading = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        showProgress = backupInFlight,
                        progressDescription = stringResource(R.string.state_working),
                        onClick = { onAction(SettingsAction.RequestBackup) },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_restore_title),
                        supporting = stringResource(R.string.settings_restore_description),
                        leading = { Icon(Icons.Outlined.Restore, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        showProgress = restoreInFlight,
                        progressDescription = stringResource(R.string.state_working),
                        onClick = { onAction(SettingsAction.RequestRestore) },
                    )
                }
            }
            if (monetizationEnabled) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_export_title),
                        supporting = if (isPro) {
                            stringResource(R.string.settings_export_description)
                        } else {
                            stringResource(R.string.pro_feature_locked)
                        },
                        leading = { Icon(ProFeature.EXPORT.style.icon, contentDescription = null) },
                        trailing = {
                            if (isPro) ChevronIcon() else Icon(Icons.Filled.Lock, contentDescription = null)
                        },
                        showProgress = exportInFlight,
                        progressDescription = stringResource(R.string.state_working),
                        onClick = { onAction(SettingsAction.RequestExport) },
                    )
                }
            }
        }
    }
}
