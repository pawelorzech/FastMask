package com.fastmask.core.platform

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Opens the system settings screen for a specific notification [channelId],
 * falling back to [openAppNotificationSettings] when the channel settings
 * intent cannot be handled.
 */
fun openNotificationChannelSettings(context: Context, channelId: String): Boolean {
    val channelSettings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
    }
    if (openExternalIntent(context, channelSettings)) return true
    return openAppNotificationSettings(context)
}

/**
 * Opens this app's notification settings screen, falling back to the app details
 * screen when the notification settings intent cannot be handled.
 */
fun openAppNotificationSettings(context: Context): Boolean {
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    if (openExternalIntent(context, notificationSettings)) return true
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    return openExternalIntent(context, appDetails)
}

/**
 * Returns whether the platform suggests showing a rationale before requesting
 * `POST_NOTIFICATIONS`. Always returns `false` below Android 13 or when
 * [context] is not backed by an [Activity].
 */
fun shouldShowNotificationRationale(context: Context): Boolean =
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

/**
 * Pure notification-posting eligibility check shared across policies and notifiers.
 *
 * @param notificationsEnabled app-level notification switch (user can kill it on any version).
 * @param postPermissionGranted result of `checkSelfPermission(POST_NOTIFICATIONS)`;
 *   meaningless below Android 13, where the permission does not exist and the
 *   check answers DENIED for every app.
 */
fun canPostNotification(
    sdkInt: Int,
    notificationsEnabled: Boolean,
    postPermissionGranted: Boolean,
): Boolean {
    if (!notificationsEnabled) return false
    return sdkInt < Build.VERSION_CODES.TIRAMISU || postPermissionGranted
}

/**
 * Checks whether the app is currently allowed to post notifications on this device.
 * When [channelId] is provided and that channel already exists with
 * [NotificationManager.IMPORTANCE_NONE], returns `false`.
 */
fun canPostNotification(
    context: Context,
    manager: NotificationManagerCompat = NotificationManagerCompat.from(context),
    channelId: String? = null,
): Boolean {
    val postPermissionGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    if (
        !canPostNotification(
            sdkInt = Build.VERSION.SDK_INT,
            notificationsEnabled = manager.areNotificationsEnabled(),
            postPermissionGranted = postPermissionGranted,
        )
    ) {
        return false
    }
    if (channelId != null) {
        val systemManager = context.getSystemService(NotificationManager::class.java)
        val channel = systemManager?.getNotificationChannel(channelId)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return false
    }
    return true
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
