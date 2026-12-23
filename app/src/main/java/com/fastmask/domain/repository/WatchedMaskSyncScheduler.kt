package com.fastmask.domain.repository

import com.fastmask.domain.model.WatchInterval

interface WatchedMaskSyncScheduler {
    fun schedule(interval: WatchInterval)
    fun cancel()
}
