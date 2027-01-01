package com.fastmask.data.repository

import com.fastmask.core.IoDispatcher
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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

    private data class DemoRecentSearches(
        val generation: Long,
        val queries: List<String> = emptyList(),
    )

    private val demoRecentSearches = MutableStateFlow<DemoRecentSearches?>(null)

    override val recentSearches: Flow<List<String>> = combine(
        sessionRepository.session,
        sessionRepository.accountGenerationFlow,
    ) { session, generation ->
        SessionSnapshot(session, generation)
    }
        .distinctUntilChanged()
        .flatMapLatest { snapshot ->
            when (snapshot.session) {
                Session.ACCOUNT -> store.recentSearches(::currentOwner).flowOn(ioDispatcher)
                Session.DEMO -> demoRecentSearches.map { state ->
                    if (state != null && state.generation == snapshot.accountGeneration) {
                        state.queries
                    } else {
                        emptyList()
                    }
                }
                Session.SIGNED_OUT -> flowOf(emptyList())
            }
        }
        .distinctUntilChanged()

    override suspend fun record(query: String, expectedGeneration: Long?) {
        if (RecentSearchesStore.normalizeQuery(query) == null) return
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) return
        when (snapshot.session) {
            Session.DEMO -> {
                val generation = expectedGeneration ?: snapshot.accountGeneration
                sessionRepository.runIfNotAccount(generation) {
                    if (sessionRepository.session.value != Session.DEMO) return@runIfNotAccount
                    demoRecentSearches.update { current ->
                        val base = if (current != null && current.generation == generation) {
                            current.queries
                        } else {
                            emptyList()
                        }
                        DemoRecentSearches(
                            generation = generation,
                            queries = RecentSearchesStore.addQuery(base, query),
                        )
                    }
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: snapshot.accountGeneration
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
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) return
        when (snapshot.session) {
            Session.DEMO -> {
                val generation = expectedGeneration ?: snapshot.accountGeneration
                sessionRepository.runIfNotAccount(generation) {
                    if (sessionRepository.session.value != Session.DEMO) return@runIfNotAccount
                    demoRecentSearches.update { current ->
                        if (current == null || current.generation != generation) {
                            DemoRecentSearches(generation = generation, queries = emptyList())
                        } else {
                            DemoRecentSearches(
                                generation = generation,
                                queries = RecentSearchesStore.removeQuery(current.queries, query),
                            )
                        }
                    }
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: snapshot.accountGeneration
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
                val generation = expectedGeneration ?: snapshot.accountGeneration
                val cleared = sessionRepository.runIfNotAccount(generation) {
                    if (sessionRepository.session.value != Session.DEMO) return@runIfNotAccount false
                    demoRecentSearches.value = DemoRecentSearches(
                        generation = generation,
                        queries = emptyList(),
                    )
                    true
                }
                if (cleared == true) ClearRecentSearchesResult.CLEARED else ClearRecentSearchesResult.STALE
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
