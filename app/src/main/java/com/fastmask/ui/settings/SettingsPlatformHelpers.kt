package com.fastmask.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.material3.SnackbarHostState
import androidx.core.app.ActivityCompat
import com.fastmask.R
import com.fastmask.core.platform.csvShareIntent
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.quickmask.QuickAccessPinning
import com.fastmask.quickmask.ShortcutPinResult
import com.fastmask.quickmask.TileAddResult
import com.fastmask.quickmask.WidgetPinResult
import com.fastmask.ui.widget.FastMaskWidgetReceiver
import com.fastmask.watch.WATCH_ACTIVITY_CHANNEL_ID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun dispatchSettingsAction(
    action: SettingsAction,
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onViewModelAction: (SettingsAction) -> Unit,
) {
    when (action) {
        SettingsAction.NavigateBack -> onNavigateBack()
        is SettingsAction.AddQuickSettingsTile -> handleQuickAccessTilePin(
            context, scope, snackbarHostState, action.onFallbackToManual,
        ) { onViewModelAction(SettingsAction.QuickAccessPinned(it)) }
        is SettingsAction.AddCustomMaskTile -> handleCustomMaskTilePin(
            context, scope, snackbarHostState, action.onFallbackToManual,
        )
        is SettingsAction.PinShortcut -> handleQuickAccessShortcutPin(
            context, scope, snackbarHostState, action.onFallbackToManual,
        ) { onViewModelAction(SettingsAction.QuickAccessPinned(it)) }
        is SettingsAction.PinCustomMaskShortcut -> handleCustomMaskShortcutPin(
            context, scope, snackbarHostState, action.onFallbackToManual,
        )
        is SettingsAction.PinWidget -> handleQuickAccessWidgetPin(
            context, scope, snackbarHostState, action.onFallbackToManual,
        ) { onViewModelAction(SettingsAction.QuickAccessPinned(it)) }
        is SettingsAction.QuickMaskNotificationsClicked -> onViewModelAction(
            SettingsAction.QuickMaskNotificationsClicked(shouldShowNotificationRationale(context)),
        )
        is SettingsAction.WatchAlertsNotificationsClicked -> onViewModelAction(
            SettingsAction.WatchAlertsNotificationsClicked(shouldShowNotificationRationale(context)),
        )
        else -> onViewModelAction(action)
    }
}

internal fun requestNotificationPermissionOrOpenSettings(
    context: Context,
    launcher: ActivityResultLauncher<String>,
    noAppForLinkMessage: String,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onLaunched: () -> Unit,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val launched = runCatching {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }.isSuccess
        if (launched) onLaunched()
    } else if (!openAppNotificationSettings(context)) {
        scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
    }
}

internal fun handleQuickAccessTilePin(
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onFallbackToManual: () -> Unit,
    onPinned: (shouldShowRationale: Boolean) -> Unit,
) {
    QuickAccessPinning.requestAddQuickSettingsTile(context) { result ->
        when (result) {
            TileAddResult.ADDED -> {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_quick_access_tile_added))
                }
                onPinned(shouldShowNotificationRationale(context))
            }
            TileAddResult.ALREADY_ADDED -> {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.settings_quick_access_tile_already_added),
                    )
                }
                onPinned(shouldShowNotificationRationale(context))
            }
            TileAddResult.CANCELLED -> Unit
            TileAddResult.UNSUPPORTED,
            TileAddResult.FAILED -> onFallbackToManual()
        }
    }
}

internal fun handleCustomMaskTilePin(
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onFallbackToManual: () -> Unit,
) {
    QuickAccessPinning.requestAddCustomMaskTile(context) { result ->
        when (result) {
            TileAddResult.ADDED -> {
                scope.launch {
                    snackbarHostState.showSnackbar(context.getString(R.string.settings_quick_access_tile_added))
                }
            }
            TileAddResult.ALREADY_ADDED -> {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        context.getString(R.string.settings_quick_access_tile_already_added),
                    )
                }
            }
            TileAddResult.CANCELLED -> Unit
            TileAddResult.UNSUPPORTED,
            TileAddResult.FAILED -> onFallbackToManual()
        }
    }
}

internal fun handleQuickAccessShortcutPin(
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onFallbackToManual: () -> Unit,
    onPinned: (shouldShowRationale: Boolean) -> Unit,
) {
    when (QuickAccessPinning.requestPinQuickMaskShortcut(context)) {
        ShortcutPinResult.REQUESTED -> {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.settings_quick_access_shortcut_requested))
            }
            onPinned(shouldShowNotificationRationale(context))
        }
        ShortcutPinResult.UNSUPPORTED -> onFallbackToManual()
    }
}

internal fun handleCustomMaskShortcutPin(
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onFallbackToManual: () -> Unit,
) {
    when (QuickAccessPinning.requestPinCustomMaskShortcut(context)) {
        ShortcutPinResult.REQUESTED -> {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.settings_quick_access_shortcut_requested))
            }
        }
        ShortcutPinResult.UNSUPPORTED -> onFallbackToManual()
    }
}

internal fun handleQuickAccessWidgetPin(
    context: Context,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onFallbackToManual: () -> Unit,
    onPinned: (shouldShowRationale: Boolean) -> Unit,
) {
    val provider = ComponentName(context, FastMaskWidgetReceiver::class.java)
    when (QuickAccessPinning.requestPinWidget(context, provider)) {
        WidgetPinResult.REQUESTED -> {
            scope.launch {
                snackbarHostState.showSnackbar(context.getString(R.string.settings_quick_access_widget_requested))
            }
            onPinned(shouldShowNotificationRationale(context))
        }
        WidgetPinResult.UNSUPPORTED -> onFallbackToManual()
    }
}

internal fun shareExportedCsv(
    context: Context,
    file: java.io.File,
    chooserTitle: String,
    writeFailedMessage: String,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
) {
    runCatching {
        val send = csvShareIntent(context, file)
        context.startActivity(Intent.createChooser(send, chooserTitle))
    }.onFailure {
        scope.launch { snackbarHostState.showSnackbar(writeFailedMessage) }
    }
}

internal fun openWatchChannelSettings(context: Context): Boolean {
    val channelSettings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, WATCH_ACTIVITY_CHANNEL_ID)
    }
    if (openExternalIntent(context, channelSettings)) return true
    return openAppNotificationSettings(context)
}

internal fun openAppNotificationSettings(context: Context): Boolean {
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    if (openExternalIntent(context, notificationSettings)) return true
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    return openExternalIntent(context, appDetails)
}

internal fun shouldShowNotificationRationale(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.findActivity()?.let { activity ->
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } ?: false
    } else {
        false
    }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
