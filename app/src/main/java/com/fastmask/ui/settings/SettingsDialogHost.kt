package com.fastmask.ui.settings

import androidx.annotation.StringRes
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
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TouchApp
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.pro.style
import kotlinx.coroutines.launch

internal enum class SettingsDialog {
    THEME_MODE,
    LANGUAGE,
    ROW_METADATA,
    DEFAULT_PREFIX,
    ROW_TAP_ACTION,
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
        SettingsDialog.THEME_MODE -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.settings_theme),
                icon = Icons.Outlined.Contrast,
                options = ThemeMode.entries,
                selected = state.themeMode,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(SettingsAction.SelectThemeMode(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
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
        SettingsDialog.ROW_METADATA -> {
            RowMetadataDialog(
                selected = state.visibleRowMetadata,
                onSave = { fields ->
                    onAction(SettingsAction.SetVisibleRowMetadata(fields))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.DEFAULT_PREFIX -> {
            DefaultPrefixDialog(
                currentPrefix = state.defaultPrefix,
                onSave = { prefix ->
                    onAction(SettingsAction.SetDefaultPrefix(prefix))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.ROW_TAP_ACTION -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.settings_tap_mask),
                icon = Icons.Outlined.TouchApp,
                options = RowTapAction.entries,
                selected = state.rowTapAction,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(SettingsAction.SelectRowTapAction(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.SWIPE_START_TO_END -> {
            SettingsRadioPickerDialog(
                title = stringResource(swipeDirection.startToEndTitle),
                icon = swipeDirection.startToEndIcon,
                options = SwipeAction.entries,
                selected = state.swipeStartToEnd,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(SettingsAction.SelectSwipeStartToEnd(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.SWIPE_END_TO_START -> {
            SettingsRadioPickerDialog(
                title = stringResource(swipeDirection.endToStartTitle),
                icon = swipeDirection.endToStartIcon,
                options = SwipeAction.entries,
                selected = state.swipeEndToStart,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(SettingsAction.SelectSwipeEndToStart(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.WATCH_INTERVAL -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.settings_watch_interval_title),
                icon = Icons.Outlined.Schedule,
                options = WatchInterval.entries,
                selected = state.watchInterval,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(SettingsAction.SelectWatchInterval(it))
                    onDismissDialog()
                },
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.APP_LOCK_TIMEOUT -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.settings_app_lock_timeout),
                icon = Icons.Outlined.Timer,
                options = AppLockTimeout.entries,
                selected = state.appLockTimeout,
                labelOf = { stringResource(it.labelRes) },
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
            SettingsInfoDialog(
                icon = ProFeature.APP_LOCK.style.icon,
                titleRes = R.string.settings_app_lock,
                messageRes = R.string.settings_app_lock_unavailable,
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.TILE_MANUAL -> {
            SettingsInfoDialog(
                icon = Icons.Outlined.DashboardCustomize,
                titleRes = R.string.settings_quick_access_tile_title,
                messageRes = R.string.settings_quick_access_tile_manual_instructions,
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.CUSTOM_TILE_MANUAL -> {
            SettingsInfoDialog(
                icon = Icons.Outlined.DashboardCustomize,
                titleRes = R.string.settings_quick_access_custom_tile_title,
                messageRes = R.string.settings_quick_access_custom_tile_manual_instructions,
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.SHORTCUT_MANUAL -> {
            SettingsInfoDialog(
                icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
                titleRes = R.string.settings_quick_access_shortcut_title,
                messageRes = R.string.settings_quick_access_shortcut_manual_instructions,
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.CUSTOM_SHORTCUT_MANUAL -> {
            SettingsInfoDialog(
                icon = Icons.AutoMirrored.Outlined.AddToHomeScreen,
                titleRes = R.string.settings_quick_access_custom_shortcut_title,
                messageRes = R.string.settings_quick_access_custom_shortcut_manual_instructions,
                onDismiss = onDismissDialog,
            )
        }
        SettingsDialog.WIDGET_MANUAL -> {
            SettingsInfoDialog(
                icon = Icons.Outlined.Widgets,
                titleRes = R.string.settings_quick_access_widget_title,
                messageRes = R.string.settings_quick_access_widget_manual_instructions,
                onDismiss = onDismissDialog,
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
            title = stringResource(R.string.settings_notification_rationale_title),
            message = stringResource(R.string.settings_notification_rationale_message),
            confirmText = stringResource(R.string.quick_mask_notification_rationale_confirm),
            dismissText = stringResource(R.string.quick_mask_notification_rationale_dismiss),
            onConfirm = { onAction(SettingsAction.ConfirmNotificationRationale) },
            onDismiss = { onAction(SettingsAction.DismissNotificationRationale) },
            destructive = false,
            confirmHaptic = true,
            icon = Icons.Outlined.Notifications,
        )
    }

    SettingsBackupDialogHost(
        backupState = state.backupRestore,
        onAction = onAction,
    )
}

@Composable
private fun SettingsInfoDialog(
    icon: ImageVector,
    @StringRes titleRes: Int,
    @StringRes messageRes: Int,
    onDismiss: () -> Unit,
) {
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, contentDescription = null) },
        title = { Text(stringResource(titleRes)) },
        text = { Text(stringResource(messageRes)) },
        confirmButton = {
            DialogTextButton(
                text = stringResource(R.string.action_ok),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun <T> SettingsRadioPickerDialog(
    title: String,
    icon: ImageVector,
    options: List<T>,
    selected: T,
    labelOf: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                options.forEach { option ->
                    SettingsRadioOptionRow(
                        label = labelOf(option),
                        isSelected = option == selected,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                            onSelect(option)
                        },
                    )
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

@Composable
internal fun SettingsRadioOptionRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            // TalkBack must announce which option is active, not just a list
            // of identically-labelled buttons.
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = isSelected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
