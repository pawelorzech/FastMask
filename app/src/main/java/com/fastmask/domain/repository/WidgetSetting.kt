package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

/** The user's explicit consent to list masked addresses on the home screen widget. Off until chosen. */
interface WidgetSetting {
    val showAddresses: Flow<Boolean>
    suspend fun setShowAddresses(show: Boolean)
}
