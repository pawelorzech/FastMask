package com.fastmask.data.repository

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WatchAccountSnapshot
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchSyncClaimResult
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class WatchedMasksRepositoryImpl @Inject constructor(
    private val store: WatchedMasksStore,
    private val tokenStorage: TokenStorage,
    private val sessionRepository: SessionRepository,
    private val watchSettings: WatchSettings,
    private val syncScheduler: WatchedMaskSyncScheduler,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : WatchedMasksRepository {

    private val demoWatched = MutableStateFlow<Map<String, Long>>(emptyMap())

    override val watchedWatermarks: Flow<Map<String, Long>> = sessionRepository.session
        .flatMapLatest { session ->
            when (session) {
                Session.ACCOUNT -> {
                    demoWatched.value = emptyMap()
                    store.watchedMasks(::currentOwner).flowOn(ioDispatcher)
                }
                Session.DEMO -> demoWatched
                Session.SIGNED_OUT -> {
                    demoWatched.value = emptyMap()
                    flowOf(emptyMap())
                }
            }
        }
        .distinctUntilChanged()

    override val watchedIds: Flow<Set<String>> = watchedWatermarks
        .map { it.keys }
        .distinctUntilChanged()

    override suspend fun currentWatermarks(): Map<String, Long> = when (sessionRepository.current()) {
        Session.ACCOUNT -> withContext(ioDispatcher) {
            val owner = currentOwner() ?: return@withContext emptyMap()
            store.readWatchedMasks(owner)
        }
        Session.DEMO -> demoWatched.value
        Session.SIGNED_OUT -> emptyMap()
    }

    override suspend fun currentAccountSnapshot(): WatchAccountSnapshot? {
        if (sessionRepository.current() != Session.ACCOUNT) return null
        return withContext(ioDispatcher) {
            val generation = sessionRepository.accountGeneration
            val owner = currentOwner() ?: return@withContext null
            val watermarks = store.readWatchedMasks(owner)
            if (
                sessionRepository.current() != Session.ACCOUNT ||
                sessionRepository.accountGeneration != generation ||
                currentOwner() != owner
            ) {
                return@withContext null
            }
            WatchAccountSnapshot(
                owner = owner,
                generation = generation,
                watermarks = watermarks,
            )
        }
    }

    override suspend fun isCurrentAccount(owner: String, generation: Long): Boolean {
        if (sessionRepository.current() != Session.ACCOUNT) return false
        if (sessionRepository.accountGeneration != generation) return false
        return withContext(ioDispatcher) {
            sessionRepository.current() == Session.ACCOUNT &&
                sessionRepository.accountGeneration == generation &&
                currentOwner() == owner
        }
    }

    override suspend fun <T> runIfCurrentAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = sessionRepository.runIfCurrentAccount(expectedGeneration) {
        val current = withContext(ioDispatcher) { currentOwner() }
        if (current != expectedOwner) return@runIfCurrentAccount null
        block()
    }

    override suspend fun setWatched(id: String, watched: Boolean, lastMessageAt: Instant?) {
        val watermark = lastMessageAt.toWatermark()
        when (sessionRepository.current()) {
            Session.DEMO -> demoWatched.update { current ->
                if (watched) current + (id to (current[id] ?: watermark)) else current - id
            }
            Session.ACCOUNT -> withContext(ioDispatcher) {
                val owner = currentOwner() ?: return@withContext
                val updated = store.setWatched(owner, id, watched, watermark)
                reconcileSchedule(updated.isNotEmpty())
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun toggleWatched(id: String, lastMessageAt: Instant?): Boolean {
        val watermark = lastMessageAt.toWatermark()
        return when (sessionRepository.current()) {
            Session.DEMO -> {
                var nowWatched = false
                demoWatched.update { current ->
                    nowWatched = id !in current
                    if (nowWatched) current + (id to watermark) else current - id
                }
                nowWatched
            }
            Session.ACCOUNT -> withContext(ioDispatcher) {
                val owner = currentOwner() ?: return@withContext false
                val (nowWatched, updated) = store.toggleWatched(owner, id, watermark)
                reconcileSchedule(updated.isNotEmpty())
                nowWatched
            }
            Session.SIGNED_OUT -> false
        }
    }

    override suspend fun updateWatermarksAndPrune(
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
    ) {
        when (sessionRepository.current()) {
            Session.DEMO -> demoWatched.update { current ->
                if (current.isEmpty()) return@update current
                val next = LinkedHashMap<String, Long>(current.size)
                for ((id, existing) in current) {
                    if (id !in validIds) continue
                    val proposed = updatedWatermarks[id]
                    next[id] = if (proposed != null) maxOf(existing, proposed) else existing
                }
                next
            }
            Session.ACCOUNT -> withContext(ioDispatcher) {
                val owner = currentOwner() ?: return@withContext
                val remaining = store.updateWatermarksAndPrune(owner, updatedWatermarks, validIds)
                if (remaining.isEmpty()) {
                    syncScheduler.cancel()
                }
            }
            Session.SIGNED_OUT -> syncScheduler.cancel()
        }
    }

    override suspend fun updateWatermarksAndPruneForAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
    ): WatchSyncClaimResult = runIfCurrentAccount(expectedOwner, expectedGeneration) {
        val storeResult = withContext(ioDispatcher) {
            store.updateWatermarksAndPruneWithClaim(
                owner = expectedOwner,
                updatedWatermarks = updatedWatermarks,
                validNonArchivedIds = validIds,
            )
        }
        if (!storeResult.applied) {
            return@runIfCurrentAccount WatchSyncClaimResult(applied = false, claimedIds = emptySet())
        }
        if (storeResult.remaining.isEmpty()) {
            syncScheduler.cancel()
        }
        WatchSyncClaimResult(
            applied = true,
            claimedIds = storeResult.claimedIds,
        )
    } ?: WatchSyncClaimResult(applied = false, claimedIds = emptySet())

    override suspend fun prune(validIds: Set<String>) {
        updateWatermarksAndPrune(updatedWatermarks = emptyMap(), validIds = validIds)
    }

    override suspend fun clear() {
        demoWatched.value = emptyMap()
        withContext(ioDispatcher) {
            store.clear()
            syncScheduler.cancel()
        }
    }

    private suspend fun reconcileSchedule(hasWatchedMasks: Boolean) {
        if (hasWatchedMasks) {
            val interval = runSuspendCatching { watchSettings.currentCheckInterval() }
                .getOrDefault(WatchInterval.DEFAULT)
            syncScheduler.schedule(interval)
        } else {
            syncScheduler.cancel()
        }
    }

    private fun currentOwner(): String? = tokenStorage.getToken()?.sha256Hex()

    private fun Instant?.toWatermark(): Long =
        this?.toEpochMilli() ?: WatchedMasksStore.NO_MESSAGE_WATERMARK
}
