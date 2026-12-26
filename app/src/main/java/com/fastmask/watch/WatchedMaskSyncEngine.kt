package com.fastmask.watch

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.diagnostics.LocalErrorLogger
import com.fastmask.domain.diagnostics.LocalErrorLoggingSuppression
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.diagnostics.NoOpLocalErrorLogger
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

enum class WatchSyncOutcome {
    SUCCESS,
    RETRY,
    FAILURE,
}

@Singleton
class WatchedMaskSyncEngine @Inject constructor(
    private val sessionRepository: SessionRepository,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val appLockSetting: AppLockSetting,
    private val syncScheduler: WatchedMaskSyncScheduler,
    private val alertNotifier: WatchedMaskAlertNotifier,
    private val localErrorLogger: LocalErrorLogger = NoOpLocalErrorLogger,
) {
    private val runMutex = Mutex()

    suspend fun run(): WatchSyncOutcome = runMutex.withLock {
        if (sessionRepository.current() != Session.ACCOUNT) {
            val generation = sessionRepository.accountGeneration
            sessionRepository.runIfNotAccount(generation) {
                syncScheduler.cancel()
            }
            return@withLock WatchSyncOutcome.SUCCESS
        }

        val snapshot = watchedMasksRepository.currentAccountSnapshot()
            ?: return@withLock WatchSyncOutcome.SUCCESS

        if (snapshot.watermarks.isEmpty()) {
            watchedMasksRepository.runIfCurrentAccountEmpty(snapshot.owner, snapshot.generation) {
                syncScheduler.cancel()
            }
            return@withLock WatchSyncOutcome.SUCCESS
        }

        val fetchResult = withContext(LocalErrorLoggingSuppression()) {
            maskedEmailRepository.getMaskedEmails()
        }

        // Refuse stale results if the account switched or signed out while fetching.
        if (!watchedMasksRepository.isCurrentAccount(snapshot.owner, snapshot.generation)) {
            return@withLock WatchSyncOutcome.SUCCESS
        }

        val masks = fetchResult.getOrElse { error ->
            localErrorLogger.record(
                subsystem = LocalErrorSubsystem.WATCH,
                source = "Background watch check",
                throwable = error,
            )
            return@withLock when (error) {
                is AuthRejectedException -> WatchSyncOutcome.FAILURE
                is RateLimitedException -> WatchSyncOutcome.RETRY
                else -> WatchSyncOutcome.RETRY
            }
        }

        val validNonArchivedIds = HashSet<String>(masks.size)
        val masksById = HashMap<String, MaskedEmail>(masks.size)
        for (mask in masks) {
            masksById[mask.id] = mask
            if (mask.state != EmailState.DELETED) {
                validNonArchivedIds.add(mask.id)
            }
        }

        val proposedWatermarks = LinkedHashMap<String, Long>()
        val candidateMasks = HashMap<String, MaskedEmail>()

        for ((maskId, lastSeenEpochMs) in snapshot.watermarks) {
            val mask = masksById[maskId] ?: continue
            if (mask.state == EmailState.DELETED) continue
            val latestEpochMs = mask.lastMessageAt?.toEpochMilli() ?: continue
            if (latestEpochMs > lastSeenEpochMs) {
                proposedWatermarks[maskId] = latestEpochMs
                candidateMasks[maskId] = mask
            }
        }

        // Fail closed: if reading App Lock preference fails, treat it as enabled.
        val appLockEnabled = if (proposedWatermarks.isNotEmpty()) {
            runSuspendCatching { appLockSetting.appLockEnabled.first() }
                .getOrDefault(true)
        } else {
            true
        }

        if (!watchedMasksRepository.isCurrentAccount(snapshot.owner, snapshot.generation)) {
            return@withLock WatchSyncOutcome.SUCCESS
        }

        // Atomically verify account ownership/generation and current watch membership,
        // deliver alerts only for still-watched masks whose watermark advances, commit
        // watermarks only for successful deliveries, and prune archived/destroyed masks.
        watchedMasksRepository.updateWatermarksAndPruneForAccount(
            expectedOwner = snapshot.owner,
            expectedGeneration = snapshot.generation,
            updatedWatermarks = proposedWatermarks,
            validIds = validNonArchivedIds,
            onClaim = { maskId ->
                val mask = candidateMasks[maskId] ?: return@updateWatermarksAndPruneForAccount false
                alertNotifier.showActivityAlert(
                    mask = mask,
                    appLockEnabled = appLockEnabled,
                    accountOwner = snapshot.owner,
                )
            },
        )

        WatchSyncOutcome.SUCCESS
    }
}
