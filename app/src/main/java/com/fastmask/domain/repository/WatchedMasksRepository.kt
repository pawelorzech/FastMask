package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow
import java.time.Instant

interface WatchedMasksRepository {
    val watchedIds: Flow<Set<String>>
    val watchedWatermarks: Flow<Map<String, Long>>
    suspend fun currentWatermarks(): Map<String, Long>
    suspend fun setWatched(id: String, watched: Boolean, lastMessageAt: Instant? = null)
    suspend fun toggleWatched(id: String, lastMessageAt: Instant? = null): Boolean
    suspend fun updateWatermarksAndPrune(updatedWatermarks: Map<String, Long>, validIds: Set<String>)
    suspend fun prune(validIds: Set<String>)
    suspend fun clear()
}
