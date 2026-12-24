package com.fastmask.appfunctions

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.normalized
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Supplies the Hilt-managed [MaskedEmailAppFunctionHandler] from [android.app.Application]
 * without referencing API 36+ AppFunctions platform classes on older Android versions.
 */
interface MaskedEmailAppFunctionProvider {
    val maskedEmailAppFunctionHandler: MaskedEmailAppFunctionHandler
}

/**
 * Executes create-only masked email requests from Android 16+ AppFunctions behind strict
 * fail-closed app-lock and account-bound session gates.
 */
class MaskedEmailAppFunctionHandler @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val appLockSetting: AppLockSetting,
    private val maskedEmailRepository: MaskedEmailRepository,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun createMaskedEmail(
        forDomain: String? = null,
        description: String? = null,
    ): CreatedMaskResult = withContext(ioDispatcher) {
        if (isLocked()) {
            return@withContext CreatedMaskResult(status = CreatedMaskStatus.LOCKED)
        }

        val snapshot = runSuspendCatching { sessionRepository.currentSnapshotWithOwner() }
            .getOrElse {
                return@withContext CreatedMaskResult(status = CreatedMaskStatus.SIGNED_OUT)
            }
        val expectedOwner = when (snapshot.session) {
            Session.SIGNED_OUT -> {
                return@withContext CreatedMaskResult(status = CreatedMaskStatus.SIGNED_OUT)
            }
            Session.DEMO -> {
                return@withContext CreatedMaskResult(status = CreatedMaskStatus.DEMO_MODE)
            }
            Session.ACCOUNT -> snapshot.accountOwner ?: return@withContext CreatedMaskResult(
                status = CreatedMaskStatus.SIGNED_OUT,
            )
        }

        val normalizedParams = CreateMaskedEmailParams(
            state = EmailState.ENABLED,
            forDomain = forDomain,
            description = description?.trim(),
        ).normalized().getOrElse {
            return@withContext CreatedMaskResult(status = CreatedMaskStatus.INVALID_DOMAIN)
        }

        // Recheck App Lock right at the credential gate before dispatching any JMAP request.
        if (isLocked()) {
            return@withContext CreatedMaskResult(status = CreatedMaskStatus.LOCKED)
        }

        maskedEmailRepository.createMaskedEmailForAccount(
            params = normalizedParams,
            expectedOwner = expectedOwner,
            expectedGeneration = snapshot.accountGeneration,
        ).fold(
            onSuccess = { mask ->
                // Fail closed before returning if App Lock was armed or the active account
                // changed while the network call was in flight.
                if (isLocked()) {
                    return@fold CreatedMaskResult(status = CreatedMaskStatus.LOCKED)
                }
                val stillCurrent = runSuspendCatching {
                    sessionRepository.withCurrentAccount(snapshot.accountGeneration) {
                        true
                    } == true
                }.getOrDefault(false)
                if (!stillCurrent) {
                    return@fold staleAccountResult()
                }
                CreatedMaskResult(
                    status = CreatedMaskStatus.CREATED,
                    email = mask.email,
                    id = mask.id,
                    forDomain = mask.forDomain,
                    description = mask.description,
                )
            },
            onFailure = { error ->
                if (error is StaleAccountException) {
                    staleAccountResult()
                } else {
                    CreatedMaskResult(status = CreatedMaskStatus.FAILED)
                }
            },
        )
    }

    private suspend fun isLocked(): Boolean =
        runSuspendCatching { appLockSetting.lockAtLaunch() }.getOrDefault(true)

    private suspend fun staleAccountResult(): CreatedMaskResult {
        if (isLocked()) {
            return CreatedMaskResult(status = CreatedMaskStatus.LOCKED)
        }
        return when (runSuspendCatching { sessionRepository.current() }.getOrDefault(Session.SIGNED_OUT)) {
            Session.SIGNED_OUT -> CreatedMaskResult(status = CreatedMaskStatus.SIGNED_OUT)
            Session.DEMO -> CreatedMaskResult(status = CreatedMaskStatus.DEMO_MODE)
            Session.ACCOUNT -> CreatedMaskResult(status = CreatedMaskStatus.FAILED)
        }
    }
}
