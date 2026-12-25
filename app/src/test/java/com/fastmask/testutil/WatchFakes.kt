package com.fastmask.testutil

import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.WatchAccountSnapshot
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchSyncClaimResult
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant

class FakeWatchedMasksRepository(
    initial: Map<String, Long> = emptyMap(),
    var currentOwner: String? = "owner-a",
    var currentGeneration: Long = 0L,
) : WatchedMasksRepository {

    private val state = MutableStateFlow(initial)
    private val claimMutex = Mutex()
    private val maskMutationLock = Any()
    private var maskMutationSequence = 0L
    private var clearSequence = 0L
    private val maskMutationVersions = HashMap<String, Long>()

    override val watchedWatermarks: Flow<Map<String, Long>> = state
    override val watchedIds: Flow<Set<String>> = state.map { it.keys }

    var toggleCalls = 0
    var setCalls = 0
    var unwatchAllCalls = 0
    var lastUnwatchedIds: Set<String>? = null
    var restoreWatchedCalls = 0
    var lastRestoredWatermarks: Map<String, Long>? = null
    var clearCalls = 0
    var pruneCalls = 0
    var updateWatermarksAndPruneCalls = 0
    var lastUpdatedWatermarks: Map<String, Long>? = null
    var lastPrunedValidIds: Set<String>? = null
    var beforeSetWatched: (suspend (id: String, watched: Boolean) -> Unit)? = null
    var beforeUnwatchAll: (suspend (ids: Set<String>) -> Unit)? = null
    var beforeRestoreWatched: (suspend (watermarks: Map<String, Long>) -> Unit)? = null

    fun switchAccount(
        newOwner: String?,
        newGeneration: Long = currentGeneration + 1L,
        initialWatermarks: Map<String, Long> = emptyMap(),
    ) {
        currentOwner = newOwner
        currentGeneration = newGeneration
        state.value = initialWatermarks
    }

    override suspend fun currentWatermarks(): Map<String, Long> = state.value

    override suspend fun currentAccountSnapshot(): WatchAccountSnapshot? {
        val owner = currentOwner ?: return null
        return WatchAccountSnapshot(
            owner = owner,
            generation = currentGeneration,
            watermarks = state.value,
        )
    }

    override suspend fun isCurrentAccount(owner: String, generation: Long): Boolean =
        currentOwner == owner && currentGeneration == generation

    override suspend fun setWatched(
        id: String,
        watched: Boolean,
        lastMessageAt: Instant?,
        expectedGeneration: Long?,
    ) {
        if (expectedGeneration != null && expectedGeneration != currentGeneration) return
        beforeSetWatched?.invoke(id, watched)
        setCalls++
        synchronized(maskMutationLock) {
            state.update { current ->
                if (watched) current + (id to (lastMessageAt?.toEpochMilli() ?: -1L))
                else current - id
            }
            bumpMaskVersionsLocked(listOf(id))
        }
    }

    override suspend fun unwatchAll(
        ids: Set<String>,
        expectedGeneration: Long?,
    ): WatchUndoSnapshot? {
        if (ids.isEmpty()) return null
        val generation = expectedGeneration ?: currentGeneration
        if (generation != currentGeneration) return null
        beforeUnwatchAll?.invoke(ids)
        unwatchAllCalls++
        lastUnwatchedIds = ids
        var removed: Map<String, Long> = emptyMap()
        synchronized(maskMutationLock) {
            state.update { current ->
                removed = current.filterKeys { it in ids }
                if (removed.isEmpty()) current else current - ids
            }
            bumpMaskVersionsLocked(ids)
        }
        return if (removed.isEmpty()) {
            null
        } else {
            WatchUndoSnapshot(
                owner = currentOwner,
                generation = generation,
                watermarks = removed,
            )
        }
    }

    override suspend fun restoreWatched(
        watermarks: Map<String, Long>,
        expectedOwner: String?,
        expectedGeneration: Long,
    ) {
        if (watermarks.isEmpty()) return
        if (expectedOwner != currentOwner || expectedGeneration != currentGeneration) return
        val (capturedClearSeq, capturedVersions) = synchronized(maskMutationLock) {
            clearSequence to watermarks.keys.associateWith { maskMutationVersions[it] }
        }
        beforeRestoreWatched?.invoke(watermarks)
        if (expectedOwner != currentOwner || expectedGeneration != currentGeneration) return
        val eligible = synchronized(maskMutationLock) {
            if (clearSequence != capturedClearSeq) {
                emptyMap()
            } else {
                val filtered = watermarks.filterKeys { id -> maskMutationVersions[id] == capturedVersions[id] }
                if (filtered.isNotEmpty()) {
                    state.update { current ->
                        val next = LinkedHashMap(current)
                        for ((id, watermark) in filtered) {
                            next[id] = current[id]?.let { maxOf(it, watermark) } ?: watermark
                        }
                        next.toMap()
                    }
                    bumpMaskVersionsLocked(filtered.keys)
                }
                filtered
            }
        }
        if (eligible.isEmpty()) return
        restoreWatchedCalls++
        lastRestoredWatermarks = eligible
    }
    override suspend fun toggleWatched(
        id: String,
        lastMessageAt: Instant?,
        expectedGeneration: Long?,
    ): Boolean {
        if (expectedGeneration != null && expectedGeneration != currentGeneration) return false
        toggleCalls++
        var nowWatched = false
        synchronized(maskMutationLock) {
            state.update { current ->
                if (id in current) {
                    nowWatched = false
                    current - id
                } else {
                    nowWatched = true
                    current + (id to (lastMessageAt?.toEpochMilli() ?: -1L))
                }
            }
            bumpMaskVersionsLocked(listOf(id))
        }
        return nowWatched
    }

    private fun bumpMaskVersionsLocked(ids: Iterable<String>) {
        val next = ++maskMutationSequence
        for (id in ids) {
            maskMutationVersions[id] = next
        }
    }

    override suspend fun updateWatermarksAndPrune(
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        expectedGeneration: Long?,
    ) {
        if (expectedGeneration != null && expectedGeneration != currentGeneration) return
        updateWatermarksAndPruneCalls++
        lastUpdatedWatermarks = updatedWatermarks
        lastPrunedValidIds = validIds
        state.update { current ->
            val next = current.toMutableMap()
            next.keys.retainAll(validIds)
            for ((id, watermark) in updatedWatermarks) {
                if (id in next) next[id] = maxOf(next.getValue(id), watermark)
            }
            next.toMap()
        }
    }

    override suspend fun updateWatermarksAndPruneForAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        onClaim: (String) -> Boolean,
    ): WatchSyncClaimResult = claimMutex.withLock {
        if (!isCurrentAccount(expectedOwner, expectedGeneration)) {
            return@withLock WatchSyncClaimResult(applied = false, claimedIds = emptySet())
        }
        updateWatermarksAndPruneCalls++
        lastUpdatedWatermarks = updatedWatermarks
        lastPrunedValidIds = validIds
        val claimed = LinkedHashSet<String>()
        val current = state.value
        val next = LinkedHashMap<String, Long>(current.size)
        for ((id, existing) in current) {
            if (id !in validIds) continue
            val proposed = updatedWatermarks[id]
            if (proposed != null && proposed > existing && onClaim(id)) {
                next[id] = proposed
                claimed.add(id)
            } else {
                next[id] = existing
            }
        }
        state.value = next.toMap()
        WatchSyncClaimResult(applied = true, claimedIds = claimed)
    }

    override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
        if (expectedGeneration != null && expectedGeneration != currentGeneration) return
        pruneCalls++
        lastPrunedValidIds = validIds
        state.update { current -> current.filterKeys { it in validIds } }
    }

    override suspend fun clear() {
        clearCalls++
        state.value = emptyMap()
    }
}

