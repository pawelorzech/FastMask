package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

enum class ClearRecentSearchesResult {
    CLEARED,
    STALE,
    FAILED,
}

interface RecentSearchesRepository {
    val recentSearches: Flow<List<String>>
    suspend fun record(query: String, expectedGeneration: Long? = null)
    suspend fun remove(query: String, expectedGeneration: Long? = null)
    suspend fun clear(expectedGeneration: Long? = null): ClearRecentSearchesResult
}

internal object NoOpRecentSearchesRepository : RecentSearchesRepository {
    override val recentSearches: Flow<List<String>> = flowOf(emptyList())
    override suspend fun record(query: String, expectedGeneration: Long?) = Unit
    override suspend fun remove(query: String, expectedGeneration: Long?) = Unit
    override suspend fun clear(expectedGeneration: Long?): ClearRecentSearchesResult =
        ClearRecentSearchesResult.CLEARED
}
