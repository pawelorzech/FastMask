package com.fastmask.domain.repository

import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class CachedSnapshotUpdate {
    CONTENT,
    FRESHNESS,
}

sealed interface MaskedEmailChange {
    val accountGeneration: Long?

    data class Upserted(
        val mask: MaskedEmail,
        override val accountGeneration: Long? = null,
    ) : MaskedEmailChange
    data class BatchUpserted(
        val masks: List<MaskedEmail>,
        override val accountGeneration: Long? = null,
    ) : MaskedEmailChange
    data class Destroyed(
        val id: String,
        override val accountGeneration: Long? = null,
    ) : MaskedEmailChange
    data class BatchDestroyed(
        val ids: Set<String>,
        override val accountGeneration: Long? = null,
    ) : MaskedEmailChange
    data class FullRefresh(
        override val accountGeneration: Long? = null,
    ) : MaskedEmailChange
}

fun MaskedEmailChange.withAccountGeneration(generation: Long): MaskedEmailChange = when (this) {
    is MaskedEmailChange.Upserted -> copy(accountGeneration = generation)
    is MaskedEmailChange.BatchUpserted -> copy(accountGeneration = generation)
    is MaskedEmailChange.Destroyed -> copy(accountGeneration = generation)
    is MaskedEmailChange.BatchDestroyed -> copy(accountGeneration = generation)
    is MaskedEmailChange.FullRefresh -> copy(accountGeneration = generation)
}

interface MaskedEmailRepository {
    /**
     * Emits a typed delta after every SUCCESSFUL mutation, or [MaskedEmailChange.FullRefresh]
     * when a full reload is required (such as demo fixture reseeding, a batched get fallback,
     * or event buffer overflow). Hot, no replay: a collector sees only changes made while
     * it is collecting.
     */
    val changes: Flow<MaskedEmailChange>

    /**
     * Emits whenever the cached mask snapshot is refreshed, patched, or cleared.
     * Implementations without an offline cache may return an empty flow.
     */
    val cachedSnapshotUpdates: Flow<Unit>

    /**
     * Typed counterpart to [cachedSnapshotUpdates] that distinguishes snapshot content changes
     * ([CachedSnapshotUpdate.CONTENT]) from freshness-only validations
     * ([CachedSnapshotUpdate.FRESHNESS]).
     */
    val cachedSnapshotUpdateEvents: Flow<CachedSnapshotUpdate>
        get() = cachedSnapshotUpdates.map { CachedSnapshotUpdate.CONTENT }

    suspend fun getMaskedEmails(): Result<List<MaskedEmail>>

    /**
     * @return `Result.success(null)` when the server does not know the id —
     *   the mask was deleted elsewhere or the deep link is stale.
     *   `Result.failure` is a transport/server error; the caller may still
     *   have a cached copy worth showing (stale-while-revalidate).
     */
    suspend fun getMaskedEmail(id: String): Result<MaskedEmail?>

    /** Non-blocking in-memory lookup used to populate the detail screen on frame 0. */
    fun peekMaskedEmail(id: String): MaskedEmail? = null

    /**
     * Deliberately NOT folded into [getMaskedEmails]: that call means "tell me
     * what the server says", and quietly answering it with old data would let
     * a caller present stale masks as current. Callers must surface how old it is.
     */
    suspend fun cachedMaskedEmails(): CachedMasks?

    suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail>

    /**
     * Generation-bound variant of [createMaskedEmail] that rejects execution if the active
     * session generation changed before dispatch or before response commit.
     */
    suspend fun createMaskedEmail(
        params: CreateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail> = createMaskedEmail(params)

    /**
     * @return `Result.success(mask)` with the server-confirmed mask from the batched
     *   `MaskedEmail/set` + `MaskedEmail/get` request, or `Result.success(null)` if the
     *   mutation succeeded on the server but the batched read-back was unavailable.
     */
    suspend fun updateMaskedEmail(id: String, params: UpdateMaskedEmailParams): Result<MaskedEmail?>

    /**
     * Generation-bound variant of [updateMaskedEmail] that rejects execution if the active
     * session generation changed before dispatch or before response commit.
     */
    suspend fun updateMaskedEmail(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> = updateMaskedEmail(id, params)

    /**
     * Account-bound variant of [updateMaskedEmail] that captures the active account's
     * credential atomically under the session account-transition lock only if
     * [expectedOwner] and [expectedGeneration] still match. Fails with
     * [com.fastmask.domain.error.StaleAccountException] if the account switched or signed out.
     */
    suspend fun updateMaskedEmailForAccount(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedOwner: String,
        expectedGeneration: Long,
    ): Result<MaskedEmail?> = updateMaskedEmail(id, params)

    /**
     * Batched `MaskedEmail/set` update of several masks at once. Per-id outcome is reported in
     * [BatchMutationResult]; confirmed batches emit a typed [MaskedEmailChange.BatchUpserted]
     * delta on [changes], falling back to [MaskedEmailChange.FullRefresh] if the local cache
     * lacks any updated mask.
     */
    suspend fun updateMaskedEmails(updates: Map<String, UpdateMaskedEmailParams>): Result<BatchMutationResult>

    /**
     * Generation-bound variant of [updateMaskedEmails] that rejects execution if the active
     * session generation changed before dispatch or before response commit.
     */
    suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> = updateMaskedEmails(updates)

    /**
     * REVERSIBLE archive: moves the mask to [com.fastmask.domain.model.EmailState.DELETED].
     * Mail bounces, the address stays on the account, and restoring it is a
     * state flip back.
     */
    suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?>

    /**
     * Generation-bound variant of [archiveMaskedEmail] that rejects execution if the active
     * session generation changed before dispatch or before response commit.
     */
    suspend fun archiveMaskedEmail(
        id: String,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> = archiveMaskedEmail(id)

    /**
     * REVERSIBLE bulk archive: moves all given masks to [com.fastmask.domain.model.EmailState.DELETED]
     * in a batched `MaskedEmail/set` update.
     */
    suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult>

    /**
     * Generation-bound variant of [archiveMaskedEmails] that rejects execution if the active
     * session generation changed before dispatch or before response commit.
     */
    suspend fun archiveMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> = archiveMaskedEmails(ids)

    /**
     * IRREVERSIBLE removal (JMAP `destroy`). The mask stops existing.
     */
    suspend fun destroyMaskedEmail(id: String): Result<Unit>

    /**
     * Generation-bound variant of [destroyMaskedEmail] that rejects execution if the active
     * account changed before dispatch and binds cache/event cleanup to that account.
     */
    suspend fun destroyMaskedEmail(id: String, expectedGeneration: Long?): Result<Unit> =
        destroyMaskedEmail(id)

    /**
     * IRREVERSIBLE bulk removal (JMAP `destroy`). Confirmed IDs are removed from the server
     * and local cache, emitting [MaskedEmailChange.BatchDestroyed] on [changes].
     */
    suspend fun destroyMaskedEmails(ids: Collection<String>): Result<BatchMutationResult>

    /**
     * Generation-bound variant of [destroyMaskedEmails] that rejects execution if the active
     * account changed before dispatch and binds cache/event cleanup to that account.
     */
    suspend fun destroyMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> = destroyMaskedEmails(ids)
}
