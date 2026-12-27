package com.fastmask.data.repository

import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.MaskedEmailChangesResult
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.data.local.CachedSnapshotState
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.SyncedMasks
import com.fastmask.core.ApplicationScope
import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.model.normalized
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.review.ReviewTrigger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Every method runs on the injected IO dispatcher: Retrofit resumes a suspend call
 * on the caller's dispatcher (`Dispatchers.Main.immediate` for ViewModels), and
 * reading the token (Tink, KeyStore) and the encrypted cache write-through are
 * disk work that grows with the size of the account.
 *
 * Mutations additionally run in the application scope. A request that may
 * already have reached Fastmail must not be cancelled because the caller went
 * away: that leaves a mask nobody sees, or a UI and account that disagree after
 * an archive or Undo.
 */
@Singleton
class MaskedEmailRepositoryImpl @Inject constructor(
    private val jmapApi: JmapApi,
    private val tokenStorage: TokenStorage,
    private val cache: MaskedEmailCache,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val appScope: CoroutineScope,
    private val reviewTrigger: ReviewTrigger,
    private val sessionRepository: SessionRepository,
) : MaskedEmailRepository {

    private val _changes = MutableSharedFlow<MaskedEmailChange>(
        extraBufferCapacity = CHANGES_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val changes: Flow<MaskedEmailChange> = _changes.asSharedFlow()

    override val cachedSnapshotUpdates: Flow<Unit> = cache.snapshotUpdates

    private fun isCurrentAccount(expectedGeneration: Long, expectedOwner: String): Boolean =
        sessionRepository.session.value == Session.ACCOUNT &&
            sessionRepository.accountGeneration == expectedGeneration &&
            tokenStorage.getToken()?.let(::cacheOwner) == expectedOwner

    private fun emitChange(
        change: MaskedEmailChange,
        expectedGeneration: Long,
        expectedOwner: String,
    ) {
        if (!_changes.tryEmit(change)) {
            // Buffer is full under a slow collector: deliver FullRefresh once space opens
            // rather than silently dropping a typed delta or blocking the mutation caller.
            appScope.launch {
                if (isCurrentAccount(expectedGeneration, expectedOwner)) {
                    _changes.emit(MaskedEmailChange.FullRefresh(accountGeneration = expectedGeneration))
                }
            }
        }
    }

    private suspend fun batchMutation(
        token: String,
        normalized: Map<String, UpdateMaskedEmailParams>,
        targetGeneration: Long,
        acceptedOwner: String,
    ): Result<BatchMutationResult> {
        val batch = jmapApi.updateMaskedEmails(token, normalized)
            .getOrElse { return Result.failure(it) }
        val confirmedPatches = if (batch.hasSuccesses) {
            LinkedHashMap<String, UpdateMaskedEmailParams>(batch.succeededIds.size).apply {
                for (id in batch.succeededIds) {
                    val params = normalized[id] ?: break
                    this[id] = params
                }
            }
        } else {
            null
        }
        var committed = false
        sessionRepository.runIfCurrentAccount(targetGeneration) {
            if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                committed = true
                if (batch.hasSuccesses && confirmedPatches != null) {
                    val patched = if (confirmedPatches.size == batch.succeededIds.size) {
                        cache.patchAll(acceptedOwner, confirmedPatches)
                    } else {
                        null
                    }
                    val change = if (patched != null && patched.size == batch.succeededIds.size) {
                        MaskedEmailChange.BatchUpserted(patched, accountGeneration = targetGeneration)
                    } else {
                        MaskedEmailChange.FullRefresh(accountGeneration = targetGeneration)
                    }
                    emitChange(
                        change,
                        expectedGeneration = targetGeneration,
                        expectedOwner = acceptedOwner,
                    )
                }
            }
        }
        return if (committed) Result.success(batch) else Result.failure(StaleAccountException())
    }

    private inline fun <T> withToken(block: (token: String) -> Result<T>): Result<T> {
        val token = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        return block(token)
    }

    override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
        val accountGeneration = sessionRepository.accountGeneration
        return withContext(ioDispatcher) {
            if (sessionRepository.accountGeneration != accountGeneration) {
                return@withContext Result.failure(StaleAccountException())
            }
            withToken { token ->
                val result = cache.refreshWithState(owner = cacheOwner(token)) { current ->
                    syncMasks(token, current)
                }
                if (sessionRepository.accountGeneration != accountGeneration) {
                    Result.failure(StaleAccountException())
                } else {
                    result
                }
            }
        }
    }

    private suspend fun syncMasks(
        token: String,
        current: CachedSnapshotState?,
    ): Result<SyncedMasks> {
        val initialState = current?.jmapState?.takeIf { it.isNotBlank() }
            ?: return fetchFull(token)

        var byId: LinkedHashMap<String, MaskedEmail>? = null
        fun ensureById(): LinkedHashMap<String, MaskedEmail> =
            byId ?: LinkedHashMap<String, MaskedEmail>(current.masks.masks.size).also { map ->
                for (mask in current.masks.masks) {
                    map[mask.id] = mask
                }
                byId = map
            }

        var state = initialState
        var pages = 0
        while (pages < MAX_DELTA_PAGES) {
            pages++
            val deltaResult = jmapApi.getMaskedEmailChanges(token, sinceState = state)
                .getOrElse { return Result.failure(it) }

            when (deltaResult) {
                MaskedEmailChangesResult.CannotCalculateChanges,
                MaskedEmailChangesResult.Unsupported,
                -> return fetchFull(token)
                is MaskedEmailChangesResult.Delta -> {
                    if (
                        deltaResult.created.isNotEmpty() ||
                        deltaResult.updated.isNotEmpty() ||
                        deltaResult.changes.destroyed.isNotEmpty()
                    ) {
                        val map = ensureById()
                        for (dto in deltaResult.created) {
                            map[dto.id] = dto.toDomain()
                        }
                        for (dto in deltaResult.updated) {
                            map[dto.id] = dto.toDomain()
                        }
                        for (id in deltaResult.changes.destroyed) {
                            map.remove(id)
                        }
                    }
                    state = deltaResult.changes.newState
                    if (!deltaResult.changes.hasMoreChanges) {
                        val nextState = state.ifBlank { null }
                        val updatedMap = byId
                        return if (updatedMap == null) {
                            Result.success(
                                SyncedMasks(
                                    masks = current.masks.masks,
                                    jmapState = nextState,
                                    unchanged = nextState == initialState,
                                ),
                            )
                        } else {
                            Result.success(
                                SyncedMasks(
                                    masks = updatedMap.values.toList(),
                                    jmapState = nextState,
                                    unchanged = false,
                                ),
                            )
                        }
                    }
                }
            }
        }

        return fetchFull(token)
    }

    private suspend fun fetchFull(token: String): Result<SyncedMasks> =
        jmapApi.getMaskedEmailsWithState(token).map { response ->
            SyncedMasks(
                masks = response.list.map { it.toDomain() },
                jmapState = response.state.ifBlank { null },
            )
        }

    override suspend fun getMaskedEmail(id: String): Result<MaskedEmail?> = withContext(ioDispatcher) {
        withToken { token ->
            jmapApi.getMaskedEmail(token, id).map { it?.toDomain() }
        }
    }

    override fun peekMaskedEmail(id: String): MaskedEmail? = cache.peekMemory(id)

    override suspend fun cachedMaskedEmails(): CachedMasks? = withContext(ioDispatcher) {
        val token = tokenStorage.getToken() ?: return@withContext null
        cache.read(owner = cacheOwner(token))
    }

    // Prefer the persisted hashed JMAP account ID bound to this exact token so rotating the
    // API token for the same account keeps the offline cache intact, while falling back to the
    // hashed token on pre-upgrade installs or any token/owner mismatch (failing closed).
    private fun cacheOwner(token: String): String =
        sessionRepository.accountOwnerFor(token) ?: token.sha256Hex()

    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> =
        createMaskedEmail(params, expectedGeneration = null)

    override suspend fun createMaskedEmail(
        params: CreateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail> {
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val create = params.normalized().getOrElse { return@async Result.failure(it) }
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())

            val created = jmapApi.createMaskedEmail(token, create)
                .map { it.toDomain() }
                .getOrElse { return@async Result.failure(it) }
            var committed = false
            sessionRepository.runIfCurrentAccount(targetGeneration) {
                if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                    committed = true
                    cache.upsert(acceptedOwner, created)
                    emitChange(
                        MaskedEmailChange.Upserted(created, accountGeneration = targetGeneration),
                        expectedGeneration = targetGeneration,
                        expectedOwner = acceptedOwner,
                    )
                }
            }
            if (!committed) return@async Result.failure(StaleAccountException())
            appScope.launch(ioDispatcher) {
                if (isCurrentAccount(targetGeneration, acceptedOwner)) {
                    runSuspendCatching { reviewTrigger.onMaskCreated() }
                }
            }
            Result.success(created)
        }.await()
    }

    override suspend fun updateMaskedEmail(
        id: String,
        params: UpdateMaskedEmailParams,
    ): Result<MaskedEmail?> = updateMaskedEmail(id, params, expectedGeneration = null)

    override suspend fun updateMaskedEmail(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val normalized = params.normalized().getOrElse { return@async Result.failure(it) }
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())

            val updated = jmapApi.updateMaskedEmail(token, id, normalized)
                .map { it?.toDomain() }
                .getOrElse { return@async Result.failure(it) }
            var committed = false
            sessionRepository.runIfCurrentAccount(targetGeneration) {
                if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                    committed = true
                    if (updated != null) {
                        cache.upsert(acceptedOwner, updated)
                    }
                    emitChange(
                        updateChange(updated, targetGeneration),
                        expectedGeneration = targetGeneration,
                        expectedOwner = acceptedOwner,
                    )
                }
            }
            if (!committed) return@async Result.failure(StaleAccountException())
            Result.success(updated)
        }.await()
    }

    override suspend fun updateMaskedEmailForAccount(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedOwner: String,
        expectedGeneration: Long,
    ): Result<MaskedEmail?> = appScope.async(ioDispatcher) {
        val normalized = params.normalized().getOrElse { return@async Result.failure(it) }
        val token = sessionRepository.withCurrentAccount(expectedGeneration) {
            tokenStorage.getToken()?.takeIf { cacheOwner(it) == expectedOwner }
        } ?: return@async Result.failure(StaleAccountException())

        val updated = jmapApi.updateMaskedEmail(token, id, normalized)
            .map { it?.toDomain() }
            .getOrElse { return@async Result.failure(it) }
        var committed = false
        sessionRepository.runIfCurrentAccount(expectedGeneration) {
            if (tokenStorage.getToken()?.let(::cacheOwner) == expectedOwner) {
                committed = true
                if (updated != null) {
                    cache.upsert(expectedOwner, updated)
                }
                emitChange(
                    updateChange(updated, expectedGeneration),
                    expectedGeneration = expectedGeneration,
                    expectedOwner = expectedOwner,
                )
            }
        }
        if (!committed) return@async Result.failure(StaleAccountException())
        Result.success(updated)
    }.await()

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
    ): Result<BatchMutationResult> = updateMaskedEmails(updates, expectedGeneration = null)

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        if (updates.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val normalized = LinkedHashMap<String, UpdateMaskedEmailParams>(updates.size)
            for ((id, params) in updates) {
                normalized[id] = params.normalized().getOrElse { return@async Result.failure(it) }
            }
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())
            batchMutation(token, normalized, targetGeneration, acceptedOwner)
        }.await()
    }

    /**
     * A state flip, NOT `destroy`. A mask in state `deleted` stays on the
     * account — it appears under "Review deleted masked addresses" in Fastmail's
     * web UI and under this app's "Archived" filter — so the operation is
     * reversible, which is what the Archive dialog and the Undo snackbar
     * promise. `destroy` removes the record outright and leaves Undo updating
     * an id the server no longer knows.
     */
    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> =
        archiveMaskedEmail(id, expectedGeneration = null)

    override suspend fun archiveMaskedEmail(
        id: String,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())

            val archived = jmapApi.updateMaskedEmail(
                token = token,
                id = id,
                params = UpdateMaskedEmailParams(state = EmailState.DELETED),
            )
                .map { it?.toDomain() }
                .getOrElse { return@async Result.failure(it) }
            var committed = false
            sessionRepository.runIfCurrentAccount(targetGeneration) {
                if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                    committed = true
                    if (archived != null) {
                        cache.upsert(acceptedOwner, archived)
                    }
                    emitChange(
                        updateChange(archived, targetGeneration),
                        expectedGeneration = targetGeneration,
                        expectedOwner = acceptedOwner,
                    )
                }
            }
            if (!committed) return@async Result.failure(StaleAccountException())
            Result.success(archived)
        }.await()
    }

    override suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        archiveMaskedEmails(ids, expectedGeneration = null)

    override suspend fun archiveMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        val uniqueIds = ids.toSet()
        if (uniqueIds.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())
            val archiveParams = UpdateMaskedEmailParams(state = EmailState.DELETED)
            batchMutation(token, uniqueIds.associateWith { archiveParams }, targetGeneration, acceptedOwner)
        }.await()
    }

    override suspend fun destroyMaskedEmail(id: String): Result<Unit> =
        destroyMaskedEmail(id, expectedGeneration = null)

    override suspend fun destroyMaskedEmail(
        id: String,
        expectedGeneration: Long?,
    ): Result<Unit> {
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())

            jmapApi.deleteMaskedEmail(
                token = token,
                id = id,
                beforeRemoteCall = acceptedAccountGuard(targetGeneration, acceptedOwner),
            ).getOrElse { return@async Result.failure(it) }
            var committed = false
            sessionRepository.runIfCurrentAccount(targetGeneration) {
                if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                    committed = true
                    cache.remove(acceptedOwner, id)
                    emitChange(
                        MaskedEmailChange.Destroyed(
                            id = id,
                            accountGeneration = targetGeneration,
                        ),
                        expectedGeneration = targetGeneration,
                        expectedOwner = acceptedOwner,
                    )
                }
            }
            if (!committed) return@async Result.failure(StaleAccountException())
            Result.success(Unit)
        }.await()
    }

    override suspend fun destroyMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        destroyMaskedEmails(ids, expectedGeneration = null)

    override suspend fun destroyMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        val uniqueIds = ids.toCollection(LinkedHashSet())
        if (uniqueIds.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        val targetGeneration = expectedGeneration ?: sessionRepository.accountGeneration
        if (expectedGeneration != null && sessionRepository.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val acceptedToken = tokenStorage.getToken()
            ?: return Result.failure(IllegalStateException("Not authenticated"))
        val acceptedOwner = cacheOwner(acceptedToken)
        return appScope.async(ioDispatcher) {
            val token = sessionRepository.withCurrentAccount(targetGeneration) {
                tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
            } ?: return@async Result.failure(StaleAccountException())

            val batch = jmapApi.deleteMaskedEmails(
                token = token,
                ids = uniqueIds,
                beforeRemoteCall = acceptedAccountGuard(targetGeneration, acceptedOwner),
            ).getOrElse { return@async Result.failure(it) }
            var committed = false
            sessionRepository.runIfCurrentAccount(targetGeneration) {
                if (tokenStorage.getToken()?.let(::cacheOwner) == acceptedOwner) {
                    committed = true
                    if (batch.hasSuccesses) {
                        cache.removeAll(acceptedOwner, batch.succeededIds)
                        emitChange(
                            MaskedEmailChange.BatchDestroyed(
                                ids = batch.succeededIds,
                                accountGeneration = targetGeneration,
                            ),
                            expectedGeneration = targetGeneration,
                            expectedOwner = acceptedOwner,
                        )
                    }
                    if (batch.hasUnknowns) {
                        emitChange(
                            MaskedEmailChange.FullRefresh(accountGeneration = targetGeneration),
                            expectedGeneration = targetGeneration,
                            expectedOwner = acceptedOwner,
                        )
                    }
                }
            }
            if (!committed) return@async Result.failure(StaleAccountException())
            Result.success(batch)
        }.await()
    }

    private fun acceptedAccountGuard(
        targetGeneration: Long,
        acceptedOwner: String,
    ): suspend () -> Unit = {
        val active = sessionRepository.withCurrentAccount(targetGeneration) {
            tokenStorage.getToken()?.takeIf { cacheOwner(it) == acceptedOwner }
        }
        if (active == null) throw StaleAccountException()
    }

    private fun updateChange(updated: MaskedEmail?, accountGeneration: Long): MaskedEmailChange =
        if (updated != null) {
            MaskedEmailChange.Upserted(updated, accountGeneration = accountGeneration)
        } else {
            MaskedEmailChange.FullRefresh(accountGeneration = accountGeneration)
        }

    private companion object {
        const val MAX_DELTA_PAGES = 5
        const val CHANGES_BUFFER_CAPACITY = 64
    }
}

private fun MaskedEmailDto.toDomain(): MaskedEmail {
    return MaskedEmail(
        id = id,
        email = email,
        state = state,
        forDomain = forDomain,
        description = description,
        createdBy = createdBy,
        url = url,
        emailPrefix = emailPrefix,
        createdAt = createdAt?.let { parseInstant(it) },
        lastMessageAt = lastMessageAt?.let { parseInstant(it) }
    )
}

private fun parseInstant(dateString: String): Instant? =
    runCatching { Instant.parse(dateString) }.getOrNull()
