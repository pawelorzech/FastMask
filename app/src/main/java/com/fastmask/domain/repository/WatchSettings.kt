package com.fastmask.domain.repository

import com.fastmask.domain.model.WatchInterval
import kotlinx.coroutines.flow.Flow

interface WatchSettings {
    val checkInterval: Flow<WatchInterval>
    suspend fun currentCheckInterval(): WatchInterval
    suspend fun setCheckInterval(interval: WatchInterval)
}
