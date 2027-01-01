package com.fastmask.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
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
    hasRecentSearches: Boolean = false,
    exportInFlight: Boolean,
    backupInFlight: Boolean,
    restoreInFlight: Boolean,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
    onOpenMaskHygiene: () -> Unit = {},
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
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_clear_search_history),
                supporting = stringResource(R.string.settings_clear_search_history_description),
                leading = { Icon(Icons.Outlined.History, contentDescription = null) },
                enabled = hasRecentSearches,
                onClick = { onAction(SettingsAction.ClearSearchHistory) },
            )
        }
    }

    SettingsSection(title = stringResource(R.string.settings_data_section)) {
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.list_hygiene_title),
                supporting = stringResource(R.string.list_hygiene_action_description),
                leading = { Icon(Icons.Outlined.CleaningServices, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = onOpenMaskHygiene,
            )
        }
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
