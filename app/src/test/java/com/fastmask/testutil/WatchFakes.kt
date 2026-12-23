package com.fastmask.testutil

import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.time.Instant

class FakeWatchedMasksRepository(
    initial: Map<String, Long> = emptyMap(),
) : WatchedMasksRepository {

    private val state = MutableStateFlow(initial)

    override val watchedWatermarks: Flow<Map<String, Long>> = state
    override val watchedIds: Flow<Set<String>> = state.map { it.keys }

    var toggleCalls = 0
    var setCalls = 0
    var clearCalls = 0
    var pruneCalls = 0
    var updateWatermarksAndPruneCalls = 0
    var lastUpdatedWatermarks: Map<String, Long>? = null
    var lastPrunedValidIds: Set<String>? = null

    override suspend fun currentWatermarks(): Map<String, Long> = state.value

    override suspend fun setWatched(id: String, watched: Boolean, lastMessageAt: Instant?) {
        setCalls++
        state.update { current ->
            if (watched) current + (id to (lastMessageAt?.toEpochMilli() ?: -1L))
            else current - id
        }
    }

    override suspend fun toggleWatched(id: String, lastMessageAt: Instant?): Boolean {
        toggleCalls++
        var nowWatched = false
        state.update { current ->
            if (id in current) {
                nowWatched = false
                current - id
            } else {
                nowWatched = true
                current + (id to (lastMessageAt?.toEpochMilli() ?: -1L))
            }
        }
        return nowWatched
    }

    override suspend fun updateWatermarksAndPrune(
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
    ) {
        updateWatermarksAndPruneCalls++
        lastUpdatedWatermarks = updatedWatermarks
        lastPrunedValidIds = validIds
        state.update { current ->
            val next = current.toMutableMap()
            next.keys.retainAll(validIds)
            for ((id, watermark) in updatedWatermarks) {
                if (id in next) next[id] = watermark
            }
            next.toMap()
        }
    }

    override suspend fun prune(validIds: Set<String>) {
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
    data class PostedAlert(val mask: MaskedEmail, val appLockEnabled: Boolean)

    val posted = mutableListOf<PostedAlert>()
    val cancelledIds = mutableListOf<String>()

    override fun showActivityAlert(mask: MaskedEmail, appLockEnabled: Boolean): Boolean {
        posted += PostedAlert(mask, appLockEnabled)
        return true
    }

    override fun cancelAlert(maskId: String) {
        cancelledIds += maskId
    }
}
