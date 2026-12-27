package com.fastmask.domain.repository

import com.fastmask.domain.model.SystemSearchIndexStatus
import kotlinx.coroutines.flow.StateFlow

/**
 * Manages on-device indexing of active masks into Android system search (AppSearch on API 31+)
 * and dynamic launcher shortcuts (API 26+).
 */
interface SystemSearchIndexer {
    val status: StateFlow<SystemSearchIndexStatus>
    suspend fun reindexNow()
    suspend fun purge()
}
