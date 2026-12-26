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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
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
        realRepo.changes.filter { sessionRepository.session.value == Session.ACCOUNT },
        demoRepo.changes.filter { sessionRepository.session.value.isDemo },
    )

    override val cachedSnapshotUpdates: Flow<Unit> = merge(
        realRepo.cachedSnapshotUpdates.filter { sessionRepository.session.value == Session.ACCOUNT },
        demoRepo.cachedSnapshotUpdates.filter { sessionRepository.session.value.isDemo },
    )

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
        current().updateMaskedEmail(id, params)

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
