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
import com.fastmask.domain.repository.WatchUndoSnapshot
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
    private val maskMutationLock = Any()
    private var maskMutationSequence = 0L
    private var clearSequence = 0L
    private val maskMutationVersions = HashMap<String, Long>()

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
    ): T? = sessionRepository.withCurrentAccount(expectedGeneration) {
        val current = withContext(ioDispatcher) { currentOwner() }
        if (current != expectedOwner) return@withCurrentAccount null
        block()
    }

    override suspend fun <T> runIfCurrentAccountEmpty(
        expectedOwner: String,
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = runIfCurrentAccount(expectedOwner, expectedGeneration) {
        val current = withContext(ioDispatcher) { store.readWatchedMasks(expectedOwner) }
        if (current.isEmpty()) block() else null
    }

    override suspend fun setWatched(
        id: String,
        watched: Boolean,
        lastMessageAt: Instant?,
        expectedGeneration: Long?,
    ) {
        val watermark = lastMessageAt.toWatermark()
        when (sessionRepository.current()) {
            Session.DEMO -> synchronized(maskMutationLock) {
                demoWatched.update { current ->
                    if (watched) current + (id to (current[id] ?: watermark)) else current - id
                }
                bumpMaskVersionsLocked(listOf(id))
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                val owner = withContext(ioDispatcher) { currentOwner() } ?: return
                runIfCurrentAccount(owner, generation) {
                    val updated = withContext(ioDispatcher) {
                        store.setWatched(owner, id, watched, watermark)
                    }
                    bumpMaskVersions(listOf(id))
                    reconcileSchedule(updated.isNotEmpty())
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun unwatchAll(
        ids: Set<String>,
        expectedGeneration: Long?,
    ): WatchUndoSnapshot? {
        if (ids.isEmpty()) return null
        return when (sessionRepository.current()) {
            Session.DEMO -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                if (sessionRepository.accountGeneration != generation) {
                    return null
                }
                var removed: Map<String, Long> = emptyMap()
                synchronized(maskMutationLock) {
                    demoWatched.update { current ->
                        if (current.isEmpty()) {
                            removed = emptyMap()
                            current
                        } else {
                            removed = current.filterKeys { it in ids }
                            if (removed.isEmpty()) current else current - ids
                        }
                    }
                    bumpMaskVersionsLocked(ids)
                }
                if (removed.isEmpty()) {
                    null
                } else {
                    WatchUndoSnapshot(
                        owner = null,
                        generation = generation,
                        watermarks = removed,
                    )
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.withCurrentAccount(generation) {
                    val owner = withContext(ioDispatcher) { currentOwner() }
                        ?: return@withCurrentAccount null
                    val storeResult = withContext(ioDispatcher) {
                        store.removeWatched(owner, ids)
                    }
                    bumpMaskVersions(ids)
                    // Always reconcile WorkManager once per non-empty batch (including DataStore
                    // no-ops) so partial removals and remaining watches recover a missing worker
                    // and already-empty stores cancel any orphaned periodic job.
                    reconcileSchedule(storeResult.remaining.isNotEmpty())
                    if (storeResult.removed.isEmpty()) {
                        null
                    } else {
                        WatchUndoSnapshot(
                            owner = owner,
                            generation = generation,
                            watermarks = storeResult.removed,
                        )
                    }
                }
            }
            Session.SIGNED_OUT -> null
        }
    }

    override suspend fun restoreWatched(
        watermarks: Map<String, Long>,
        expectedOwner: String?,
        expectedGeneration: Long,
    ) {
        if (watermarks.isEmpty()) return
        val (capturedClearSeq, capturedVersions) = snapshotMaskVersions(watermarks.keys)
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedOwner != null || sessionRepository.accountGeneration != expectedGeneration) {
                    return
                }
                synchronized(maskMutationLock) {
                    val eligible = filterUnchangedWatermarksLocked(
                        watermarks = watermarks,
                        capturedClearSeq = capturedClearSeq,
                        capturedVersions = capturedVersions,
                    )
                    if (eligible.isEmpty()) return
                    demoWatched.update { current ->
                        val next = LinkedHashMap(current)
                        for ((id, watermark) in eligible) {
                            next[id] = current[id]?.let { maxOf(it, watermark) } ?: watermark
                        }
                        next.toMap()
                    }
                    bumpMaskVersionsLocked(eligible.keys)
                }
            }
            Session.ACCOUNT -> {
                val owner = expectedOwner ?: return
                runIfCurrentAccount(owner, expectedGeneration) {
                    val eligible = synchronized(maskMutationLock) {
                        filterUnchangedWatermarksLocked(
                            watermarks = watermarks,
                            capturedClearSeq = capturedClearSeq,
                            capturedVersions = capturedVersions,
                        )
                    }
                    if (eligible.isEmpty()) return@runIfCurrentAccount
                    val updated = withContext(ioDispatcher) {
                        store.restoreWatched(owner, eligible)
                    }
                    bumpMaskVersions(eligible.keys)
                    reconcileSchedule(updated.isNotEmpty())
                }
            }
            Session.SIGNED_OUT -> Unit
        }
    }

    override suspend fun toggleWatched(
        id: String,
        lastMessageAt: Instant?,
        expectedGeneration: Long?,
    ): Boolean {
        val watermark = lastMessageAt.toWatermark()
        return when (sessionRepository.current()) {
            Session.DEMO -> {
                var nowWatched = false
                synchronized(maskMutationLock) {
                    demoWatched.update { current ->
                        nowWatched = id !in current
                        if (nowWatched) current + (id to watermark) else current - id
                    }
                    bumpMaskVersionsLocked(listOf(id))
                }
                nowWatched
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                val owner = withContext(ioDispatcher) { currentOwner() } ?: return false
                runIfCurrentAccount(owner, generation) {
                    val (nowWatched, updated) = withContext(ioDispatcher) {
                        store.toggleWatched(owner, id, watermark)
                    }
                    bumpMaskVersions(listOf(id))
                    reconcileSchedule(updated.isNotEmpty())
                    nowWatched
                } ?: false
            }
            Session.SIGNED_OUT -> false
        }
    }

    override suspend fun updateWatermarksAndPrune(
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        expectedGeneration: Long?,
    ) {
        when (sessionRepository.current()) {
            Session.DEMO -> {
                if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
                    return
                }
                synchronized(maskMutationLock) {
                    demoWatched.update { current ->
                        if (current.isEmpty()) return@update current
                        val next = LinkedHashMap<String, Long>(current.size)
                        for ((id, existing) in current) {
                            if (id !in validIds) continue
                            val proposed = updatedWatermarks[id]
                            next[id] = if (proposed != null) maxOf(existing, proposed) else existing
                        }
                        next
                    }
                    invalidatePrunedMaskVersionsLocked(validIds)
                }
            }
            Session.ACCOUNT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                val owner = withContext(ioDispatcher) { currentOwner() } ?: return
                runIfCurrentAccount(owner, generation) {
                    val storeResult = withContext(ioDispatcher) {
                        store.updateWatermarksAndPruneWithClaim(
                            owner = owner,
                            updatedWatermarks = updatedWatermarks,
                            validNonArchivedIds = validIds,
                        )
                    }
                    // A newer authoritative list invalidates pending Undo watches even
                    // if those IDs are currently absent from the store.
                    invalidatePrunedMaskVersions(validIds)
                    if (storeResult.applied && storeResult.remaining.isEmpty()) {
                        syncScheduler.cancel()
                    }
                }
            }
            Session.SIGNED_OUT -> {
                val generation = expectedGeneration ?: sessionRepository.accountGeneration
                sessionRepository.runIfNotAccount(generation) {
                    syncScheduler.cancel()
                }
            }
        }
    }

    override suspend fun updateWatermarksAndPruneForAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        onClaim: (String) -> Boolean,
    ): WatchSyncClaimResult = runIfCurrentAccount(expectedOwner, expectedGeneration) {
        val storeResult = withContext(ioDispatcher) {
            store.updateWatermarksAndPruneWithClaim(
                owner = expectedOwner,
                updatedWatermarks = updatedWatermarks,
                validNonArchivedIds = validIds,
                onClaim = onClaim,
            )
        }
        invalidatePrunedMaskVersions(validIds)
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

    override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
        updateWatermarksAndPrune(
            updatedWatermarks = emptyMap(),
            validIds = validIds,
            expectedGeneration = expectedGeneration,
        )
    }

    override suspend fun clear() {
        synchronized(maskMutationLock) {
            clearSequence++
            maskMutationVersions.clear()
        }
        demoWatched.value = emptyMap()
        withContext(ioDispatcher) {
            store.clear()
            syncScheduler.cancel()
        }
    }

    private fun bumpMaskVersions(ids: Iterable<String>) {
        synchronized(maskMutationLock) {
            bumpMaskVersionsLocked(ids)
        }
    }

    private fun bumpMaskVersionsLocked(ids: Iterable<String>) {
        val next = ++maskMutationSequence
        for (id in ids) {
            maskMutationVersions[id] = next
        }
    }

    private fun invalidatePrunedMaskVersions(validIds: Set<String>) {
        synchronized(maskMutationLock) {
            invalidatePrunedMaskVersionsLocked(validIds)
        }
    }

    private fun invalidatePrunedMaskVersionsLocked(validIds: Set<String>) {
        val invalidIds = maskMutationVersions.keys.filterNot { it in validIds }
        if (invalidIds.isNotEmpty()) bumpMaskVersionsLocked(invalidIds)
    }

    private fun snapshotMaskVersions(ids: Set<String>): Pair<Long, Map<String, Long?>> =
        synchronized(maskMutationLock) {
            // A restored saved-state snapshot may be the first reference to an ID
            // in this process. Track it before suspending so prune can invalidate it.
            clearSequence to ids.associateWith { maskMutationVersions.getOrPut(it) { 0L } }
        }

    private fun filterUnchangedWatermarksLocked(
        watermarks: Map<String, Long>,
        capturedClearSeq: Long,
        capturedVersions: Map<String, Long?>,
    ): Map<String, Long> {
        if (clearSequence != capturedClearSeq) return emptyMap()
        return watermarks.filterKeys { id -> maskMutationVersions[id] == capturedVersions[id] }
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

    private fun currentOwner(): String? {
        val token = tokenStorage.getToken() ?: return null
        return sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()
    }

    private fun Instant?.toWatermark(): Long =
        this?.toEpochMilli() ?: WatchedMasksStore.NO_MESSAGE_WATERMARK
}
