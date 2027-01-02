package com.fastmask.data.repository

import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.withAccountGeneration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MaskedEmailRepositoryDispatcher @Inject constructor(
    private val realRepo: MaskedEmailRepositoryImpl,
    private val demoRepo: DemoMaskedEmailRepositoryImpl,
    private val sessionRepository: SessionRepository,
) : MaskedEmailRepository {

    private data class TaggedChange(
        val fromDemo: Boolean,
        val change: MaskedEmailChange,
    )

    private data class TaggedSnapshotUpdate(
        val fromDemo: Boolean,
        val generation: Long,
    )

    private data class TaggedSnapshotUpdateEvent(
        val fromDemo: Boolean,
        val generation: Long,
        val event: CachedSnapshotUpdate,
    )

    override val changes: Flow<MaskedEmailChange> = merge(
        realRepo.changes.mapNotNull { change ->
            val session = sessionRepository.session.value
            val currentGen = sessionRepository.accountGeneration
            if (session != Session.ACCOUNT) {
                null
            } else {
                val eventGen = change.accountGeneration
                if (eventGen != null && eventGen != currentGen) {
                    null
                } else {
                    TaggedChange(
                        fromDemo = false,
                        change = change.withAccountGeneration(eventGen ?: currentGen),
                    )
                }
            }
        },
        demoRepo.changes.mapNotNull { change ->
            val session = sessionRepository.session.value
            val currentGen = sessionRepository.accountGeneration
            if (!session.isDemo) {
                null
            } else {
                val eventGen = change.accountGeneration
                if (eventGen != null && eventGen != currentGen) {
                    null
                } else {
                    TaggedChange(
                        fromDemo = true,
                        change = change.withAccountGeneration(eventGen ?: currentGen),
                    )
                }
            }
        },
    ).mapNotNull { tagged ->
        val session = sessionRepository.session.value
        val currentGen = sessionRepository.accountGeneration
        val sessionMatches = if (tagged.fromDemo) session.isDemo else session == Session.ACCOUNT
        val eventGen = tagged.change.accountGeneration
        if (sessionMatches && eventGen != null && eventGen == currentGen) {
            tagged.change
        } else {
            null
        }
    }

    override val cachedSnapshotUpdates: Flow<Unit> = merge(
        realRepo.cachedSnapshotUpdates.mapNotNull {
            if (sessionRepository.session.value == Session.ACCOUNT) {
                TaggedSnapshotUpdate(fromDemo = false, generation = sessionRepository.accountGeneration)
            } else {
                null
            }
        },
        demoRepo.cachedSnapshotUpdates.mapNotNull {
            if (sessionRepository.session.value.isDemo) {
                TaggedSnapshotUpdate(fromDemo = true, generation = sessionRepository.accountGeneration)
            } else {
                null
            }
        },
    ).mapNotNull { tagged ->
        val session = sessionRepository.session.value
        val sessionMatches = if (tagged.fromDemo) session.isDemo else session == Session.ACCOUNT
        if (sessionMatches && tagged.generation == sessionRepository.accountGeneration) Unit else null
    }

    override val cachedSnapshotUpdateEvents: Flow<CachedSnapshotUpdate> = merge(
        realRepo.cachedSnapshotUpdateEvents.mapNotNull { event ->
            if (sessionRepository.session.value == Session.ACCOUNT) {
                TaggedSnapshotUpdateEvent(
                    fromDemo = false,
                    generation = sessionRepository.accountGeneration,
                    event = event,
                )
            } else {
                null
            }
        },
        demoRepo.cachedSnapshotUpdateEvents.mapNotNull { event ->
            if (sessionRepository.session.value.isDemo) {
                TaggedSnapshotUpdateEvent(
                    fromDemo = true,
                    generation = sessionRepository.accountGeneration,
                    event = event,
                )
            } else {
                null
            }
        },
    ).mapNotNull { tagged ->
        val session = sessionRepository.session.value
        val sessionMatches = if (tagged.fromDemo) session.isDemo else session == Session.ACCOUNT
        if (sessionMatches && tagged.generation == sessionRepository.accountGeneration) {
            tagged.event
        } else {
            null
        }
    }

    private suspend fun current(): MaskedEmailRepository =
        if (sessionRepository.current().isDemo) demoRepo else realRepo

    override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> =
        current().getMaskedEmails()

    override suspend fun getMaskedEmail(id: String): Result<MaskedEmail?> =
        current().getMaskedEmail(id)

    override fun peekMaskedEmail(id: String): MaskedEmail? {
        val current = sessionRepository.session.value
        return when {
            current.isDemo -> demoRepo.peekMaskedEmail(id)
            current.isSignedIn -> realRepo.peekMaskedEmail(id)
            else -> null
        }
    }

    override suspend fun cachedMaskedEmails(): CachedMasks? =
        current().cachedMaskedEmails()

    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> =
        createMaskedEmail(params, expectedGeneration = null)

    override suspend fun createMaskedEmail(
        params: CreateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.createMaskedEmail(params, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun updateMaskedEmail(id: String, params: UpdateMaskedEmailParams): Result<MaskedEmail?> =
        updateMaskedEmail(id, params, expectedGeneration = null)

    override suspend fun updateMaskedEmail(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.updateMaskedEmail(id, params, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun updateMaskedEmailForAccount(
        id: String,
        params: UpdateMaskedEmailParams,
        expectedOwner: String,
        expectedGeneration: Long,
    ): Result<MaskedEmail?> = realRepo.updateMaskedEmailForAccount(
        id = id,
        params = params,
        expectedOwner = expectedOwner,
        expectedGeneration = expectedGeneration,
    )

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
    ): Result<BatchMutationResult> = updateMaskedEmails(updates, expectedGeneration = null)

    override suspend fun updateMaskedEmails(
        updates: Map<String, UpdateMaskedEmailParams>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.updateMaskedEmails(updates, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> =
        archiveMaskedEmail(id, expectedGeneration = null)

    override suspend fun archiveMaskedEmail(
        id: String,
        expectedGeneration: Long?,
    ): Result<MaskedEmail?> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.archiveMaskedEmail(id, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        archiveMaskedEmails(ids, expectedGeneration = null)

    override suspend fun archiveMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.archiveMaskedEmails(ids, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun destroyMaskedEmail(id: String): Result<Unit> =
        destroyMaskedEmail(id, expectedGeneration = null)

    override suspend fun destroyMaskedEmail(id: String, expectedGeneration: Long?): Result<Unit> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.destroyMaskedEmail(id, expectedGeneration ?: snapshot.accountGeneration)
    }

    override suspend fun destroyMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        destroyMaskedEmails(ids, expectedGeneration = null)

    override suspend fun destroyMaskedEmails(
        ids: Collection<String>,
        expectedGeneration: Long?,
    ): Result<BatchMutationResult> {
        val snapshot = sessionRepository.currentSnapshot()
        if (expectedGeneration != null && snapshot.accountGeneration != expectedGeneration) {
            return Result.failure(StaleAccountException())
        }
        val target = if (snapshot.session.isDemo) demoRepo else realRepo
        return target.destroyMaskedEmails(ids, expectedGeneration ?: snapshot.accountGeneration)
    }
}
