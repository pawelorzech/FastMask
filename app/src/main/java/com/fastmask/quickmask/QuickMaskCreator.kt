package com.fastmask.quickmask

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.DefaultPrefixSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import javax.inject.Inject

/** Every non-[Created] branch means NO mask was created. */
sealed interface QuickMaskResult {

    data class Created(
        val id: String,
        val email: String,
        val accountGeneration: Long = 0L,
    ) : QuickMaskResult

    data object NotSignedIn : QuickMaskResult

    /** Demo mode — open the app; creating in-memory masks silently is a lie. */
    data object DemoMode : QuickMaskResult

    /** Biometric app lock is armed — the tile must not be a way around it. */
    data object LockRequired : QuickMaskResult

    data class Failed(
        val cause: Throwable,
        val accountGeneration: Long? = 0L,
    ) : QuickMaskResult
}

class QuickMaskCreator @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val appLockSetting: AppLockSetting,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val defaultPrefixSetting: DefaultPrefixSetting,
) {

    suspend fun create(): QuickMaskResult {
        val snapshot = sessionRepository.currentSnapshot()
        when (snapshot.session) {
            Session.SIGNED_OUT -> return QuickMaskResult.NotSignedIn
            Session.DEMO -> return QuickMaskResult.DemoMode
            Session.ACCOUNT -> Unit
        }
        if (isAppLockEnabledFailClosed()) {
            return QuickMaskResult.LockRequired
        }

        return createMask(
            accountGeneration = snapshot.accountGeneration,
            requireAppLockCheck = true,
        )
    }

    /**
     * Runs Quick Mask creation after [com.fastmask.MainActivity]'s biometric
     * [com.fastmask.ui.lock.AppLockGate] has unlocked. Still re-checks the live
     * session so signed-out and demo modes can never mint a mask.
     */
    suspend fun createAfterUnlock(): QuickMaskResult {
        val snapshot = sessionRepository.currentSnapshot()
        when (snapshot.session) {
            Session.SIGNED_OUT -> return QuickMaskResult.NotSignedIn
            Session.DEMO -> return QuickMaskResult.DemoMode
            Session.ACCOUNT -> Unit
        }
        return createMask(
            accountGeneration = snapshot.accountGeneration,
            requireAppLockCheck = false,
        )
    }

    private suspend fun createMask(
        accountGeneration: Long,
        requireAppLockCheck: Boolean,
    ): QuickMaskResult {
        val stillCurrent = sessionRepository.withCurrentAccount(accountGeneration) { Unit } != null
        if (!stillCurrent) {
            return QuickMaskResult.Failed(cause = StaleAccountException())
        }
        val defaultPrefix = runSuspendCatching {
            MaskPrefix.sanitize(defaultPrefixSetting.currentDefaultPrefix())
                .take(MaskPrefix.MAX_LENGTH)
                .ifEmpty { null }
        }.getOrNull()
        if (requireAppLockCheck && isAppLockEnabledFailClosed()) {
            return QuickMaskResult.LockRequired
        }
        val postReadSnapshot = sessionRepository.currentSnapshot()
        when (postReadSnapshot.session) {
            Session.SIGNED_OUT -> return QuickMaskResult.NotSignedIn
            Session.DEMO -> return QuickMaskResult.DemoMode
            Session.ACCOUNT -> Unit
        }
        if (postReadSnapshot.accountGeneration != accountGeneration) {
            return QuickMaskResult.Failed(cause = StaleAccountException())
        }
        val params = CreateMaskedEmailParams(
            state = EmailState.ENABLED,
            emailPrefix = defaultPrefix,
        )
        return maskedEmailRepository.createMaskedEmail(
            params = params,
            expectedGeneration = accountGeneration,
        ).fold(
            onSuccess = { mask ->
                QuickMaskResult.Created(
                    id = mask.id,
                    email = mask.email,
                    accountGeneration = accountGeneration,
                )
            },
            onFailure = { error ->
                QuickMaskResult.Failed(
                    cause = error,
                    accountGeneration = accountGeneration,
                )
            }
        )
    }

    /**
     * Updates a newly created Quick Mask with inline-labeled metadata.
     * Enforces fail-closed App Lock and verifies [Session.ACCOUNT] (plus
     * [expectedGeneration] when supplied) so locked devices, signed-out/demo
     * sessions, and stale notifications after an account switch never send a
     * background JMAP mutation.
     */
    suspend fun label(
        id: String,
        forDomain: String?,
        description: String?,
        expectedGeneration: Long? = null,
    ): Boolean {
        if (isAppLockEnabledFailClosed()) return false
        if (forDomain == null && description == null) return false
        val targetGeneration = resolveAuthorizedGeneration(expectedGeneration) ?: return false
        return maskedEmailRepository.updateMaskedEmail(
            id = id,
            params = UpdateMaskedEmailParams(
                forDomain = forDomain,
                description = description,
            ),
            expectedGeneration = targetGeneration,
        ).isSuccess
    }

    /**
     * Irreversible on purpose, and the one place in the app that is. The mask is
     * seconds old and was never given to anyone, so the user asking to take it
     * back means "remove it", not "archive it" — the opposite of what the
     * detail screen's Archive button promises. Enforces fail-closed App Lock and
     * verifies [Session.ACCOUNT] (plus [expectedGeneration] when supplied) so
     * locked devices, signed-out/demo sessions, and stale notifications after an
     * account switch never destroy a mask.
     */
    suspend fun undo(
        id: String,
        expectedGeneration: Long? = null,
    ): Boolean {
        if (isAppLockEnabledFailClosed()) return false
        val targetGeneration = resolveAuthorizedGeneration(expectedGeneration) ?: return false
        return maskedEmailRepository.destroyMaskedEmail(
            id = id,
            expectedGeneration = targetGeneration,
        ).isSuccess
    }

    private suspend fun isAppLockEnabledFailClosed(): Boolean =
        runSuspendCatching { appLockSetting.isAppLockEnabled() }.getOrDefault(true)

    private suspend fun resolveAuthorizedGeneration(expectedGeneration: Long?): Long? {
        if (expectedGeneration != null) {
            return sessionRepository.withCurrentAccount(expectedGeneration) { expectedGeneration }
        }
        val snapshot = sessionRepository.currentSnapshot()
        if (snapshot.session != Session.ACCOUNT) return null
        return snapshot.accountGeneration
    }
}
