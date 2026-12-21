package com.fastmask.ui.widget

import com.fastmask.core.runSuspendCatching
import com.fastmask.data.local.AppLockStore
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loads the current [FastMaskWidgetState] directly from [AppLockStore],
 * [SessionRepository], and the encrypted offline [com.fastmask.data.local.MaskedEmailCache].
 *
 * Fails closed: any error reading the lock store or session yields [FastMaskWidgetState.Locked]
 * or [FastMaskWidgetState.SignedOut] so plaintext addresses are never leaked.
 */
@Singleton
class FastMaskWidgetStateLoader @Inject constructor(
    private val appLockStore: AppLockStore,
    private val sessionRepository: SessionRepository,
    private val maskedEmailRepository: MaskedEmailRepository,
) {
    internal suspend fun loadState(): FastMaskWidgetState {
        val locked = runSuspendCatching { appLockStore.lockAtLaunch() }.getOrElse { true }
        if (locked) return FastMaskWidgetState.Locked

        val session = runSuspendCatching { sessionRepository.current() }
            .getOrElse { Session.SIGNED_OUT }
        if (session != Session.ACCOUNT) {
            return mapToWidgetState(locked = false, session = session, cachedMasks = null)
        }

        val cached = runSuspendCatching { maskedEmailRepository.cachedMaskedEmails()?.masks }
            .getOrNull()
        return mapToWidgetState(locked = false, session = session, cachedMasks = cached)
    }
}
