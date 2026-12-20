package com.fastmask.domain.repository

data class NotificationStatus(
    val canPost: Boolean,
    val notificationsEnabled: Boolean,
    val postPermissionGranted: Boolean,
    val requiresRuntimePermission: Boolean,
)

interface NotificationStatusProvider {
    fun currentStatus(): NotificationStatus
}
