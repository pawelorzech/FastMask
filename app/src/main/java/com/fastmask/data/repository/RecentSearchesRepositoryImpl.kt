package com.fastmask.data.repository

import com.fastmask.core.IoDispatcher
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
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

    override val recentSearches: Flow<List<String>> = combine(
        sessionRepository.session,
        sessionRepository.accountGenerationFlow,
    ) { session, generation -> session to generation }
        .flatMapLatest { (session, _) ->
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
        val normalized = RecentSearchesStore.normalizeQuery(query) ?: return
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoRecentSearches.update { current ->
                    RecentSearchesStore.addQuery(current, normalized)
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.record(owner, normalized)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun remove(query: String, expectedGeneration: Long?) {
        val normalized = RecentSearchesStore.normalizeQuery(query) ?: return
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoRecentSearches.update { current ->
                    RecentSearchesStore.removeQuery(current, normalized)
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.remove(owner, normalized)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun clear(expectedGeneration: Long?) {
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoRecentSearches.value = emptyList()
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        store.clear()
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    private fun currentOwner(): String? {
        val token = tokenStorage.getToken() ?: return null
        return sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()
    }
}
