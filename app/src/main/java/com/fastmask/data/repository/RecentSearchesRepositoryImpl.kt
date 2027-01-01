package com.fastmask.data.repository

import com.fastmask.core.IoDispatcher
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class RecentSearchesRepositoryImpl @Inject constructor(
    private val store: RecentSearchesStore,
    private val tokenStorage: TokenStorage,
    private val sessionRepository: SessionRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : RecentSearchesRepository {

    private val demoRecentSearches = MutableStateFlow<List<String>>(emptyList())

    override val recentSearches: Flow<List<String>> = sessionRepository.session
        .flatMapLatest { session ->
            when (session) {
                Session.ACCOUNT -> {
                    demoRecentSearches.value = emptyList()
                    store.recentSearches(::currentOwner).flowOn(ioDispatcher)
                }
                Session.DEMO -> demoRecentSearches
                Session.SIGNED_OUT -> {
                    demoRecentSearches.value = emptyList()
                    flowOf(emptyList())
                }
            }
        }
        .distinctUntilChanged()

    override suspend fun record(query: String, expectedGeneration: Long?) {
        if (RecentSearchesStore.normalizeQuery(query) == null) return
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoRecentSearches.update { current -> RecentSearchesStore.addQuery(current, query) }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.record(owner, query)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun remove(query: String, expectedGeneration: Long?) {
        if (RecentSearchesStore.normalizeQuery(query) == null) return
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoRecentSearches.update { current -> RecentSearchesStore.removeQuery(current, query) }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.remove(owner, query)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun clear(expectedGeneration: Long?): ClearRecentSearchesResult {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return ClearRecentSearchesResult.STALE
        }
        return when (snapshot.session) {
            Session.DEMO -> {
                demoRecentSearches.value = emptyList()
                ClearRecentSearchesResult.CLEARED
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: snapshot.accountGeneration
                val cleared = sessionRepository.withCurrentAccount(generation) {
                    withContext(ioDispatcher) { store.clear() }
                }
                when (cleared) {
                    true -> ClearRecentSearchesResult.CLEARED
                    false -> ClearRecentSearchesResult.FAILED
                    null -> ClearRecentSearchesResult.STALE
                }
            }
            Session.SIGNED_OUT -> ClearRecentSearchesResult.STALE
        }
    }

    private fun currentOwner(): String? {
        val token = tokenStorage.getToken() ?: return null
        return sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()
    }
}
