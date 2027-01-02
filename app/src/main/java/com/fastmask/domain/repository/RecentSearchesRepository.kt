package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

enum class ClearRecentSearchesResult {
    /** Clear was accepted for the active session/generation and durably persisted. */
    CLEARED,
    /** Clear was dropped because the session or account generation changed. */
    STALE,
    /** Durable removal failed; persisted history may still exist and can be retried. */
    FAILED,
}

interface RecentSearchesRepository {
    val recentSearches: Flow<List<String>>

    suspend fun record(query: String, expectedGeneration: Long? = null)

    suspend fun remove(query: String, expectedGeneration: Long? = null)

    suspend fun clear(expectedGeneration: Long? = null): ClearRecentSearchesResult
}

object NoOpRecentSearchesRepository : RecentSearchesRepository {
    override val recentSearches: Flow<List<String>> = flowOf(emptyList())
    override suspend fun record(query: String, expectedGeneration: Long?) = Unit
    override suspend fun remove(query: String, expectedGeneration: Long?) = Unit
    override suspend fun clear(expectedGeneration: Long?): ClearRecentSearchesResult =
        ClearRecentSearchesResult.CLEARED
}
