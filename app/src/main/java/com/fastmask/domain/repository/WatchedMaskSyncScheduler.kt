package com.fastmask.domain.repository

import com.fastmask.domain.model.WatchInterval

interface WatchedMaskSyncScheduler {
    suspend fun schedule(interval: WatchInterval)
    suspend fun cancel()
}
