package com.fastmask.quickmask

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.core.ErrorMessages
import com.fastmask.core.runSuspendCatching
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.core.IoDispatcher
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.SessionRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

sealed interface AppHandOffTarget {
    val nonce: String?

    data object OpenApp : AppHandOffTarget {
        override val nonce: String? = null
    }

    data class CreateMask(override val nonce: String) : AppHandOffTarget

    data class OpenSignIn(override val nonce: String) : AppHandOffTarget
}

fun interface AppHandOff {
    fun open(target: AppHandOffTarget): Boolean
}

enum class QuickMaskTileState {
    IDLE,
    CREATING,
    COPIED,
    CREATED,
}

sealed interface QuickMaskPostUnlockState {
    data object Idle : QuickMaskPostUnlockState
    data object Creating : QuickMaskPostUnlockState
    data class Created(
        val id: String,
        val email: String,
        val deliveryId: Long,
        val accountGeneration: Long = 0L,
        val copied: Boolean = false,
    ) : QuickMaskPostUnlockState
    data class Failed(
        @param:StringRes val messageRes: Int,
        val deliveryId: Long,
        val accountGeneration: Long? = null,
    ) : QuickMaskPostUnlockState
}

@Singleton
class QuickMaskRunner internal constructor(
    private val context: Context,
    private val quickMaskCreator: QuickMaskCreator,
    private val notifier: QuickMaskNotifier,
    private val dispatcher: CoroutineDispatcher,
    private val nonceStore: QuickMaskNonceStore = QuickMaskHandoffNonces,
    private val notificationPromptSetting: NotificationPromptSetting? = null,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    private val sessionRepository: SessionRepository? = null,
    private val appLockSetting: AppLockSetting? = null,
    internal val processNonce: String = QuickMaskProcessSession.nonce,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        quickMaskCreator: QuickMaskCreator,
        notifier: QuickMaskNotifier,
        @IoDispatcher dispatcher: CoroutineDispatcher,
        nonceStore: QuickMaskNonceStore,
        notificationPromptSetting: NotificationPromptSetting,
        sessionRepository: SessionRepository,
        appLockSetting: AppLockSetting,
    ) : this(
        context = context,
        quickMaskCreator = quickMaskCreator,
        notifier = notifier,
        dispatcher = dispatcher,
        nonceStore = nonceStore,
        notificationPromptSetting = notificationPromptSetting,
        sdkInt = Build.VERSION.SDK_INT,
        sessionRepository = sessionRepository,
        appLockSetting = appLockSetting,
        processNonce = QuickMaskProcessSession.nonce,
    )

    /**
     * A throwable escaping these coroutines would take the PROCESS down. Realistic
     * sources are the hand-off to the app (`startActivityAndCollapse` throws once
     * the tile has left its click window; a background activity launch can be
     * refused) and storage errors thrown before `create()`'s own runCatching.
     */
    private val crashGuard = CoroutineExceptionHandler { _, throwable ->
        if (BuildConfig.DEBUG) Log.w(TAG, "quick mask work failed", throwable)
        notifyFailure(throwable)
    }

    // The shade can tear down TileService as soon as it collapses; this scope
    // belongs to the singleton runner so create/undo work survives that.
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + dispatcher + crashGuard)

    // Prevents duplicate mask creation from impatient taps while a request is in
    // flight. Post-unlock resumes that arrive while a launch or handoff is still
    // winding down are queued behind it so the handoff is never dropped.
    private val createLock = Any()
    private var createInFlight = false
    private var queuedAuthenticatedCreate = false

    private val _isCreating = MutableStateFlow(false)
    val isCreating: StateFlow<Boolean> = _isCreating.asStateFlow()

    private val _tileState = MutableStateFlow(QuickMaskTileState.IDLE)
    val tileState: StateFlow<QuickMaskTileState> = _tileState.asStateFlow()
    private var tileFeedbackResetJob: Job? = null

    private val nextPostUnlockDeliveryId = AtomicLong(0)
    private val _postUnlockState = MutableStateFlow<QuickMaskPostUnlockState>(QuickMaskPostUnlockState.Idle)
    val postUnlockState: StateFlow<QuickMaskPostUnlockState> = _postUnlockState.asStateFlow()

    /**
     * Returns [state] only if it belongs to the active [Session.ACCOUNT] at
     * [accountGeneration] (and still matches the live [sessionRepository] snapshot
     * when wired); otherwise returns [QuickMaskPostUnlockState.Idle] so an already
     * published Account A state can never be rendered or replayed in Account B,
     * demo mode, or signed-out UI.
     */
    fun visiblePostUnlockState(
        state: QuickMaskPostUnlockState = _postUnlockState.value,
        session: Session,
        accountGeneration: Long,
    ): QuickMaskPostUnlockState =
        if (isPostUnlockStateValidFor(state, session, accountGeneration)) {
            state
        } else {
            QuickMaskPostUnlockState.Idle
        }

    /**
     * Clears [state] from [postUnlockState] if it no longer belongs to the active
     * [session] / [accountGeneration], preventing stale published states from
     * lingering in memory or replaying on later recompositions.
     */
    fun discardStalePostUnlockState(
        state: QuickMaskPostUnlockState = _postUnlockState.value,
        session: Session,
        accountGeneration: Long,
    ): Boolean {
        if (state == QuickMaskPostUnlockState.Idle || state == QuickMaskPostUnlockState.Creating) {
            return false
        }
        if (isPostUnlockStateValidFor(state, session, accountGeneration)) {
            return false
        }
        return _postUnlockState.compareAndSet(state, QuickMaskPostUnlockState.Idle)
    }

    /**
     * Atomically consumes [state] (resetting [postUnlockState] to [QuickMaskPostUnlockState.Idle])
     * and returns `true` only when [state] was still active AND still belongs to the
     * currently active account generation. Stale states are still cleared to `Idle`
     * (so they cannot replay) while returning `false` so callers do not surface them.
     */
    fun consumePostUnlockState(state: QuickMaskPostUnlockState): Boolean {
        if (state == QuickMaskPostUnlockState.Idle || state == QuickMaskPostUnlockState.Creating) {
            return false
        }
        if (!_postUnlockState.compareAndSet(state, QuickMaskPostUnlockState.Idle)) {
            return false
        }
        val repo = sessionRepository ?: return true
        return isPostUnlockStateValidFor(
            state = state,
            session = repo.session.value,
            accountGeneration = repo.accountGeneration,
        )
    }

    private fun isPostUnlockStateValidFor(
        state: QuickMaskPostUnlockState,
        session: Session,
        accountGeneration: Long,
    ): Boolean {
        val liveSession = sessionRepository?.session?.value ?: session
        val liveGeneration = sessionRepository?.accountGeneration ?: accountGeneration
        return when (state) {
            QuickMaskPostUnlockState.Idle -> true
            QuickMaskPostUnlockState.Creating ->
                session == Session.ACCOUNT && liveSession == Session.ACCOUNT
            is QuickMaskPostUnlockState.Created ->
                session == Session.ACCOUNT &&
                    liveSession == Session.ACCOUNT &&
                    state.accountGeneration == accountGeneration &&
                    state.accountGeneration == liveGeneration
            is QuickMaskPostUnlockState.Failed ->
                session == Session.ACCOUNT &&
                    liveSession == Session.ACCOUNT &&
                    (state.accountGeneration == null ||
                        (state.accountGeneration == accountGeneration &&
                            state.accountGeneration == liveGeneration))
        }
    }

    /**
     * Ids whose undo has already been accepted. The notification's Undo button
     * stays on screen for tens of milliseconds after the first tap, so two
     * broadcasts would run `destroy` twice for one id; the second comes back
     * `notFound`, is reported as a failure and overwrites the truthful "Undone".
     */
    private data class UndoneKey(
        val id: String,
        val accountGeneration: Long?,
    )

    private val undoneLock = Any()
    private val undoneIds = LinkedHashMap<UndoneKey, Unit>(64)

    private fun latchUndoneLocked(key: UndoneKey): Boolean {
        if (undoneIds.containsKey(key)) return false
        undoneIds[key] = Unit
        if (undoneIds.size > UNDONE_LATCH_LIMIT) {
            val eldest = undoneIds.keys.iterator()
            eldest.next()
            eldest.remove()
        }
        return true
    }

    private fun unlatchUndone(key: UndoneKey) {
        synchronized(undoneLock) { undoneIds.remove(key) }
    }

    private fun cancelIfUndone(id: String, key: UndoneKey): Boolean = synchronized(undoneLock) {
        if (!undoneIds.containsKey(key)) return false
        notifier.cancelCreated(id)
        true
    }

    private inline fun publishCreatedIfNotUndone(id: String, key: UndoneKey, publish: () -> Unit) {
        synchronized(undoneLock) {
            if (undoneIds.containsKey(key)) {
                notifier.cancelCreated(id)
            } else {
                publish()
            }
        }
    }

    fun createFromTile(handOff: AppHandOff) {
        launchCreate(
            handOff = handOff,
            toastFallbackOnProgress = false,
            emitTileFeedback = true,
        )
    }

    fun createFromShortcut() {
        launchCreate(
            handOff = shortcutHandOff(),
            toastFallbackOnProgress = true,
            emitTileFeedback = false,
        )
    }

    /** Dismisses the failure notification and re-runs Quick Mask creation. */
    fun retry() {
        notifier.cancelFailure()
        launchCreate(
            handOff = shortcutHandOff(),
            toastFallbackOnProgress = false,
            emitTileFeedback = false,
        )
    }

    private fun shortcutHandOff(): AppHandOff = AppHandOff { target ->
        val intent = when (target) {
            AppHandOffTarget.OpenApp -> createAppLaunchIntent(context)
            is AppHandOffTarget.CreateMask -> createPendingQuickMaskLaunchIntent(context, target.nonce)
            is AppHandOffTarget.OpenSignIn -> createOpenSignInLaunchIntent(context, target.nonce)
        }
        openExternalIntent(context, intent)
    }

    /**
     * Validates and consumes a one-time in-process handoff [nonce] after
     * [com.fastmask.ui.lock.AppLockGate] unlocks, then runs authenticated Quick Mask
     * creation (or queues it behind the currently in-flight operation if the runner
     * is busy). Returns `true` when the nonce was valid and creation was dispatched
     * or queued.
     */
    fun resumeAfterUnlock(nonce: String): Boolean {
        val startNow = synchronized(createLock) {
            if (createInFlight) {
                if (queuedAuthenticatedCreate) return false
                if (!nonceStore.consume(nonce)) return false
                queuedAuthenticatedCreate = true
                false
            } else {
                if (!nonceStore.consume(nonce)) return false
                createInFlight = true
                true
            }
        }
        if (startNow) {
            tileFeedbackResetJob?.cancel()
            tileFeedbackResetJob = null
            _isCreating.value = true
            _tileState.value = QuickMaskTileState.CREATING
        }
        _postUnlockState.value = QuickMaskPostUnlockState.Creating
        if (startNow) {
            launchAuthenticatedCreate()
        }
        return true
    }

    private fun launchCreate(
        handOff: AppHandOff,
        toastFallbackOnProgress: Boolean,
        emitTileFeedback: Boolean,
    ) {
        synchronized(createLock) {
            if (createInFlight) return
            createInFlight = true
        }
        tileFeedbackResetJob?.cancel()
        tileFeedbackResetJob = null
        _isCreating.value = true
        _tileState.value = QuickMaskTileState.CREATING
        notifier.showCreating(fallbackToToast = toastFallbackOnProgress)
        scope.launch {
            var progressCleared = false
            var settledTileState = QuickMaskTileState.IDLE
            fun clearProgress() {
                if (!progressCleared) {
                    progressCleared = true
                    notifier.cancelCreating()
                }
            }
            try {
                // Swallowing cancellation could post a stale failure after Android
                // has cancelled the work.
                val result = try {
                    quickMaskCreator.create()
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    QuickMaskResult.Failed(cause = throwable, accountGeneration = null)
                }

                clearProgress()
                when (result) {
                    is QuickMaskResult.Created -> {
                        val delivery = deliverCreated(result)
                        if (delivery.delivered && emitTileFeedback && !delivery.posted && sdkInt >= Build.VERSION_CODES.Q) {
                            settledTileState = if (delivery.copied) {
                                QuickMaskTileState.COPIED
                            } else {
                                QuickMaskTileState.CREATED
                            }
                        }
                    }
                    // Nothing was created on any of these. Signed-out uses a plain app
                    // launch; DemoMode carries a one-time nonce to open modal sign-in;
                    // LockRequired carries a one-time nonce so MainActivity can resume
                    // Quick Mask creation immediately after biometric unlock.
                    QuickMaskResult.NotSignedIn -> handOffToApp(handOff, AppHandOffTarget.OpenApp)
                    QuickMaskResult.DemoMode -> {
                        val nonce = nonceStore.issue()
                        handOffToApp(handOff, AppHandOffTarget.OpenSignIn(nonce))
                    }
                    QuickMaskResult.LockRequired -> {
                        val nonce = nonceStore.issue()
                        handOffToApp(handOff, AppHandOffTarget.CreateMask(nonce))
                    }
                    is QuickMaskResult.Failed -> {
                        if (result.cause !is StaleAccountException) {
                            runIfCurrentAccount(result.accountGeneration) {
                                notifyFailure(result.cause)
                            }
                        }
                    }
                }
            } finally {
                clearProgress()
                if (finishCreateStep(settledTileState = settledTileState)) {
                    launchAuthenticatedCreate()
                }
            }
        }
    }

    private fun launchAuthenticatedCreate() {
        scope.launch {
            var settled = false
            try {
                val result = runSuspendCatching { quickMaskCreator.createAfterUnlock() }
                    .getOrElse { throwable -> QuickMaskResult.Failed(cause = throwable, accountGeneration = null) }

                when (result) {
                    is QuickMaskResult.Created -> {
                        if (!deliverCreated(result, publishPostUnlockState = true).delivered) {
                            _postUnlockState.compareAndSet(
                                QuickMaskPostUnlockState.Creating,
                                QuickMaskPostUnlockState.Idle,
                            )
                        }
                        settled = true
                    }
                    QuickMaskResult.NotSignedIn,
                    QuickMaskResult.DemoMode,
                    QuickMaskResult.LockRequired -> {
                        _postUnlockState.compareAndSet(
                            QuickMaskPostUnlockState.Creating,
                            QuickMaskPostUnlockState.Idle,
                        )
                        settled = true
                    }
                    is QuickMaskResult.Failed -> {
                        if (result.cause is StaleAccountException) {
                            _postUnlockState.compareAndSet(
                                QuickMaskPostUnlockState.Creating,
                                QuickMaskPostUnlockState.Idle,
                            )
                        } else {
                            val published = runIfCurrentAccount(result.accountGeneration) {
                                val messageRes = notifyFailure(result.cause)
                                _postUnlockState.value = QuickMaskPostUnlockState.Failed(
                                    messageRes = messageRes,
                                    deliveryId = nextPostUnlockDeliveryId.incrementAndGet(),
                                    accountGeneration = result.accountGeneration,
                                )
                            }
                            if (!published) {
                                _postUnlockState.compareAndSet(
                                    QuickMaskPostUnlockState.Creating,
                                    QuickMaskPostUnlockState.Idle,
                                )
                            }
                        }
                        settled = true
                    }
                }
            } finally {
                val runQueued = finishCreateStep(resetPostUnlockIfUnsettled = !settled)
                if (runQueued) {
                    launchAuthenticatedCreate()
                }
            }
        }
    }

    private fun finishCreateStep(
        resetPostUnlockIfUnsettled: Boolean = false,
        settledTileState: QuickMaskTileState = QuickMaskTileState.IDLE,
    ): Boolean {
        val runQueued = synchronized(createLock) {
            if (queuedAuthenticatedCreate) {
                queuedAuthenticatedCreate = false
                true
            } else {
                createInFlight = false
                false
            }
        }
        if (!runQueued) {
            _isCreating.value = false
            if (settledTileState != QuickMaskTileState.IDLE) {
                _tileState.value = settledTileState
                tileFeedbackResetJob?.cancel()
                tileFeedbackResetJob = scope.launch {
                    delay(TILE_CONFIRMATION_DURATION_MS)
                    _tileState.compareAndSet(settledTileState, QuickMaskTileState.IDLE)
                }
            } else {
                tileFeedbackResetJob?.cancel()
                tileFeedbackResetJob = null
                _tileState.value = QuickMaskTileState.IDLE
            }
        }
        if (resetPostUnlockIfUnsettled && !runQueued) {
            _postUnlockState.compareAndSet(
                QuickMaskPostUnlockState.Creating,
                QuickMaskPostUnlockState.Idle,
            )
        }
        return runQueued
    }

    private data class DeliveryOutcome(
        val delivered: Boolean,
        val posted: Boolean,
        val copied: Boolean,
    )

    private suspend fun deliverCreated(
        result: QuickMaskResult.Created,
        publishPostUnlockState: Boolean = false,
    ): DeliveryOutcome {
        val allowBackgroundActions = !isAppLockEnabledFailClosed()
        var posted = false
        var copied = false
        val delivered = runIfCurrentAccount(result.accountGeneration) {
            // Run clipboard access on Main and guard it: some OEM
            // ClipboardManager implementations construct a Handler on
            // the calling thread's Looper, and a clipboard failure
            // after the mask is already live on Fastmail must never
            // suppress showCreated() (with its Undo button) or report
            // a false creation error.
            copied = withContext(Dispatchers.Main) {
                copyToClipboard(context, result.email)
            }
            posted = notifier.showCreated(
                id = result.id,
                copied = copied,
                accountGeneration = result.accountGeneration,
                allowBackgroundActions = allowBackgroundActions,
            )
            if (publishPostUnlockState) {
                _postUnlockState.value = QuickMaskPostUnlockState.Created(
                    id = result.id,
                    email = result.email,
                    deliveryId = nextPostUnlockDeliveryId.incrementAndGet(),
                    accountGeneration = result.accountGeneration,
                    copied = copied,
                )
            }
        }
        if (!delivered) {
            return DeliveryOutcome(delivered = false, posted = false, copied = false)
        }
        if (!posted && sdkInt >= QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK) {
            notificationPromptSetting?.let { setting ->
                runSuspendCatching { setting.setQuickMaskUsed(true) }
            }
        }
        return DeliveryOutcome(delivered = true, posted = posted, copied = copied)
    }

    /**
     * The returned [Job] completes once the delete has been attempted; the receiver
     * finishes its `BroadcastReceiver.goAsync` result from it, so the process keeps
     * a live component and the delete is not racing the low-memory killer.
     */
    fun undo(
        id: String,
        expectedGeneration: Long? = null,
        expectedProcessNonce: String? = null,
    ): Job {
        if (expectedProcessNonce != null && expectedProcessNonce != processNonce) {
            return Job().apply { complete() }
        }
        val key = UndoneKey(id = id, accountGeneration = expectedGeneration)
        if (expectedGeneration == null) {
            val newlyLatched = synchronized(undoneLock) {
                // Dismiss FIRST and atomically with the latch so a concurrent label
                // publication on the IO dispatcher can never resurrect the notification.
                notifier.cancelCreated(id)
                latchUndoneLocked(key)
            }
            if (!newlyLatched) {
                return Job().apply { complete() }
            }
            return scope.launch {
                executeUndo(id = id, key = key, expectedGeneration = null)
            }
        }
        return scope.launch {
            var newlyLatched = false
            val isCurrent = runIfCurrentAccount(expectedGeneration) {
                newlyLatched = synchronized(undoneLock) {
                    notifier.cancelCreated(id)
                    latchUndoneLocked(key)
                }
            }
            if (!isCurrent) {
                if (expectedProcessNonce != null) {
                    notifier.cancelCreatedIfOwned(id, expectedGeneration, expectedProcessNonce)
                }
                return@launch
            }
            if (!newlyLatched) {
                return@launch
            }
            executeUndo(id = id, key = key, expectedGeneration = expectedGeneration)
        }
    }

    private suspend fun executeUndo(
        id: String,
        key: UndoneKey,
        expectedGeneration: Long?,
    ) {
        val outcome = try {
            withTimeout(QuickMaskUndoReceiver.UNDO_TIMEOUT_MS) {
                if (quickMaskCreator.undo(id, expectedGeneration)) UndoOutcome.DONE else UndoOutcome.FAILED
            }
        } catch (_: TimeoutCancellationException) {
            // The request may still have reached the server.
            UndoOutcome.UNCONFIRMED
        } catch (cancellation: CancellationException) {
            unlatchUndone(key)
            throw cancellation
        } catch (throwable: Throwable) {
            if (BuildConfig.DEBUG) Log.w(TAG, "undo failed", throwable)
            UndoOutcome.FAILED
        }
        if (outcome != UndoOutcome.DONE) unlatchUndone(key)
        runIfCurrentAccount(expectedGeneration) {
            notifier.showUndoResult(outcome)
        }
    }

    /**
     * The returned [Job] completes once the inline label update (or blank-input
     * notification restore) has finished; [QuickMaskLabelReceiver] finishes its
     * `BroadcastReceiver.goAsync` result from it.
     */
    fun label(
        id: String,
        rawInput: CharSequence?,
        copied: Boolean,
        expectedGeneration: Long? = null,
        expectedProcessNonce: String? = null,
    ): Job {
        if (expectedProcessNonce != null && expectedProcessNonce != processNonce) {
            return Job().apply { complete() }
        }
        val key = UndoneKey(id = id, accountGeneration = expectedGeneration)
        if (expectedGeneration == null && cancelIfUndone(id, key)) {
            return Job().apply { complete() }
        }
        return scope.launch {
            if (!isCurrentAccount(expectedGeneration)) {
                if (expectedGeneration != null && expectedProcessNonce != null) {
                    notifier.cancelCreatedIfOwned(id, expectedGeneration, expectedProcessNonce)
                }
                return@launch
            }
            if (expectedGeneration != null) {
                var alreadyUndone = false
                val stillCurrent = runIfCurrentAccount(expectedGeneration) {
                    alreadyUndone = cancelIfUndone(id, key)
                }
                if (!stillCurrent) {
                    if (expectedProcessNonce != null) {
                        notifier.cancelCreatedIfOwned(id, expectedGeneration, expectedProcessNonce)
                    }
                    return@launch
                }
                if (alreadyUndone) {
                    return@launch
                }
            }
            val parsed = QuickMaskLabelParser.parse(rawInput)
            if (parsed == null) {
                val allowBackgroundActions = !isAppLockEnabledFailClosed()
                val published = runIfCurrentAccount(expectedGeneration) {
                    publishCreatedIfNotUndone(id, key) {
                        notifier.showCreated(
                            id = id,
                            copied = copied,
                            accountGeneration = expectedGeneration ?: 0L,
                            allowBackgroundActions = allowBackgroundActions,
                        )
                    }
                }
                if (!published && expectedGeneration != null && expectedProcessNonce != null) {
                    notifier.cancelCreatedIfOwned(id, expectedGeneration, expectedProcessNonce)
                }
                return@launch
            }
            if (expectedGeneration == null && cancelIfUndone(id, key)) {
                return@launch
            }
            val outcome = try {
                withTimeout(QuickMaskLabelReceiver.LABEL_TIMEOUT_MS) {
                    if (quickMaskCreator.label(id, parsed.forDomain, parsed.description, expectedGeneration)) {
                        LabelOutcome.SAVED
                    } else {
                        LabelOutcome.FAILED
                    }
                }
            } catch (_: TimeoutCancellationException) {
                LabelOutcome.UNCONFIRMED
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                if (BuildConfig.DEBUG) Log.w(TAG, "label failed", throwable)
                LabelOutcome.FAILED
            }
            val allowBackgroundActions = !isAppLockEnabledFailClosed()
            val published = runIfCurrentAccount(expectedGeneration) {
                publishCreatedIfNotUndone(id, key) {
                    notifier.showLabelResult(
                        id = id,
                        outcome = outcome,
                        copied = copied,
                        accountGeneration = expectedGeneration ?: 0L,
                        allowBackgroundActions = allowBackgroundActions,
                    )
                }
            }
            if (!published && expectedGeneration != null && expectedProcessNonce != null) {
                notifier.cancelCreatedIfOwned(id, expectedGeneration, expectedProcessNonce)
            }
        }
    }

    private suspend fun isAppLockEnabledFailClosed(): Boolean =
        appLockSetting?.let { setting ->
            runSuspendCatching { setting.isAppLockEnabled() }.getOrDefault(true)
        } ?: false

    private suspend fun isCurrentAccount(expectedGeneration: Long?): Boolean {
        if (expectedGeneration == null) return true
        val repo = sessionRepository ?: return true
        val snapshot = runSuspendCatching { repo.currentSnapshot() }.getOrNull() ?: return false
        return snapshot.session == Session.ACCOUNT && snapshot.accountGeneration == expectedGeneration
    }

    private suspend fun runIfCurrentAccount(
        expectedGeneration: Long?,
        action: suspend () -> Unit,
    ): Boolean {
        val repo = sessionRepository
        if (expectedGeneration == null || repo == null) {
            action()
            return true
        }
        return runSuspendCatching {
            repo.runIfCurrentAccount(expectedGeneration, action)
        }.getOrDefault(false)
    }

    private suspend fun handOffToApp(handOff: AppHandOff, target: AppHandOffTarget) {
        withContext(Dispatchers.Main) {
            val opened = runCatching { handOff.open(target) }.getOrElse { throwable ->
                if (BuildConfig.DEBUG) Log.w(TAG, "could not open the app", throwable)
                false
            }
            if (!opened) {
                nonceStore.consume(target.nonce)
                notifier.showFailure(messageRes = R.string.error_generic)
            }
        }
    }

    private fun classifyFailureRecovery(throwable: Throwable?): FailureRecovery = when {
        throwable is AuthRejectedException -> FailureRecovery.SIGN_IN
        ErrorMessages.isRetryable(throwable) -> FailureRecovery.RETRY
        else -> FailureRecovery.OPEN_APP
    }

    private fun notifyFailure(throwable: Throwable?): Int {
        // A timed-out create may still have landed on Fastmail: a plain Retry could make a second mask.
        val unconfirmed = throwable is InterruptedIOException
        val messageRes = if (unconfirmed) {
            R.string.quick_mask_create_unconfirmed
        } else {
            ErrorMessages.messageRes(throwable, R.string.error_create_mask)
        }
        val recovery = if (unconfirmed) FailureRecovery.OPEN_APP else classifyFailureRecovery(throwable)
        notifier.showFailure(messageRes, recovery)
        return messageRes
    }

    internal companion object {
        const val TAG = "QuickMask"

        const val UNDONE_LATCH_LIMIT = 256

        const val TILE_CONFIRMATION_DURATION_MS = 2_500L
    }
}
