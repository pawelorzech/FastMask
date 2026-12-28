package com.fastmask.ui.list

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.quickmask.QuickMaskProcessSession
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Serializable
import java.util.UUID

internal val LocalAccountSessionProcessNonce = staticCompositionLocalOf {
    QuickMaskProcessSession.nonce
}

@Stable
internal class ListSnackbarState(
    val highlightEmail: String?,
    val onRowCopy: (MaskedEmail) -> Boolean,
)

@Composable
internal fun rememberListSnackbarCoordinator(
    viewModel: MaskedEmailListViewModel,
    uiState: MaskedEmailListUiState,
    session: Session,
    accountGeneration: Long = viewModel.currentAccountGeneration(),
    accountOnboarding: AccountOnboardingState,
    snackbarHostState: SnackbarHostState,
    hygieneSnackbarHostState: SnackbarHostState,
    hygieneSheetVisible: Boolean,
    listState: LazyListState,
    pendingResult: ListResult?,
    onResultConsumed: (ListResult) -> Unit,
    quickMaskPostUnlockState: QuickMaskPostUnlockState,
    onQuickMaskPostUnlockStateConsumed: (QuickMaskPostUnlockState) -> Boolean,
    onNavigateToQuickAccess: () -> Unit,
    onRandomCreated: ((id: String, email: String) -> Unit)?,
    onMaskArchived: ((id: String) -> Unit)?,
    onMasksArchived: ((ids: Set<String>) -> Unit)?,
): ListSnackbarState {
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val copiedFormat = stringResource(R.string.list_copied_value)
    val archivedMessage = stringResource(R.string.list_archived_snackbar)
    val destroyedMessage = stringResource(R.string.list_destroyed_snackbar)
    val disabledMessage = stringResource(R.string.list_disabled_snackbar)
    val enabledMessage = stringResource(R.string.list_enabled_snackbar)
    val undoLabel = stringResource(R.string.list_undo)

    // Latch the id into local state BEFORE consuming: consuming writes null into
    // the SavedStateHandle, and a LaunchedEffect keyed on the consumed value would
    // be cancelled mid-showSnackbar, dismissing it after one frame.
    var pendingUndo by rememberSaveable { mutableStateOf<ListResult.Archived?>(null) }
    var handledUndo by rememberSaveable { mutableStateOf<ListResult.Archived?>(null) }
    var pendingStateUndo by rememberSaveable { mutableStateOf<PendingStateUndo?>(null) }
    var pendingBulkUndo by rememberSaveable { mutableStateOf<PendingBulkUndo?>(null) }
    LaunchedEffect(pendingResult, pendingUndo) {
        if (pendingResult is ListResult.Archived && pendingUndo == null && pendingResult != handledUndo) {
            pendingStateUndo = null
            pendingBulkUndo = null
            pendingUndo = pendingResult
        }
    }
    LaunchedEffect(pendingUndo, hygieneSheetVisible) {
        val undo = pendingUndo ?: return@LaunchedEffect
        val targetHostState = if (hygieneSheetVisible) hygieneSnackbarHostState else snackbarHostState
        // Long, not Short: this snackbar is an undo affordance — 4 s is a tight
        // window to notice it mid screen transition and reach the action.
        val result = targetHostState.showSnackbar(
            message = archivedMessage,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.restoreMask(undo.id, undo.previousState, undo.toWatchUndoSnapshot())
        }
        // Consume navigation state only after the snackbar produced a result.
        // A recreation cancels this effect, so the saved id remains available
        // and rememberSaveable restarts the Undo instead of losing it.
        handledUndo = undo
        onResultConsumed(undo)
        pendingUndo = null
    }
    LaunchedEffect(pendingUndo, uiState.pendingMutationIds) {
        val undo = pendingUndo
        if (undo != null && undo.id in uiState.pendingMutationIds) {
            handledUndo = undo
            onResultConsumed(undo)
            pendingUndo = null
        }
    }
    LaunchedEffect(pendingStateUndo, uiState.pendingMutationIds) {
        val undo = pendingStateUndo
        if (undo != null && undo.id in uiState.pendingMutationIds) {
            pendingStateUndo = null
        }
    }
    LaunchedEffect(pendingBulkUndo, uiState.pendingMutationIds) {
        val undo = pendingBulkUndo
        if (undo != null && undo.previousStates.keys.any { it in uiState.pendingMutationIds }) {
            pendingBulkUndo = null
        }
    }
    LaunchedEffect(pendingStateUndo) {
        val undo = pendingStateUndo ?: return@LaunchedEffect
        val message = when (undo.targetState) {
            EmailState.ENABLED -> enabledMessage
            else -> disabledMessage
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.restoreMask(undo.id, undo.previousState)
        }
        pendingStateUndo = null
    }
    LaunchedEffect(pendingBulkUndo, hygieneSheetVisible) {
        val undo = pendingBulkUndo ?: return@LaunchedEffect
        val targetHostState = if (hygieneSheetVisible) hygieneSnackbarHostState else snackbarHostState
        val (pluralsRes, count) = when (undo.kind) {
            BulkUndoKind.ARCHIVED -> R.plurals.list_bulk_archived_snackbar to undo.previousStates.size
            BulkUndoKind.ENABLED -> R.plurals.list_bulk_enabled_snackbar to undo.previousStates.size
            BulkUndoKind.DISABLED -> R.plurals.list_bulk_disabled_snackbar to undo.previousStates.size
            BulkUndoKind.PINNED -> R.plurals.list_bulk_pinned_snackbar to undo.pinnedIds.size
            BulkUndoKind.UNPINNED -> R.plurals.list_bulk_unpinned_snackbar to undo.pinnedIds.size
        }
        val message = resources.getQuantityString(pluralsRes, count, count)
        val result = targetHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            when (undo.kind) {
                BulkUndoKind.ARCHIVED -> {
                    val removedWatches = undo.removedWatchGeneration?.let { generation ->
                        if (undo.removedWatchWatermarks.isEmpty()) {
                            null
                        } else {
                            WatchUndoSnapshot(
                                owner = undo.removedWatchOwner,
                                generation = generation,
                                watermarks = undo.removedWatchWatermarks,
                            )
                        }
                    }
                    viewModel.restoreMasks(undo.previousStates, removedWatches)
                }
                BulkUndoKind.ENABLED,
                BulkUndoKind.DISABLED,
                -> viewModel.restoreMasks(undo.previousStates)
                BulkUndoKind.PINNED -> viewModel.restorePinned(undo.pinnedIds.toSet(), pinned = false)
                BulkUndoKind.UNPINNED -> viewModel.restorePinned(undo.pinnedIds.toSet(), pinned = true)
            }
        }
        pendingBulkUndo = null
    }

    val copyAction = stringResource(R.string.create_email_copy_action)
    val quickAccessAction = stringResource(R.string.list_quick_access_action)
    val processNonce = LocalAccountSessionProcessNonce.current
    val accountOwner = viewModel.currentAccountOwner()
    var pendingCreated by rememberSaveable { mutableStateOf<PendingCreatedAnnouncement?>(null) }
    var pendingHighlight by rememberSaveable { mutableStateOf<PendingHighlightEmail?>(null) }
    val activePendingCreated = pendingCreated?.takeIf { pending ->
        matchesAccountBinding(
            expectedSession = pending.session,
            expectedGeneration = pending.accountGeneration,
            expectedOwner = pending.accountOwner,
            expectedProcessNonce = pending.processNonce,
            currentSession = session,
            currentGeneration = accountGeneration,
            currentOwner = accountOwner,
            currentProcessNonce = processNonce,
        )
    }
    val activeHighlightEmail = pendingHighlight?.takeIf { pending ->
        matchesAccountBinding(
            expectedSession = pending.session,
            expectedGeneration = pending.accountGeneration,
            expectedOwner = pending.accountOwner,
            expectedProcessNonce = pending.processNonce,
            currentSession = session,
            currentGeneration = accountGeneration,
            currentOwner = accountOwner,
            currentProcessNonce = processNonce,
        )
    }?.email
    val currentOnRandomCreated by rememberUpdatedState(onRandomCreated)
    val currentOnResultConsumed by rememberUpdatedState(onResultConsumed)
    val currentOnMaskArchived by rememberUpdatedState(onMaskArchived)
    val currentOnMasksArchived by rememberUpdatedState(onMasksArchived)
    val currentHygieneSheetVisible by rememberUpdatedState(hygieneSheetVisible)
    val currentOnQuickMaskPostUnlockStateConsumed by rememberUpdatedState(onQuickMaskPostUnlockStateConsumed)
    val currentOnNavigateToQuickAccess by rememberUpdatedState(onNavigateToQuickAccess)
    val currentSession by rememberUpdatedState(session)
    val currentAccountOnboarding by rememberUpdatedState(accountOnboarding)
    val currentProcessNonce by rememberUpdatedState(processNonce)

    fun latchCreatedAnnouncement(
        email: String,
        copied: Boolean,
        expectedSession: Session,
        expectedGeneration: Long,
        expectedOwner: String?,
        expectedProcessNonce: String,
    ) {
        pendingCreated = PendingCreatedAnnouncement(
            email = email,
            copied = copied,
            session = expectedSession,
            accountGeneration = expectedGeneration,
            accountOwner = expectedOwner,
            processNonce = expectedProcessNonce,
        )
        pendingHighlight = PendingHighlightEmail(
            email = email,
            session = expectedSession,
            accountGeneration = expectedGeneration,
            accountOwner = expectedOwner,
            processNonce = expectedProcessNonce,
        )
    }

    suspend fun guardAccountAction(
        expectedSession: Session,
        expectedGeneration: Long,
        expectedOwner: String?,
        expectedProcessNonce: String,
        action: suspend () -> Unit,
    ): Boolean {
        if (expectedProcessNonce != currentProcessNonce) return false
        var executed = false
        val guardPassed = when (expectedSession) {
            Session.ACCOUNT -> viewModel.runIfCurrentAccount(expectedGeneration) {
                if (viewModel.currentAccountOwner() == expectedOwner && expectedProcessNonce == currentProcessNonce) {
                    action()
                    executed = true
                }
            }
            Session.DEMO -> viewModel.runIfNotAccount(expectedGeneration) {
                if (viewModel.isDemoSession() &&
                    viewModel.currentAccountOwner() == expectedOwner &&
                    expectedProcessNonce == currentProcessNonce
                ) {
                    action()
                    executed = true
                }
            }
            Session.SIGNED_OUT -> false
        }
        return guardPassed && executed
    }

    suspend fun guardAnnouncementAction(
        pending: PendingCreatedAnnouncement,
        action: suspend () -> Unit,
    ): Boolean = guardAccountAction(
        expectedSession = pending.session,
        expectedGeneration = pending.accountGeneration,
        expectedOwner = pending.accountOwner,
        expectedProcessNonce = pending.processNonce,
        action = action,
    )

    fun isAnnouncementStillLive(pending: PendingCreatedAnnouncement): Boolean =
        matchesAccountBinding(
            expectedSession = pending.session,
            expectedGeneration = pending.accountGeneration,
            expectedOwner = pending.accountOwner,
            expectedProcessNonce = pending.processNonce,
            currentSession = currentSession,
            currentGeneration = viewModel.currentAccountGeneration(),
            currentOwner = viewModel.currentAccountOwner(),
            currentProcessNonce = currentProcessNonce,
        )

    suspend fun announceCreated(
        email: String,
        expectedSession: Session?,
        expectedGeneration: Long?,
        expectedOwner: String?,
        expectedProcessNonce: String?,
        onAnnounced: (() -> Unit)? = null,
    ): Boolean {
        if (expectedSession == null || expectedGeneration == null || expectedProcessNonce == null) {
            return false
        }
        return guardAccountAction(
            expectedSession = expectedSession,
            expectedGeneration = expectedGeneration,
            expectedOwner = expectedOwner,
            expectedProcessNonce = expectedProcessNonce,
        ) {
            val copied = copyToClipboard(context, email)
            if (copied) {
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            latchCreatedAnnouncement(
                email = email,
                copied = copied,
                expectedSession = expectedSession,
                expectedGeneration = expectedGeneration,
                expectedOwner = expectedOwner,
                expectedProcessNonce = expectedProcessNonce,
            )
            onAnnounced?.invoke()
        }
    }
    // No "nothing showing yet" guard: with one, a Created that arrived while an earlier snackbar was
    // up was neither shown nor consumed, and surfaced later as a stale announcement. The newest
    // creation replaces the previous snackbar, exactly like RandomCreated below.
    LaunchedEffect(pendingResult) {
        if (pendingResult is ListResult.Created) {
            announceCreated(
                email = pendingResult.email,
                expectedSession = pendingResult.session,
                expectedGeneration = pendingResult.accountGeneration,
                expectedOwner = pendingResult.accountOwner,
                expectedProcessNonce = pendingResult.processNonce,
            )
            currentOnResultConsumed(pendingResult)
        }
    }
    val pruningSnackbar = remember { mutableStateOf<Job?>(null) }
    val copySnackbar = remember { mutableStateOf<Job?>(null) }
    val quickMaskFailedSnackbar = remember { mutableStateOf<Job?>(null) }
    var lastObservedAccountBinding by remember {
        mutableStateOf(
            AccountBindingKey(
                session = session,
                accountGeneration = accountGeneration,
                accountOwner = accountOwner,
                processNonce = processNonce,
            ),
        )
    }
    LaunchedEffect(session, accountGeneration, accountOwner, processNonce) {
        val currentBinding = AccountBindingKey(
            session = session,
            accountGeneration = accountGeneration,
            accountOwner = accountOwner,
            processNonce = processNonce,
        )
        if (currentBinding != lastObservedAccountBinding) {
            lastObservedAccountBinding = currentBinding
            pruningSnackbar.value?.cancel()
            pruningSnackbar.value = null
            copySnackbar.value?.cancel()
            copySnackbar.value = null
            quickMaskFailedSnackbar.value?.cancel()
            quickMaskFailedSnackbar.value = null
            snackbarHostState.currentSnackbarData?.dismiss()
            hygieneSnackbarHostState.currentSnackbarData?.dismiss()
            pendingCreated = null
            pendingHighlight = null
            pendingUndo = null
            handledUndo = null
            pendingStateUndo = null
            pendingBulkUndo = null
        } else {
            pendingCreated?.let { pending ->
                if (!matchesAccountBinding(
                        expectedSession = pending.session,
                        expectedGeneration = pending.accountGeneration,
                        expectedOwner = pending.accountOwner,
                        expectedProcessNonce = pending.processNonce,
                        currentSession = session,
                        currentGeneration = accountGeneration,
                        currentOwner = accountOwner,
                        currentProcessNonce = processNonce,
                    )
                ) {
                    pendingCreated = null
                }
            }
            pendingHighlight?.let { pending ->
                if (!matchesAccountBinding(
                        expectedSession = pending.session,
                        expectedGeneration = pending.accountGeneration,
                        expectedOwner = pending.accountOwner,
                        expectedProcessNonce = pending.processNonce,
                        currentSession = session,
                        currentGeneration = accountGeneration,
                        currentOwner = accountOwner,
                        currentProcessNonce = processNonce,
                    )
                ) {
                    pendingHighlight = null
                }
            }
        }
    }
    LaunchedEffect(quickMaskPostUnlockState, session, accountGeneration) {
        when (val state = quickMaskPostUnlockState) {
            QuickMaskPostUnlockState.Idle,
            QuickMaskPostUnlockState.Creating -> Unit
            is QuickMaskPostUnlockState.Created -> {
                if (currentOnQuickMaskPostUnlockStateConsumed(state)) {
                    val expectedProcessNonce = currentProcessNonce
                    viewModel.runIfCurrentAccount(state.accountGeneration) {
                        if (expectedProcessNonce == currentProcessNonce) {
                            if (state.copied) {
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            }
                            latchCreatedAnnouncement(
                                email = state.email,
                                copied = state.copied,
                                expectedSession = Session.ACCOUNT,
                                expectedGeneration = state.accountGeneration,
                                expectedOwner = viewModel.currentAccountOwner(),
                                expectedProcessNonce = expectedProcessNonce,
                            )
                            if (state.id.isNotBlank()) {
                                currentOnRandomCreated?.invoke(state.id, state.email)
                            }
                        }
                    }
                }
            }
            is QuickMaskPostUnlockState.Failed -> {
                if (currentOnQuickMaskPostUnlockStateConsumed(state)) {
                    val expectedGeneration = state.accountGeneration
                    val showFailure: () -> Unit = {
                        quickMaskFailedSnackbar.value?.cancel()
                        quickMaskFailedSnackbar.value = scope.launch {
                            snackbarHostState.showSnackbar(
                                message = resources.getString(state.messageRes),
                                duration = SnackbarDuration.Short,
                            )
                        }
                    }
                    if (expectedGeneration != null) {
                        viewModel.runIfCurrentAccount(expectedGeneration) {
                            showFailure()
                        }
                    } else if (currentSession == Session.ACCOUNT) {
                        showFailure()
                    }
                }
            }
        }
    }
    val inlineError = uiState.inlineError
    var previousInlineError by remember { mutableStateOf(inlineError) }
    LaunchedEffect(inlineError, hygieneSheetVisible) {
        val prev = previousInlineError
        previousInlineError = inlineError
        if (hygieneSheetVisible && inlineError != null && inlineError !== prev) {
            val message = if (inlineError.formatArgs.isEmpty()) {
                resources.getString(inlineError.message)
            } else {
                resources.getString(inlineError.message, *inlineError.formatArgs.toTypedArray())
            }
            hygieneSnackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        }
    }
    LaunchedEffect(pendingResult) {
        if (pendingResult is ListResult.PermanentlyDeleted) {
            pruningSnackbar.value?.cancel()
            copySnackbar.value?.cancel()
            pendingStateUndo = null
            pendingBulkUndo = null
            pendingUndo?.let { superseded ->
                handledUndo = superseded
                currentOnResultConsumed(superseded)
                pendingUndo = null
            }
            val targetHostState = if (currentHygieneSheetVisible) hygieneSnackbarHostState else snackbarHostState
            scope.launch {
                targetHostState.showSnackbar(
                    message = destroyedMessage,
                    actionLabel = null,
                    duration = SnackbarDuration.Short,
                )
            }
            currentOnResultConsumed(pendingResult)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MaskedEmailListEvent.RandomCreated -> {
                    announceCreated(
                        email = event.email,
                        expectedSession = event.session,
                        expectedGeneration = event.accountGeneration,
                        expectedOwner = event.accountOwner,
                        expectedProcessNonce = event.processNonce,
                        onAnnounced = if (event.id.isNotBlank()) {
                            { currentOnRandomCreated?.invoke(event.id, event.email) }
                        } else {
                            null
                        },
                    )
                }
                is MaskedEmailListEvent.RandomFailed -> {
                    // Own coroutine: showSnackbar suspends until the snackbar is gone, and
                    // awaiting it here would hold back every later event (an Undo included).
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            message = resources.getString(event.messageRes),
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
                is MaskedEmailListEvent.MaskArchived -> {
                    // A newer archive supersedes the Undo still on screen. Its effect is about
                    // to be cancelled before it can consume the result, and an unconsumed
                    // navigation result would bring that snackbar back after this one.
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingStateUndo = null
                    pendingBulkUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                    }
                    pendingUndo = event.removedWatch.toArchivedResult(event.id, event.previousState)
                    currentOnMaskArchived?.invoke(event.id)
                }
                is MaskedEmailListEvent.MaskStateUpdated -> {
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingBulkUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    pendingStateUndo = PendingStateUndo(
                        id = event.id,
                        targetState = event.targetState,
                        previousState = event.previousState,
                    )
                }
                is MaskedEmailListEvent.MasksBulkArchived -> {
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingStateUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    pendingBulkUndo = PendingBulkUndo(
                        kind = BulkUndoKind.ARCHIVED,
                        previousStates = HashMap(event.previousStates),
                        removedWatchWatermarks = HashMap(event.removedWatches?.watermarks.orEmpty()),
                        removedWatchOwner = event.removedWatches?.owner,
                        removedWatchGeneration = event.removedWatches?.generation,
                    )
                    currentOnMasksArchived?.invoke(event.previousStates.keys)
                }
                is MaskedEmailListEvent.MasksBulkDestroyed -> {
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingStateUndo = null
                    pendingBulkUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    currentOnMasksArchived?.invoke(event.ids)
                    if (event.failedCount == 0) {
                        val targetHostState = if (currentHygieneSheetVisible) {
                            hygieneSnackbarHostState
                        } else {
                            snackbarHostState
                        }
                        val count = event.ids.size
                        val message = resources.getQuantityString(
                            R.plurals.list_bulk_destroyed_snackbar,
                            count,
                            count,
                        )
                        scope.launch {
                            targetHostState.showSnackbar(
                                message = message,
                                actionLabel = null,
                                duration = SnackbarDuration.Short,
                            )
                        }
                    }
                }
                is MaskedEmailListEvent.MasksBulkStateUpdated -> {
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingStateUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    val kind = when (event.targetState) {
                        EmailState.ENABLED -> BulkUndoKind.ENABLED
                        EmailState.DISABLED -> BulkUndoKind.DISABLED
                        else -> BulkUndoKind.ARCHIVED
                    }
                    pendingBulkUndo = PendingBulkUndo(
                        kind = kind,
                        previousStates = HashMap(event.previousStates),
                    )
                }
                is MaskedEmailListEvent.MasksBulkPinUpdated -> {
                    pruningSnackbar.value?.cancel()
                    copySnackbar.value?.cancel()
                    pendingStateUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    pendingBulkUndo = PendingBulkUndo(
                        kind = if (event.pinned) BulkUndoKind.PINNED else BulkUndoKind.UNPINNED,
                        pinnedIds = ArrayList(event.ids),
                    )
                }
                is MaskedEmailListEvent.SelectionPruned -> {
                    // Replace any previous pruning notice rather than queueing duplicates.
                    pruningSnackbar.value?.cancel()
                    pruningSnackbar.value = scope.launch {
                        snackbarHostState.showSnackbar(
                            message = resources.getQuantityString(
                                R.plurals.list_selection_pruned_snackbar,
                                event.count,
                                event.count,
                            ),
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            }
        }
    }
    val showAllAction = stringResource(R.string.email_list_show_all)
    // stringResource() is composable: resolve it here, not inside the LaunchedEffect.
    val createdMessage = activePendingCreated?.let { pending ->
        if (pending.copied) {
            stringResource(R.string.create_email_created_and_copied, pending.email)
        } else {
            stringResource(R.string.create_email_created, pending.email)
        }
    }
    val pendingCreatedHiddenByFilter = remember(
        activePendingCreated,
        uiState.sections,
        uiState.emails,
        uiState.selectedFilter,
        uiState.appliedSearchQuery,
    ) {
        val target = activePendingCreated?.email ?: return@remember false
        val hasActiveFilterOrSearch =
            uiState.selectedFilter != EmailFilter.ALL ||
                viewModel.searchQuery.value.isNotBlank() ||
                uiState.appliedSearchQuery.isNotBlank()
        hasActiveFilterOrSearch &&
            findMaskListItemIndex(uiState.sections, target) == null &&
            uiState.emails.any { it.email == target }
    }
    LaunchedEffect(activePendingCreated?.delivery, pendingCreatedHiddenByFilter, session, accountGeneration, accountOwner, processNonce) {
        val pending = activePendingCreated ?: return@LaunchedEffect
        val message = createdMessage ?: return@LaunchedEffect
        val copied = pending.copied
        val hiddenByFilter = pendingCreatedHiddenByFilter
        val showingQuickAccess = copied &&
            !hiddenByFilter &&
            currentSession == Session.ACCOUNT &&
            !currentAccountOnboarding.quickAccessPromptShown
        if (!isAnnouncementStillLive(pending)) {
            if (pendingCreated?.delivery == pending.delivery) {
                pendingCreated = null
            }
            return@LaunchedEffect
        }
        val actionLabel = when {
            !copied -> copyAction
            hiddenByFilter -> showAllAction
            showingQuickAccess -> quickAccessAction
            else -> null
        }
        // STARTED, not RESUMED: coming back from Create, this effect starts while the
        // destination is still transitioning and resumes only when the transition ends.
        var stayedForeground = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val lifecycleObserver = if (showingQuickAccess) {
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE ||
                    event == Lifecycle.Event.ON_STOP ||
                    event == Lifecycle.Event.ON_DESTROY
                ) {
                    stayedForeground = false
                }
            }.also { lifecycleOwner.lifecycle.addObserver(it) }
        } else {
            null
        }
        val result = try {
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = actionLabel,
                duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        } finally {
            lifecycleObserver?.let { lifecycleOwner.lifecycle.removeObserver(it) }
        }
        if (result == SnackbarResult.ActionPerformed) {
            guardAnnouncementAction(pending) {
                if (!copied) {
                    if (copyToClipboard(context, pending.email)) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                } else if (hiddenByFilter) {
                    val current = viewModel.uiState.value
                    if (viewModel.searchQuery.value.isNotEmpty()) {
                        viewModel.onSearchQueryChange("")
                    }
                    if (current.selectedFilter != EmailFilter.ALL) {
                        viewModel.onFilterChange(EmailFilter.ALL)
                    }
                    pendingHighlight = PendingHighlightEmail(
                        email = pending.email,
                        session = pending.session,
                        accountGeneration = pending.accountGeneration,
                        accountOwner = pending.accountOwner,
                        processNonce = pending.processNonce,
                    )
                } else if (showingQuickAccess) {
                    viewModel.markQuickAccessPromptShown()
                    currentOnNavigateToQuickAccess()
                }
            }
        } else if (showingQuickAccess && stayedForeground) {
            guardAnnouncementAction(pending) {
                viewModel.recordQuickAccessPromptForegroundImpression()
            }
        }
        if (pendingCreated?.delivery == pending.delivery) {
            pendingCreated = null
        }
    }
    // Keyed on whether the target is rendered in uiState.sections, not on the list:
    // every emission of uiState.emails (each refetch) would otherwise restart the hold
    // and scroll again.
    val highlightIndex = remember(activeHighlightEmail, uiState.sections) {
        activeHighlightEmail?.let { target -> findMaskListItemIndex(uiState.sections, target) }
    }
    val currentHighlightIndex by rememberUpdatedState(highlightIndex)
    val highlightPresent = highlightIndex != null
    LaunchedEffect(activeHighlightEmail, highlightPresent, session, accountGeneration, accountOwner, processNonce) {
        if (activeHighlightEmail == null || !highlightPresent) return@LaunchedEffect
        val targetIndex = currentHighlightIndex ?: return@LaunchedEffect
        listState.animateScrollToItem(targetIndex)
        delay(HIGHLIGHT_HOLD_MS)
        pendingHighlight = null
    }

    LaunchedEffect(activeHighlightEmail, activePendingCreated == null, session, accountGeneration, accountOwner, processNonce) {
        if (activeHighlightEmail == null || activePendingCreated != null) return@LaunchedEffect
        delay(HIGHLIGHT_GIVE_UP_MS)
        pendingHighlight = null
    }

    val onRowCopy = remember(copiedFormat) {
        copyRow@{ email: MaskedEmail ->
            // A clipboard that refuses (some OEMs) is not confirmed with a haptic and a "copied" snackbar.
            if (!copyToClipboard(context, email.email)) return@copyRow false
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            // Copying several rows in a row must not queue a snackbar per copy: cancelling the
            // previous show dismisses it, so the newest copy is confirmed at once.
            copySnackbar.value?.cancel()
            copySnackbar.value = scope.launch {
                snackbarHostState.showSnackbar(
                    copiedFormat.format(email.email),
                    duration = SnackbarDuration.Short,
                )
            }
            true
        }
    }

    return remember(activeHighlightEmail, onRowCopy) {
        ListSnackbarState(
            highlightEmail = activeHighlightEmail,
            onRowCopy = onRowCopy,
        )
    }
}

