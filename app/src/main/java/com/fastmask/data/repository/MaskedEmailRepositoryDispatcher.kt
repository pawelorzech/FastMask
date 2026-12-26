package com.fastmask.data.repository

import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.withAccountGeneration
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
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
                    change.withAccountGeneration(eventGen ?: currentGen)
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
                    change.withAccountGeneration(eventGen ?: currentGen)
                }
            }
        },
    ).filter { change ->
        val eventGen = change.accountGeneration
        eventGen == null || eventGen == sessionRepository.accountGeneration
    }

    override val cachedSnapshotUpdates: Flow<Unit> = merge(
        realRepo.cachedSnapshotUpdates.mapNotNull {
            if (sessionRepository.session.value == Session.ACCOUNT) sessionRepository.accountGeneration else null
        },
        demoRepo.cachedSnapshotUpdates.mapNotNull {
            if (sessionRepository.session.value.isDemo) sessionRepository.accountGeneration else null
        },
    ).mapNotNull { eventGen ->
        if (eventGen == sessionRepository.accountGeneration) Unit else null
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
        current().createMaskedEmail(params)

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
    ): Result<BatchMutationResult> = current().updateMaskedEmails(updates)

    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> =
        current().archiveMaskedEmail(id)

    override suspend fun archiveMaskedEmails(ids: Collection<String>): Result<BatchMutationResult> =
        current().archiveMaskedEmails(ids)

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
