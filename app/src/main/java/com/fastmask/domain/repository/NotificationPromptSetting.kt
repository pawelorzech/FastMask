package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

interface NotificationPromptSetting {
    val quickMaskUsed: Flow<Boolean>

    suspend fun notificationPromptShown(): Boolean

    suspend fun setNotificationPromptShown(shown: Boolean)

    suspend fun notificationRationaleDismissed(): Boolean

    suspend fun setNotificationRationaleDismissed(dismissed: Boolean)

    suspend fun quickMaskUsed(): Boolean

    suspend fun setQuickMaskUsed(used: Boolean)
}
