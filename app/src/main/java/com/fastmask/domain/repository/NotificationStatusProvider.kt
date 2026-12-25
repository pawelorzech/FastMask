package com.fastmask.domain.repository

data class NotificationStatus(
    val canPost: Boolean,
    val notificationsEnabled: Boolean,
    val postPermissionGranted: Boolean,
    val requiresRuntimePermission: Boolean,
    val quickMaskChannelEnabled: Boolean = true,
    val watchChannelEnabled: Boolean = true,
) {
    val canPostWatchAlerts: Boolean
        get() = canPost && watchChannelEnabled

    val watchChannelMuted: Boolean
        get() = canPost && !watchChannelEnabled
}

interface NotificationStatusProvider {
    fun currentStatus(): NotificationStatus
}
