package com.fastmask.ui.common

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.quickmask.QuickMaskPolicy

internal enum class WatchNotificationAction {
    REQUEST_PERMISSION,
    OPEN_SETTINGS,
    OPEN_CHANNEL_SETTINGS,
}

internal fun NotificationStatus.policySdkInt(): Int =
    if (requiresRuntimePermission) {
        QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
    } else {
        QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK - 1
    }

internal suspend fun resolveNotificationPermissionAction(
    status: NotificationStatus,
    notificationPromptSetting: NotificationPromptSetting,
    shouldShowRationale: Boolean,
): QuickMaskPolicy.SettingsNotificationAction {
    val alreadyAsked = runSuspendCatching { notificationPromptSetting.notificationPromptShown() }
        .getOrDefault(true)
    return QuickMaskPolicy.resolveSettingsNotificationAction(
        sdkInt = status.policySdkInt(),
        canPost = status.canPost,
        postPermissionGranted = status.postPermissionGranted,
        alreadyAsked = alreadyAsked,
        shouldShowRationale = shouldShowRationale,
    )
}

internal suspend fun resolveWatchNotificationAction(
    status: NotificationStatus,
    notificationPromptSetting: NotificationPromptSetting,
    shouldShowRationale: Boolean,
): WatchNotificationAction? {
    if (status.canPostWatchAlerts) return null
    if (status.watchChannelMuted) return WatchNotificationAction.OPEN_CHANNEL_SETTINGS
    return when (
        resolveNotificationPermissionAction(
            status = status,
            notificationPromptSetting = notificationPromptSetting,
            shouldShowRationale = shouldShowRationale,
        )
    ) {
        QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION ->
            WatchNotificationAction.REQUEST_PERMISSION
        QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS ->
            WatchNotificationAction.OPEN_SETTINGS
    }
}
