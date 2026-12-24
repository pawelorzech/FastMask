package com.fastmask.data.local

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.quickmask.QuickMaskPolicy
import com.fastmask.watch.isWatchChannelEnabled
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SystemNotificationStatusProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : NotificationStatusProvider {

    override fun currentStatus(): NotificationStatus {
        val sdkInt = Build.VERSION.SDK_INT
        val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val requiresRuntimePermission = sdkInt >= QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
        val postPermissionGranted = !requiresRuntimePermission ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        val canPost = QuickMaskPolicy.canPostNotification(
            sdkInt = sdkInt,
            notificationsEnabled = notificationsEnabled,
            postPermissionGranted = postPermissionGranted,
        )
        return NotificationStatus(
            canPost = canPost,
            notificationsEnabled = notificationsEnabled,
            postPermissionGranted = postPermissionGranted,
            requiresRuntimePermission = requiresRuntimePermission,
            watchChannelEnabled = isWatchChannelEnabled(context),
        )
    }
}
