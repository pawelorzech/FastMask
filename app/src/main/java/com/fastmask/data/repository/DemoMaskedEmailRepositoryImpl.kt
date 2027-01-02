package com.fastmask.data.repository

import com.fastmask.data.demo.demoMasks
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.model.applyUpdate
import com.fastmask.domain.model.normalized
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DemoMaskedEmailRepositoryImpl @Inject constructor() : MaskedEmailRepository {

    /** Debug builds swap this for break-UI fixtures (src/debug FixtureReceiver); release keeps [demoMasks]. */
    @Volatile
    internal var seed: (Instant) -> List<MaskedEmail> = ::demoMasks

    /**
     * Debug builds (FixtureReceiver, `--ez cache true`) flip this so screens that read the cached list, such as the
     * create screen duplicate warning, can be captured in demo mode. Nothing in release sets it.
     */
    @Volatile
    internal var exposeCache: Boolean = false

    private val state = MutableStateFlow(demoMasks(Instant.now()))

    private val _changes = MutableSharedFlow<MaskedEmailChange>(
        extraBufferCapacity = CHANGES_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )
    override val changes: Flow<MaskedEmailChange> = _changes.asSharedFlow()

    override val cachedSnapshotUpdates: Flow<Unit> = emptyFlow()

    override val cachedSnapshotUpdateEvents: Flow<CachedSnapshotUpdate> = emptyFlow()

    private suspend fun emitChange(change: MaskedEmailChange) {
        if (!_changes.tryEmit(change)) {
            _changes.emit(MaskedEmailChange.FullRefresh())
        }
    }

    /** Restores the seed masks, dated relative to [now] so they look as fresh as when demo mode was first entered. */
    fun reset(now: Instant = Instant.now()) {
        state.value = seed(now)
    }

    /** [reset] plus a change signal, so an open list picks up a fixture swap at once. */
    internal fun reseed(now: Instant = Instant.now()) {
        reset(now)
        _changes.tryEmit(MaskedEmailChange.FullRefresh())
    }

    override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
        return Result.success(state.value)
    }

    override suspend fun getMaskedEmail(id: String): Result<MaskedEmail?> {
        return Result.success(state.value.find { it.id == id })
    }

    override fun peekMaskedEmail(id: String): MaskedEmail? = state.value.find { it.id == id }

    override suspend fun cachedMaskedEmails(): CachedMasks? =
        if (exposeCache) CachedMasks(state.value, Instant.now()) else null

    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> {
        val normalized = params.normalized().getOrElse { return Result.failure(it) }
        val newMask = buildNewMask(normalized)
        state.update { current -> current + newMask }
        emitChange(MaskedEmailChange.Upserted(newMask))
        return Result.success(newMask)
    }

    override suspend fun updateMaskedEmail(id: String, params: UpdateMaskedEmailParams): Result<MaskedEmail?> {
        val normalized = params.normalized().getOrElse { return Result.failure(it) }
        return updateInPlace(id) { mask -> mask.applyUpdate(normalized) }
    }

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
    ): Result<BatchMutationResult> {
        if (updates.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        val normalized = LinkedHashMap<String, UpdateMaskedEmailParams>(updates.size)
        for ((id, params) in updates) {
            normalized[id] = params.normalized().getOrElse { return Result.failure(it) }
        }
        var updatedMasks = emptyList<MaskedEmail>()
        var succeededIds = emptySet<String>()
        state.update { current ->
            val found = LinkedHashSet<String>()
            val patched = ArrayList<MaskedEmail>(normalized.size)
            val next = current.map { mask ->
                val patch = normalized[mask.id]
                if (patch != null) {
                    found += mask.id
                    mask.applyUpdate(patch).also { patched += it }
                } else {
                    mask
                }
            }
            succeededIds = found
            updatedMasks = patched
            next
        }
        val failedIds = normalized.keys.filterTo(LinkedHashSet()) { it !in succeededIds }
        if (updatedMasks.isNotEmpty()) {
            emitChange(MaskedEmailChange.BatchUpserted(updatedMasks))
        }
        return Result.success(BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds))
    }

    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> =
        updateInPlace(id) { mask -> mask.copy(state = EmailState.DELETED) }

    override suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> {
        val uniqueIds = ids.toSet()
        if (uniqueIds.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        val archiveParams = UpdateMaskedEmailParams(state = EmailState.DELETED)
        return updateMaskedEmails(uniqueIds.associateWith { archiveParams })
    }

    override suspend fun destroyMaskedEmail(id: String): Result<Unit> {
        var found = false
        state.update { current ->
            found = false
            current.filter { mask ->
                if (mask.id == id) {
                    found = true
                    false
                } else {
                    true
                }
            }
        }
        return if (found) {
            emitChange(MaskedEmailChange.Destroyed(id))
            Result.success(Unit)
        } else {
            Result.failure(NoSuchElementException("Demo mask not found: $id"))
        }
    }

    override suspend fun destroyMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> {
        val uniqueIds = ids.toCollection(LinkedHashSet())
        if (uniqueIds.isEmpty()) {
            return Result.success(BatchMutationResult(emptySet(), emptySet()))
        }
        var succeededIds: Set<String> = emptySet()
        state.update { current ->
            val found = LinkedHashSet<String>()
            val next = current.filter { mask ->
                if (mask.id in uniqueIds) {
                    found += mask.id
                    false
                } else {
                    true
                }
            }
            succeededIds = found
            next
        }
        val failedIds = uniqueIds.filterTo(LinkedHashSet()) { it !in succeededIds }
        if (succeededIds.isNotEmpty()) {
            emitChange(MaskedEmailChange.BatchDestroyed(succeededIds))
        }
        return Result.success(BatchMutationResult(succeededIds = succeededIds, failedIds = failedIds))
    }

    private suspend fun updateInPlace(
        id: String,
        transform: (MaskedEmail) -> MaskedEmail,
    ): Result<MaskedEmail?> {
        var updatedMask: MaskedEmail? = null
        state.update { current ->
            updatedMask = null
            current.map { mask ->
                if (mask.id == id) {
                    transform(mask).also { updatedMask = it }
                } else {
                    mask
                }
            }
        }
        val confirmed = updatedMask
        return if (confirmed != null) {
            emitChange(MaskedEmailChange.Upserted(confirmed))
            Result.success(confirmed)
        } else {
            Result.failure(NoSuchElementException("Demo mask not found: $id"))
        }
    }

    private fun buildNewMask(params: CreateMaskedEmailParams): MaskedEmail {
        val id = "demo-${UUID.randomUUID().toString().substring(0, 8)}"
        val prefix = params.emailPrefix ?: generatePrefix()
        val email = "$prefix@fastmask.com"
        val now = Instant.now()
        return MaskedEmail(
            id = id,
            email = email,
            state = params.state,
            forDomain = params.forDomain,
            description = params.description,
            createdBy = "demo",
            url = params.url,
            emailPrefix = prefix,
            createdAt = now,
            lastMessageAt = null
        )
    }

    private fun generatePrefix(): String {
        val word1 = WORDS_A.random()
        val word2 = WORDS_B.random()
        val digits = (100..999).random()
        return "$word1.$word2$digits"
    }

    companion object {
        private const val CHANGES_BUFFER_CAPACITY = 64
        private val WORDS_A = listOf(
            "quiet", "blue", "calm", "gentle", "warm", "bright", "clever",
            "swift", "mellow", "sharp", "bold", "kind", "wild", "soft"
        )
        private val WORDS_B = listOf(
            "harbor", "morning", "river", "bridge", "silk", "echo", "path",
            "cloud", "frost", "flame", "field", "stone", "valley", "sky"
        )
    }
}
