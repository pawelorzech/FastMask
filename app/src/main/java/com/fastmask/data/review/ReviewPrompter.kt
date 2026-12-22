package com.fastmask.data.review

import android.app.Activity
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.review.ReviewPromptPolicy
import com.fastmask.domain.review.ReviewTrigger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Counts created masks, applies [ReviewPromptPolicy] and raises [due]. The Activity owns the
 * actual launch (it knows about the lock screen and dialogs) and calls [launch] when it is
 * safe. Nothing here throws: a broken DataStore must not break creating a mask.
 */
@Singleton
class ReviewPrompter @Inject constructor(
    private val preferences: ReviewPreferences,
    private val sessionRepository: SessionRepository,
    private val launcher: ReviewLauncher,
) : ReviewTrigger {

    private val _due = MutableStateFlow(false)
    private val launching = AtomicBoolean(false)

    /** The pending card follows a Pro purchase; set with [due], read and cleared by [launch]. */
    private val purchaseDue = AtomicBoolean(false)

    /** True when a success moment has earned the prompt and it has not been shown yet. */
    val due: StateFlow<Boolean> = _due.asStateFlow()

    override suspend fun onMaskCreated() {
        runSuspendCatching {
            val session = sessionRepository.current()
            // Demo masks are not counted at all: they must not pre-arm the prompt for a real account.
            if (!session.isSignedIn || session.isDemo || preferences.alreadyAsked()) return@runSuspendCatching
            val created = preferences.recordMaskCreated()
            if (ReviewPromptPolicy.shouldPrompt(created, alreadyAsked = false, isDemo = false)) {
                _due.value = true
            }
        }
    }

    /**
     * Re-evaluates persisted eligibility on foreground resume so masks created outside the main
     * app (widget, tile, shortcut) still earn the prompt after process death.
     */
    suspend fun hydrate() {
        runSuspendCatching {
            val session = sessionRepository.current()
            if (!session.isSignedIn || session.isDemo) {
                _due.value = false
                return@runSuspendCatching
            }
            if (launching.get()) return@runSuspendCatching
            val alreadyAsked = preferences.alreadyAsked()
            val created = preferences.createdMasks()
            if (ReviewPromptPolicy.shouldPrompt(created, alreadyAsked = alreadyAsked, isDemo = false)) {
                _due.value = true
            }
        }
    }

    override suspend fun onProPurchased() {
        runSuspendCatching {
            if (preferences.purchaseAsked()) return@runSuspendCatching
            if (ReviewPromptPolicy.shouldPromptAfterPurchase(alreadyAsked = false, isDemo = sessionRepository.current().isDemo)) {
                purchaseDue.set(true)
                _due.value = true
            }
        }
    }

    /**
     * Runs [onReady] each time the card becomes due while [blocked] is false. `collect`, never
     * `collectLatest`: [launch] lowers [due] itself, which would cancel the launch it is part of.
     */
    suspend fun whenReady(blocked: Flow<Boolean>, onReady: suspend () -> Unit) {
        combine(due, blocked) { due, isBlocked -> due && !isBlocked }
            .distinctUntilChanged()
            .collect { ready -> if (ready) onReady() }
    }

    /**
     * Shows the card and latches "asked" only if Play really showed it, so a device without
     * Play stays eligible for the day it gets one.
     */
    suspend fun launch(activity: Activity) {
        // One card at a time: a second launch while Play is still showing the first would
        // double-ask, and onMaskCreated() may re-arm `due` meanwhile.
        if (!launching.compareAndSet(false, true)) return
        try {
            _due.value = false
            val afterPurchase = purchaseDue.getAndSet(false)
            if (launcher.launch(activity)) {
                // Not cancellable: the card was shown, so losing the latch to a lifecycle
                // cancellation here would ask again.
                // A card shown after a purchase also counts as the mask-count ask: no second card on its heels.
                withContext(NonCancellable) {
                    runSuspendCatching {
                        if (afterPurchase) preferences.markPurchaseAsked()
                        preferences.markAsked()
                    }
                }
                // A mask created while the card was up re-armed `due`; it was asked now.
                _due.value = false
            }
        } finally {
            launching.set(false)
        }
    }
}
