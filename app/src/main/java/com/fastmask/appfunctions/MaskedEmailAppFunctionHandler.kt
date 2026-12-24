package com.fastmask.appfunctions

import com.fastmask.core.IoDispatcher
import com.fastmask.core.runSuspendCatching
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
 * fail-closed app-lock and session gates.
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
        val isLocked = runSuspendCatching { appLockSetting.lockAtLaunch() }
            .getOrDefault(true)
        if (isLocked) {
            return@withContext CreatedMaskResult(status = CreatedMaskStatus.LOCKED)
        }

        val session = runSuspendCatching { sessionRepository.current() }
            .getOrDefault(Session.SIGNED_OUT)
        when (session) {
            Session.SIGNED_OUT -> {
                return@withContext CreatedMaskResult(status = CreatedMaskStatus.SIGNED_OUT)
            }
            Session.DEMO -> {
                return@withContext CreatedMaskResult(status = CreatedMaskStatus.DEMO_MODE)
            }
            Session.ACCOUNT -> Unit
        }

        val normalizedParams = CreateMaskedEmailParams(
            state = EmailState.ENABLED,
            forDomain = forDomain,
            description = description?.trim(),
        ).normalized().getOrElse {
            return@withContext CreatedMaskResult(status = CreatedMaskStatus.INVALID_DOMAIN)
        }

        maskedEmailRepository.createMaskedEmail(normalizedParams).fold(
            onSuccess = { mask ->
                CreatedMaskResult(
                    status = CreatedMaskStatus.CREATED,
                    email = mask.email,
                    id = mask.id,
                    forDomain = mask.forDomain,
                    description = mask.description,
                )
            },
            onFailure = {
                CreatedMaskResult(status = CreatedMaskStatus.FAILED)
            },
        )
    }
}
