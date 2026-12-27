package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

interface PinnedMasksRepository {
    val pinnedIds: Flow<Set<String>>
    suspend fun setPinned(id: String, pinned: Boolean)
    suspend fun setPinned(ids: Set<String>, pinned: Boolean)
    suspend fun setPinned(id: String, pinned: Boolean, expectedGeneration: Long?) {
        setPinned(setOf(id), pinned, expectedGeneration)
    }
    suspend fun setPinned(ids: Set<String>, pinned: Boolean, expectedGeneration: Long?) {
        setPinned(ids, pinned)
    }
    suspend fun togglePinned(id: String): Boolean
    suspend fun togglePinned(id: String, expectedGeneration: Long?): Boolean = togglePinned(id)
    suspend fun prune(validIds: Set<String>, expectedGeneration: Long? = null)
    suspend fun clear()
}
