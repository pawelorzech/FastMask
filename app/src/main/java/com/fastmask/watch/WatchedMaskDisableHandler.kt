package com.fastmask.watch

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMasksRepository
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException

enum class WatchDisableOutcome {
    DISABLED,
    FAILED,
    UNCONFIRMED,
    REQUIRES_UNLOCK,
    REJECTED_STALE,
}

/**
 * Authorizes and executes a notification "Disable mask" action.
 *
 * Re-checks account ownership, active watch membership, one-time token validity,
 * and App Lock state (fail-closed) at tap time before mutating the mask. Binds
 * the server mutation and all notification updates/cancellations to the authorized
 * account owner and generation under the session account-transition boundary.
 */
@Singleton
class WatchedMaskDisableHandler internal constructor(
    private val watchedMasksRepository: WatchedMasksRepository,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val appLockSetting: AppLockSetting,
    private val alertNotifier: WatchedMaskAlertNotifier,
    private val disableTokenStore: WatchDisableTokenStore,
    private val timeoutMs: Long,
) {
    @Inject
    constructor(
        watchedMasksRepository: WatchedMasksRepository,
        maskedEmailRepository: MaskedEmailRepository,
        appLockSetting: AppLockSetting,
        alertNotifier: WatchedMaskAlertNotifier,
        disableTokenStore: WatchDisableTokenStore,
    ) : this(
        watchedMasksRepository = watchedMasksRepository,
        maskedEmailRepository = maskedEmailRepository,
        appLockSetting = appLockSetting,
        alertNotifier = alertNotifier,
        disableTokenStore = disableTokenStore,
        timeoutMs = DEFAULT_DISABLE_TIMEOUT_MS,
    )

    suspend fun handleDisable(
        maskId: String,
        accountOwner: String,
        nonce: String,
    ): WatchDisableOutcome {
        if (maskId.isBlank() || accountOwner.isBlank() || nonce.isBlank()) {
            return WatchDisableOutcome.REJECTED_STALE
        }

        val snapshot = watchedMasksRepository.currentAccountSnapshot()
        if (snapshot == null || snapshot.owner != accountOwner || maskId !in snapshot.watermarks) {
            disableTokenStore.consume(nonce = nonce, maskId = maskId, owner = accountOwner)
            if (snapshot != null) {
                watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
                    alertNotifier.cancelAlert(maskId = maskId, accountOwner = accountOwner)
                }
            }
            return WatchDisableOutcome.REJECTED_STALE
        }

        if (!disableTokenStore.consume(nonce = nonce, maskId = maskId, owner = accountOwner)) {
            return WatchDisableOutcome.REJECTED_STALE
        }

        // Fail closed: if reading App Lock fails, require unlocking behind AppLockGate.
        val appLockEnabled = runSuspendCatching { appLockSetting.appLockEnabled.first() }
            .getOrDefault(true)
        if (appLockEnabled) {
            watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
                alertNotifier.showDisableRequiresUnlock(maskId = maskId, accountOwner = accountOwner)
            } ?: return WatchDisableOutcome.REJECTED_STALE
            return WatchDisableOutcome.REQUIRES_UNLOCK
        }

        watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
            alertNotifier.showDisablePending(maskId = maskId, accountOwner = accountOwner)
        } ?: return WatchDisableOutcome.REJECTED_STALE

        val outcome = try {
            withTimeout(timeoutMs) {
                val result = maskedEmailRepository.updateMaskedEmailForAccount(
                    id = maskId,
                    params = UpdateMaskedEmailParams(state = EmailState.DISABLED),
                    expectedOwner = snapshot.owner,
                    expectedGeneration = snapshot.generation,
                )
                result.fold(
                    onSuccess = { updated ->
                        if (updated == null || updated.state == EmailState.DISABLED) {
                            WatchDisableOutcome.DISABLED
                        } else {
                            WatchDisableOutcome.FAILED
                        }
                    },
                    onFailure = { error ->
                        if (error is StaleAccountException) {
                            WatchDisableOutcome.REJECTED_STALE
                        } else {
                            WatchDisableOutcome.FAILED
                        }
                    },
                )
            }
        } catch (_: TimeoutCancellationException) {
            WatchDisableOutcome.UNCONFIRMED
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            WatchDisableOutcome.FAILED
        }

        when (outcome) {
            WatchDisableOutcome.DISABLED,
            WatchDisableOutcome.REJECTED_STALE,
            -> {
                watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
                    alertNotifier.cancelAlert(maskId = maskId, accountOwner = accountOwner)
                }
            }
            WatchDisableOutcome.FAILED,
            WatchDisableOutcome.UNCONFIRMED,
            -> {
                val lockedNow = runSuspendCatching { appLockSetting.appLockEnabled.first() }
                    .getOrDefault(true)
                watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
                    if (lockedNow) {
                        alertNotifier.showDisableRequiresUnlock(
                            maskId = maskId,
                            accountOwner = accountOwner,
                        )
                    } else {
                        alertNotifier.showDisableFailure(
                            maskId = maskId,
                            accountOwner = accountOwner,
                            unconfirmed = outcome == WatchDisableOutcome.UNCONFIRMED,
                        )
                    }
                }
            }
            WatchDisableOutcome.REQUIRES_UNLOCK -> Unit
        }

        return outcome
    }

    internal companion object {
        const val DEFAULT_DISABLE_TIMEOUT_MS = 8_000L
    }
}
