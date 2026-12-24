package com.fastmask.domain.repository

data class NotificationStatus(
    val canPost: Boolean,
    val notificationsEnabled: Boolean,
    val postPermissionGranted: Boolean,
    val requiresRuntimePermission: Boolean,
    val quickMaskChannelEnabled: Boolean = true,
    val watchedMaskChannelEnabled: Boolean = true,
)

interface NotificationStatusProvider {
    fun currentStatus(): NotificationStatus
}
