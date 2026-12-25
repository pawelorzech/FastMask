package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow
import java.time.Instant

/**
 * Immutable account-scoped snapshot of watched masks captured before a background
 * sync or notification action runs.
 */
data class WatchAccountSnapshot(
    val owner: String,
    val generation: Long,
    val watermarks: Map<String, Long>,
)

/**
 * Owner- and generation-scoped snapshot of watched masks removed during an
 * undoable action (such as bulk archive) so Undo can restore their exact prior
 * watermarks only for the originating account/session.
 *
 * [owner] is the hashed account owner in account sessions, or `null` in demo mode.
 */
data class WatchUndoSnapshot(
    val owner: String?,
    val generation: Long,
    val watermarks: Map<String, Long>,
)

/**
 * Outcome of an atomic, account-bound watermark update and prune operation.
 *
 * [applied] is `false` if the account switched or signed out before the update
 * could be committed; [claimedIds] lists the mask IDs whose watermark actually
 * advanced in this commit (so concurrent sync runs cannot emit duplicate alerts).
 */
data class WatchSyncClaimResult(
    val applied: Boolean,
    val claimedIds: Set<String>,
)

interface WatchedMasksRepository {
    val watchedIds: Flow<Set<String>>
    val watchedWatermarks: Flow<Map<String, Long>>
    suspend fun currentWatermarks(): Map<String, Long>
    suspend fun currentAccountSnapshot(): WatchAccountSnapshot?
    suspend fun isCurrentAccount(owner: String, generation: Long): Boolean
    suspend fun <T> runIfCurrentAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = if (isCurrentAccount(expectedOwner, expectedGeneration)) block() else null
    suspend fun <T> runIfCurrentAccountEmpty(
        expectedOwner: String,
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = runIfCurrentAccount(expectedOwner, expectedGeneration) {
        if (currentWatermarks().isEmpty()) block() else null
    }
    suspend fun setWatched(
        id: String,
        watched: Boolean,
        lastMessageAt: Instant? = null,
        expectedGeneration: Long? = null,
    )
    /**
     * Removes all [ids] from the watched set in a single batched transaction and
     * returns an owner- and generation-scoped [WatchUndoSnapshot] of the removed
     * watermarks (or `null` if none were removed).
     *
     * In account mode, non-empty batches always reconcile background sync scheduling
     * once against the post-unwatch store state (scheduling when watches remain,
     * canceling when empty), even if no DataStore write was needed, so missing or
     * orphaned WorkManager schedules recover in one bounded call.
     */
    suspend fun unwatchAll(
        ids: Set<String>,
        expectedGeneration: Long? = null,
    ): WatchUndoSnapshot?
    suspend fun restoreWatched(
        watermarks: Map<String, Long>,
        expectedOwner: String?,
        expectedGeneration: Long,
    )
    suspend fun toggleWatched(
        id: String,
        lastMessageAt: Instant? = null,
        expectedGeneration: Long? = null,
    ): Boolean
    suspend fun updateWatermarksAndPrune(
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        expectedGeneration: Long? = null,
    )
    suspend fun updateWatermarksAndPruneForAccount(
        expectedOwner: String,
        expectedGeneration: Long,
        updatedWatermarks: Map<String, Long>,
        validIds: Set<String>,
        onClaim: (String) -> Boolean = { true },
    ): WatchSyncClaimResult
    suspend fun prune(
        validIds: Set<String>,
        expectedGeneration: Long? = null,
    )
    suspend fun clear()
}
