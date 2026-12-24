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
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.ProFeature
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.pro.style
import kotlinx.coroutines.launch

internal enum class SettingsDialog {
    LANGUAGE,
    SWIPE_START_TO_END,
    SWIPE_END_TO_START,
    WATCH_INTERVAL,
    APP_LOCK_TIMEOUT,
    LOCK_UNAVAILABLE,
    LOGOUT,
    LICENSES,
    MORE_APPS,
    TILE_MANUAL,
    CUSTOM_TILE_MANUAL,
    SHORTCUT_MANUAL,
    CUSTOM_SHORTCUT_MANUAL,
    WIDGET_MANUAL,
}

@Composable
internal fun SettingsDialogHost(
    activeDialog: SettingsDialog?,
    state: SettingsUiState,
    moreApps: List<MoreApp>,
    snackbarHostState: SnackbarHostState,
    onDismissDialog: () -> Unit,
    onAction: (SettingsAction) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val swipeDirection = swipeDirectionUi(rtl)
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)

    when (activeDialog) {
        SettingsDialog.LANGUAGE -> {
            LanguagePickerDialog(
                selected = state.selectedLanguage,
                onSelect = {
                    onAction(SettingsAction.SelectLanguage(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.SWIPE_START_TO_END -> {
            SwipeActionPickerDialog(
                title = stringResource(swipeDirection.startToEndTitle),
                icon = swipeDirection.startToEndIcon,
                selected = state.swipeStartToEnd,
                onSelect = {
                    onAction(SettingsAction.SelectSwipeStartToEnd(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.SWIPE_END_TO_START -> {
            SwipeActionPickerDialog(
                title = stringResource(swipeDirection.endToStartTitle),
                icon = swipeDirection.endToStartIcon,
                selected = state.swipeEndToStart,
                onSelect = {
                    onAction(SettingsAction.SelectSwipeEndToStart(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.WATCH_INTERVAL -> {
            WatchIntervalPickerDialog(
                selected = state.watchInterval,
                onSelect = {
                    onAction(SettingsAction.SelectWatchInterval(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.APP_LOCK_TIMEOUT -> {
            AppLockTimeoutPickerDialog(
                selected = state.appLockTimeout,
                onSelect = {
                    onAction(SettingsAction.SelectAppLockTimeout(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.LICENSES -> {
            LicensesDialog(onDismiss = onDismissDialog)
        }
        SettingsDialog.MORE_APPS -> {
            MoreAppsDialog(
                apps = moreApps,
                onOpenApp = { app ->
                    if (!MoreApps.open(context, app.packageId)) {
                        onDismissDialog()
                        scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.LOGOUT -> {
            ConfirmDialog(
                title = stringResource(R.string.logout_confirm_title),
                message = stringResource(R.string.logout_confirm_message),
                confirmText = stringResource(R.string.settings_logout),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = {
                    onDismissDialog()
                    onAction(SettingsAction.SignOut)
                },
                onDismiss = onDismissDialog,
                icon = Icons.AutoMirrored.Filled.Logout,
            )
        }
        SettingsDialog.LOCK_UNAVAILABLE -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_app_lock)) },
                text = { Text(stringResource(R.string.settings_app_lock_unavailable)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        SettingsDialog.TILE_MANUAL -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_quick_access_tile_title)) },
                text = { Text(stringResource(R.string.settings_quick_access_tile_manual_instructions)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        SettingsDialog.CUSTOM_TILE_MANUAL -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_quick_access_custom_tile_title)) },
                text = { Text(stringResource(R.string.settings_quick_access_custom_tile_manual_instructions)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        SettingsDialog.SHORTCUT_MANUAL -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_quick_access_shortcut_title)) },
                text = { Text(stringResource(R.string.settings_quick_access_shortcut_manual_instructions)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        SettingsDialog.CUSTOM_SHORTCUT_MANUAL -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_quick_access_custom_shortcut_title)) },
                text = { Text(stringResource(R.string.settings_quick_access_custom_shortcut_manual_instructions)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        SettingsDialog.WIDGET_MANUAL -> {
            HingeAwareAlertDialog(
                onDismissRequest = onDismissDialog,
                icon = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
                title = { Text(stringResource(R.string.settings_quick_access_widget_title)) },
                text = { Text(stringResource(R.string.settings_quick_access_widget_manual_instructions)) },
                confirmButton = {
                    DialogTextButton(
                        text = stringResource(R.string.action_ok),
                        onClick = onDismissDialog,
                    )
                },
            )
        }
        null -> Unit
    }

    if (state.showExportConfirmation) {
        ConfirmDialog(
            title = stringResource(R.string.settings_export_title),
            message = stringResource(R.string.settings_export_confirm_message),
            confirmText = stringResource(R.string.settings_export_title),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = { onAction(SettingsAction.ConfirmExport) },
            onDismiss = { onAction(SettingsAction.DismissExportConfirmation) },
            destructive = false,
            icon = ProFeature.EXPORT.style.icon,
        )
    }

    if (state.showNotificationRationale) {
        ConfirmDialog(
            title = stringResource(R.string.quick_mask_notification_rationale_title),
            message = stringResource(R.string.quick_mask_notification_rationale_message),
            confirmText = stringResource(R.string.quick_mask_notification_rationale_confirm),
            dismissText = stringResource(R.string.quick_mask_notification_rationale_dismiss),
            onConfirm = { onAction(SettingsAction.ConfirmNotificationRationale) },
            onDismiss = { onAction(SettingsAction.DismissNotificationRationale) },
            destructive = false,
            confirmHaptic = true,
            icon = Icons.Outlined.Notifications,
        )
    }

    val backupState = state.backupRestore
    if (backupState.showBackupPassphraseDialog) {
        BackupPassphraseDialog(
            onConfirm = { onAction(SettingsAction.SubmitBackupPassphrase(it)) },
            onDismiss = { onAction(SettingsAction.DismissBackupPassphraseDialog) },
        )
    }

    val restoreFileName = backupState.restorePassphraseFileName
    if (restoreFileName != null) {
        RestorePassphraseDialog(
            fileName = restoreFileName,
            errorRes = backupState.restorePassphraseErrorRes,
            isDecrypting = backupState.restoreDecrypting,
            onConfirm = { onAction(SettingsAction.SubmitRestorePassphrase(it)) },
            onDismiss = { onAction(SettingsAction.DismissRestorePassphraseDialog) },
        )
    }

    val previewSummary = backupState.restorePreviewSummary
    val previewFileName = backupState.restorePreviewFileName
    if (previewSummary != null && previewFileName != null) {
        RestoreBackupBottomSheet(
            fileName = previewFileName,
            summary = previewSummary,
            selectedMode = backupState.restoreSelectedMode,
            isApplying = backupState.restoreApplying,
            onSelectMode = { onAction(SettingsAction.SelectRestoreMode(it)) },
            onConfirm = { onAction(SettingsAction.ConfirmRestore) },
            onDismiss = { onAction(SettingsAction.DismissRestorePreview) },
        )
    }
}

@Composable
internal fun AppLockTimeoutPickerDialog(
    selected: AppLockTimeout,
    onSelect: (AppLockTimeout) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Timer, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_app_lock_timeout)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                AppLockTimeout.entries.forEach { timeout ->
                    val isSelected = timeout == selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                                    onSelect(timeout)
                                },
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(timeout.labelRes),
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
