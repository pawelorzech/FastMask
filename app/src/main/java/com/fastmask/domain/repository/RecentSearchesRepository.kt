package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface RecentSearchesRepository {
    val recentSearches: Flow<List<String>>
    suspend fun record(query: String, expectedGeneration: Long? = null)
    suspend fun remove(query: String, expectedGeneration: Long? = null)
    suspend fun clear(expectedGeneration: Long? = null)
}

internal object NoOpRecentSearchesRepository : RecentSearchesRepository {
    override val recentSearches: Flow<List<String>> = flowOf(emptyList())
    override suspend fun record(query: String, expectedGeneration: Long?) = Unit
    override suspend fun remove(query: String, expectedGeneration: Long?) = Unit
    override suspend fun clear(expectedGeneration: Long?) = Unit
}
