package com.fastmask.testutil

import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.RecentSearchesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class FakeRecentSearchesRepository(
    initial: List<String> = emptyList(),
) : RecentSearchesRepository {
    private val _recentSearches = MutableStateFlow(initial)
    override val recentSearches: Flow<List<String>> = _recentSearches.asStateFlow()

    val current: List<String> get() = _recentSearches.value
    var clearCalls: Int = 0
        private set
    var nextClearResult: ClearRecentSearchesResult = ClearRecentSearchesResult.CLEARED
    var nextClearFailure: Throwable? = null
    val recordedGenerations: MutableList<Long?> = mutableListOf()

    override suspend fun record(query: String, expectedGeneration: Long?) {
        recordedGenerations += expectedGeneration
        _recentSearches.update { current -> RecentSearchesStore.addQuery(current, query) }
    }

    override suspend fun remove(query: String, expectedGeneration: Long?) {
        _recentSearches.update { current -> RecentSearchesStore.removeQuery(current, query) }
    }

    override suspend fun clear(expectedGeneration: Long?): ClearRecentSearchesResult {
        clearCalls++
        nextClearFailure?.let { throw it }
        val result = nextClearResult
        if (result == ClearRecentSearchesResult.CLEARED) {
            _recentSearches.value = emptyList()
        }
        return result
    }
}