class FakeWatchSettings(
    initial: WatchInterval = WatchInterval.DEFAULT,
) : WatchSettings {

    private val state = MutableStateFlow(initial)
    override val checkInterval: Flow<WatchInterval> = state
    var current: WatchInterval
        get() = state.value
        set(value) { state.value = value }

    var setCalls = 0

    override suspend fun currentCheckInterval(): WatchInterval = state.value

    override suspend fun setCheckInterval(interval: WatchInterval) {
        setCalls++
        state.value = interval
    }
}

class FakeWatchedMaskSyncScheduler : WatchedMaskSyncScheduler {
    val scheduledIntervals = mutableListOf<WatchInterval>()
    var cancelCalls = 0

    override fun schedule(interval: WatchInterval) {
        scheduledIntervals += interval
    }

    override fun cancel() {
        cancelCalls++
    }
}

class FakeWatchedMaskAlertNotifier : WatchedMaskAlertNotifier {
    data class PostedAlert(
        val mask: MaskedEmail,
        val appLockEnabled: Boolean,
        val accountOwner: String?,
    )

    data class FailureAlert(
        val maskId: String,
        val accountOwner: String,
        val unconfirmed: Boolean,
    )

    val posted = mutableListOf<PostedAlert>()
    val pendingIds = mutableListOf<String>()
    val pendingOwners = mutableListOf<String?>()
    val failureAlerts = mutableListOf<FailureAlert>()
    val unlockRequiredIds = mutableListOf<String>()
    val cancelledIds = mutableListOf<String>()
    val cancelledOwners = mutableListOf<String?>()
    var cancelAllCalls = 0
    var showActivityAlertResult: (MaskedEmail) -> Boolean = { true }

    override fun showActivityAlert(
        mask: MaskedEmail,
        appLockEnabled: Boolean,
        accountOwner: String?,
    ): Boolean {
        val result = showActivityAlertResult(mask)
        if (result) {
            posted += PostedAlert(mask, appLockEnabled, accountOwner)
        }
        return result
    }

    override fun showDisablePending(maskId: String, accountOwner: String?) {
        pendingIds += maskId
        pendingOwners += accountOwner
    }

    override fun showDisableFailure(
        maskId: String,
        accountOwner: String,
        unconfirmed: Boolean,
    ) {
        failureAlerts += FailureAlert(maskId, accountOwner, unconfirmed)
    }

    override fun showDisableRequiresUnlock(maskId: String, accountOwner: String?) {
        unlockRequiredIds += maskId
    }

    override fun cancelAlert(maskId: String, accountOwner: String?) {
        cancelledIds += maskId
        cancelledOwners += accountOwner
    }

    override fun cancelAllAlerts() {
        cancelAllCalls++
    }
}
