package com.fastmask.watch

import com.fastmask.core.runSuspendCatching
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
) {
    suspend fun run(): WatchSyncOutcome {
        if (sessionRepository.current() != Session.ACCOUNT) {
            val generation = sessionRepository.accountGeneration
            sessionRepository.runIfNotAccount(generation) {
                syncScheduler.cancel()
            }
            return WatchSyncOutcome.SUCCESS
        }

        val snapshot = watchedMasksRepository.currentAccountSnapshot()
            ?: return WatchSyncOutcome.SUCCESS

        if (snapshot.watermarks.isEmpty()) {
            watchedMasksRepository.runIfCurrentAccountEmpty(snapshot.owner, snapshot.generation) {
                syncScheduler.cancel()
            }
            return WatchSyncOutcome.SUCCESS
        }

        val fetchResult = maskedEmailRepository.getMaskedEmails()

        // Refuse stale results if the account switched or signed out while fetching.
        if (!watchedMasksRepository.isCurrentAccount(snapshot.owner, snapshot.generation)) {
            return WatchSyncOutcome.SUCCESS
        }

        val masks = fetchResult.getOrElse { error ->
            return when (error) {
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

        val updatedWatermarks = LinkedHashMap<String, Long>()
        val alertsToPost = mutableListOf<MaskedEmail>()

        for ((maskId, lastSeenEpochMs) in snapshot.watermarks) {
            val mask = masksById[maskId] ?: continue
            if (mask.state == EmailState.DELETED) continue
            val latestEpochMs = mask.lastMessageAt?.toEpochMilli() ?: continue
            if (latestEpochMs > lastSeenEpochMs) {
                updatedWatermarks[maskId] = latestEpochMs
                alertsToPost.add(mask)
            }
        }

        // Atomically verify account ownership/generation, advance watermarks, claim alerts,
        // and prune archived/destroyed masks BEFORE posting any notifications.
        val claimResult = watchedMasksRepository.updateWatermarksAndPruneForAccount(
            expectedOwner = snapshot.owner,
            expectedGeneration = snapshot.generation,
            updatedWatermarks = updatedWatermarks,
            validIds = validNonArchivedIds,
        )
        if (!claimResult.applied || claimResult.claimedIds.isEmpty()) {
            return WatchSyncOutcome.SUCCESS
        }

        // Fail closed: if reading App Lock preference fails, treat it as enabled.
        val appLockEnabled = runSuspendCatching { appLockSetting.appLockEnabled.first() }
            .getOrDefault(true)

        if (!watchedMasksRepository.isCurrentAccount(snapshot.owner, snapshot.generation)) {
            return WatchSyncOutcome.SUCCESS
        }

        for (mask in alertsToPost) {
            if (mask.id !in claimResult.claimedIds) continue
            watchedMasksRepository.runIfCurrentAccount(snapshot.owner, snapshot.generation) {
                alertNotifier.showActivityAlert(
                    mask = mask,
                    appLockEnabled = appLockEnabled,
                    accountOwner = snapshot.owner,
                )
            } ?: return WatchSyncOutcome.SUCCESS
        }

        return WatchSyncOutcome.SUCCESS
    }
}