private fun matchesAccountBinding(
    expectedSession: Session,
    expectedGeneration: Long,
    expectedOwner: String?,
    expectedProcessNonce: String,
    currentSession: Session,
    currentGeneration: Long,
    currentOwner: String?,
    currentProcessNonce: String,
): Boolean =
    expectedProcessNonce == currentProcessNonce &&
        expectedSession == currentSession &&
        expectedGeneration == currentGeneration &&
        expectedOwner == currentOwner

private data class AccountBindingKey(
    val session: Session,
    val accountGeneration: Long,
    val accountOwner: String?,
    val processNonce: String,
)

private data class PendingCreatedAnnouncement(
    val email: String,
    val copied: Boolean,
    val session: Session,
    val accountGeneration: Long,
    val accountOwner: String?,
    val processNonce: String,
    val delivery: String = UUID.randomUUID().toString(),
) : Serializable

private data class PendingHighlightEmail(
    val email: String,
    val session: Session,
    val accountGeneration: Long,
    val accountOwner: String?,
    val processNonce: String,
) : Serializable

private enum class BulkUndoKind {
    ARCHIVED,
    ENABLED,
    DISABLED,
    PINNED,
    UNPINNED,
}

private data class PendingStateUndo(
    val id: String,
    val targetState: EmailState,
    val previousState: EmailState,
    val delivery: String = UUID.randomUUID().toString(),
) : Serializable

private data class PendingBulkUndo(
    val kind: BulkUndoKind,
    val previousStates: HashMap<String, EmailState> = hashMapOf(),
    val pinnedIds: ArrayList<String> = arrayListOf(),
    val removedWatchWatermarks: HashMap<String, Long> = hashMapOf(),
    val removedWatchOwner: String? = null,
    val removedWatchGeneration: Long? = null,
    val delivery: String = UUID.randomUUID().toString(),
) : Serializable

private const val HIGHLIGHT_GIVE_UP_MS = 10_000L
