package com.fastmask.data.repository

import com.fastmask.core.IoDispatcher
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.PinnedMasksRepository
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
class PinnedMasksRepositoryImpl @Inject constructor(
    private val store: PinnedMasksStore,
    private val tokenStorage: TokenStorage,
    private val sessionRepository: SessionRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PinnedMasksRepository {

    private val demoPinnedIds = MutableStateFlow<Set<String>>(emptySet())

    override val pinnedIds: Flow<Set<String>> = sessionRepository.session
        .flatMapLatest { session ->
            when (session) {
                Session.ACCOUNT -> {
                    demoPinnedIds.value = emptySet()
                    store.pinnedIds(::currentOwner).flowOn(ioDispatcher)
                }
                Session.DEMO -> demoPinnedIds
                Session.SIGNED_OUT -> {
                    demoPinnedIds.value = emptySet()
                    flowOf(emptySet())
                }
            }
        }
        .distinctUntilChanged()

    override suspend fun setPinned(id: String, pinned: Boolean) {
        setPinned(setOf(id), pinned, expectedGeneration = null)
    }

    override suspend fun setPinned(ids: Set<String>, pinned: Boolean) {
        setPinned(ids, pinned, expectedGeneration = null)
    }

    override suspend fun setPinned(id: String, pinned: Boolean, expectedGeneration: Long?) {
        setPinned(setOf(id), pinned, expectedGeneration)
    }

    override suspend fun setPinned(ids: Set<String>, pinned: Boolean, expectedGeneration: Long?) {
        if (ids.isEmpty()) return
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoPinnedIds.update { current -> if (pinned) current + ids else current - ids }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.setPinned(owner, ids, pinned)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun togglePinned(id: String): Boolean =
        togglePinned(id, expectedGeneration = null)

    override suspend fun togglePinned(id: String, expectedGeneration: Long?): Boolean =
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
                    false
                } else {
                    var nowPinned = false
                    demoPinnedIds.update { current ->
                        nowPinned = id !in current
                        if (nowPinned) current + id else current - id
                    }
                    nowPinned
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.withCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext false
                        store.togglePinned(owner, id)
                    }
                } ?: false
            }
            Session.SIGNED_OUT -> false
        }

    override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) return
                demoPinnedIds.update { current ->
                    if (current.isEmpty()) current else current.filterTo(LinkedHashSet()) { it in validIds }
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfCurrentAccount(generation) {
                    withContext(ioDispatcher) {
                        val owner = currentOwner() ?: return@withContext
                        store.prune(owner, validIds)
                    }
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun clear() {
        demoPinnedIds.value = emptySet()
        withContext(ioDispatcher) {
            store.clear()
        }
    }

    private fun currentOwner(): String? {
        val token = tokenStorage.getToken() ?: return null
        return sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()
    }
}
