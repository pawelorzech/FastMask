package com.fastmask.quickmask

import com.fastmask.domain.diagnostics.LocalErrorLoggingSuppression
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Every non-[Created] branch means NO mask was created. */
sealed interface QuickMaskResult {

    data class Created(val id: String, val email: String) : QuickMaskResult

    data object NotSignedIn : QuickMaskResult

    /** Demo mode — open the app; creating in-memory masks silently is a lie. */
    data object DemoMode : QuickMaskResult

    /** Biometric app lock is armed — the tile must not be a way around it. */
    data object LockRequired : QuickMaskResult

    data class Failed(val cause: Throwable) : QuickMaskResult
}

class QuickMaskCreator @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val appLockSetting: AppLockSetting,
    private val maskedEmailRepository: MaskedEmailRepository,
) {

    suspend fun create(): QuickMaskResult {
        when (sessionRepository.current()) {
            Session.SIGNED_OUT -> return QuickMaskResult.NotSignedIn
            Session.DEMO -> return QuickMaskResult.DemoMode
            Session.ACCOUNT -> Unit
        }
        if (appLockSetting.isAppLockEnabled()) {
            return QuickMaskResult.LockRequired
        }

        return createMask()
    }

    /**
     * Runs Quick Mask creation after [com.fastmask.MainActivity]'s biometric
     * [com.fastmask.ui.lock.AppLockGate] has unlocked. Still re-checks the live
     * session so signed-out and demo modes can never mint a mask.
     */
    suspend fun createAfterUnlock(): QuickMaskResult {
        when (sessionRepository.current()) {
            Session.SIGNED_OUT -> return QuickMaskResult.NotSignedIn
            Session.DEMO -> return QuickMaskResult.DemoMode
            Session.ACCOUNT -> Unit
        }
        return createMask()
    }

    private suspend fun createMask(): QuickMaskResult {
        val params = CreateMaskedEmailParams(state = EmailState.ENABLED)
        return withContext(LocalErrorLoggingSuppression()) {
            maskedEmailRepository.createMaskedEmail(params)
        }.fold(
            onSuccess = { mask ->
                QuickMaskResult.Created(id = mask.id, email = mask.email)
            },
            onFailure = { error -> QuickMaskResult.Failed(cause = error) }
        )
    }

    /**
     * Updates a newly created Quick Mask with inline-labeled metadata.
     * Re-checks [Session.ACCOUNT] so signed-out or demo sessions never send a
     * background JMAP mutation.
     */
    suspend fun label(
        id: String,
        forDomain: String?,
        description: String?,
    ): Boolean {
        if (sessionRepository.current() != Session.ACCOUNT) return false
        if (forDomain == null && description == null) return false
        return withContext(LocalErrorLoggingSuppression()) {
            maskedEmailRepository.updateMaskedEmail(
                id = id,
                params = UpdateMaskedEmailParams(
                    forDomain = forDomain,
                    description = description,
                ),
            )
        }.isSuccess
    }

    /**
     * Irreversible on purpose, and the one place in the app that is. The mask is
     * seconds old and was never given to anyone, so the user asking to take it
     * back means "remove it", not "archive it" — the opposite of what the
     * detail screen's Archive button promises. Re-checks [Session.ACCOUNT] so
     * signed-out or demo sessions never destroy a mask.
     */
    suspend fun undo(id: String): Boolean {
        if (sessionRepository.current() != Session.ACCOUNT) return false
        return maskedEmailRepository.destroyMaskedEmail(id).isSuccess
    }
}
