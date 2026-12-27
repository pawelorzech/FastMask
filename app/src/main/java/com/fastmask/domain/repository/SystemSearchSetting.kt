package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

/** The user's explicit opt-in to index active masks in Android system search. Off until chosen. */
interface SystemSearchSetting {
    val enabled: Flow<Boolean>
    suspend fun setEnabled(enabled: Boolean)
}
