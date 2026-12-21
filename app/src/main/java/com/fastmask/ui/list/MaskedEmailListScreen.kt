package com.fastmask.ui.list

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.adaptive.fastMaskKeyShortcuts
import com.fastmask.ui.common.ContentWidth
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.ui.common.isCompactHeight
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.ErrorState
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.components.TutorialOverlay
import com.fastmask.ui.util.RelativeTime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.Serializable
import java.util.UUID

@Composable
fun MaskedEmailListScreen(
    onNavigateToCreate: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    pendingResult: ListResult? = null,
    onResultConsumed: (ListResult) -> Unit = {},
    quickMaskPostUnlockState: QuickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
    onQuickMaskPostUnlockStateConsumed: (QuickMaskPostUnlockState) -> Unit = {},
    selectedEmailId: String? = null,
    inPane: Boolean = false,
    onNavigateToCreateForQuery: ((String) -> Unit)? = null,
    onRandomCreated: ((id: String, email: String) -> Unit)? = null,
    onMaskArchived: ((id: String) -> Unit)? = null,
    onMasksArchived: ((ids: Set<String>) -> Unit)? = null,
    searchFocusRequester: FocusRequester? = null,
    viewModel: MaskedEmailListViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val copiedFormat = stringResource(R.string.list_copied_value)
    val archivedMessage = stringResource(R.string.list_archived_snackbar)
    val undoLabel = stringResource(R.string.list_undo)

    // Latch the id into local state BEFORE consuming: consuming writes null into
    // the SavedStateHandle, and a LaunchedEffect keyed on the consumed value would
    // be cancelled mid-showSnackbar, dismissing it after one frame.
    var pendingUndo by rememberSaveable { mutableStateOf<ListResult.Archived?>(null) }
    var handledUndo by rememberSaveable { mutableStateOf<ListResult.Archived?>(null) }
    var pendingBulkUndo by rememberSaveable { mutableStateOf<PendingBulkUndo?>(null) }
    LaunchedEffect(pendingResult, pendingUndo) {
        if (pendingResult is ListResult.Archived && pendingUndo == null && pendingResult != handledUndo) {
            pendingUndo = pendingResult
        }
    }
    LaunchedEffect(pendingUndo) {
        val undo = pendingUndo ?: return@LaunchedEffect
        // Long, not Short: this snackbar is an undo affordance — 4 s is a tight
        // window to notice it mid screen transition and reach the action.
        val result = snackbarHostState.showSnackbar(
            message = archivedMessage,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.restoreMask(undo.id, undo.previousState)
        }
        // Consume navigation state only after the snackbar produced a result.
        // A recreation cancels this effect, so the saved id remains available
        // and rememberSaveable restarts the Undo instead of losing it.
        handledUndo = undo
        onResultConsumed(undo)
        pendingUndo = null
    }
    LaunchedEffect(pendingBulkUndo) {
        val undo = pendingBulkUndo ?: return@LaunchedEffect
        val pluralsRes = when (undo.kind) {
            BulkUndoKind.ARCHIVED -> R.plurals.list_bulk_archived_snackbar
            BulkUndoKind.ENABLED -> R.plurals.list_bulk_enabled_snackbar
            BulkUndoKind.DISABLED -> R.plurals.list_bulk_disabled_snackbar
        }
        val message = resources.getQuantityString(
            pluralsRes,
            undo.previousStates.size,
            undo.previousStates.size,
        )
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.restoreMasks(undo.previousStates)
        }
        pendingBulkUndo = null
    }

    val copyAction = stringResource(R.string.create_email_copy_action)
    var pendingCreated by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCreatedCopied by rememberSaveable { mutableStateOf(false) }
    var highlightEmail by rememberSaveable { mutableStateOf<String?>(null) }
    fun announceCreated(email: String) {
        val copied = copyToClipboard(context, email)
        if (copied) {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        }
        pendingCreatedCopied = copied
        pendingCreated = email
        highlightEmail = email
    }
    // No "nothing showing yet" guard: with one, a Created that arrived while an earlier snackbar was
    // up was neither shown nor consumed, and surfaced later as a stale announcement. The newest
    // creation replaces the previous snackbar, exactly like RandomCreated below.
    LaunchedEffect(pendingResult) {
        if (pendingResult is ListResult.Created) {
            announceCreated(pendingResult.email)
            onResultConsumed(pendingResult)
        }
    }
    val currentOnRandomCreated by rememberUpdatedState(onRandomCreated)
    val currentOnResultConsumed by rememberUpdatedState(onResultConsumed)
    val currentOnMaskArchived by rememberUpdatedState(onMaskArchived)
    val currentOnMasksArchived by rememberUpdatedState(onMasksArchived)
    val currentOnQuickMaskPostUnlockStateConsumed by rememberUpdatedState(onQuickMaskPostUnlockStateConsumed)
    LaunchedEffect(quickMaskPostUnlockState) {
        when (val state = quickMaskPostUnlockState) {
            QuickMaskPostUnlockState.Idle,
            QuickMaskPostUnlockState.Creating -> Unit
            is QuickMaskPostUnlockState.Created -> {
                announceCreated(state.email)
                if (state.id.isNotBlank()) {
                    currentOnRandomCreated?.invoke(state.id, state.email)
                }
                currentOnQuickMaskPostUnlockStateConsumed(state)
            }
            is QuickMaskPostUnlockState.Failed -> {
                scope.launch {
                    snackbarHostState.showSnackbar(
                        message = resources.getString(state.messageRes),
                        duration = SnackbarDuration.Short,
                    )
                }
                currentOnQuickMaskPostUnlockStateConsumed(state)
            }
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MaskedEmailListEvent.RandomCreated -> {
                    announceCreated(event.email)
                    if (event.id.isNotBlank()) {
                        currentOnRandomCreated?.invoke(event.id, event.email)
                    }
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
                    pendingBulkUndo = null
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                    }
                    pendingUndo = ListResult.Archived(event.id, event.previousState)
                    currentOnMaskArchived?.invoke(event.id)
                }
                is MaskedEmailListEvent.MasksBulkArchived -> {
                    pendingUndo?.let { superseded ->
                        handledUndo = superseded
                        currentOnResultConsumed(superseded)
                        pendingUndo = null
                    }
                    pendingBulkUndo = PendingBulkUndo(
                        kind = BulkUndoKind.ARCHIVED,
                        previousStates = HashMap(event.previousStates),
                    )
                    currentOnMasksArchived?.invoke(event.previousStates.keys)
                }
                is MaskedEmailListEvent.MasksBulkStateUpdated -> {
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
            }
        }
    }
    // stringResource() is composable: resolve it here, not inside the LaunchedEffect.
    val createdMessage = pendingCreated?.let { email ->
        if (pendingCreatedCopied) {
            stringResource(R.string.create_email_created_and_copied, email)
        } else {
            stringResource(R.string.create_email_created, email)
        }
    }
    LaunchedEffect(pendingCreated) {
        val email = pendingCreated ?: return@LaunchedEffect
        val message = createdMessage ?: return@LaunchedEffect
        val copied = pendingCreatedCopied
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = if (copied) null else copyAction,
            duration = if (copied) SnackbarDuration.Short else SnackbarDuration.Long,
        )
        if (!copied && result == SnackbarResult.ActionPerformed) {
            if (copyToClipboard(context, email)) {
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            }
        }
        pendingCreated = null
        pendingCreatedCopied = false
    }
    // Keyed on whether the target is in the list, not on the list: every emission of
    // uiState.emails (each refetch) would otherwise restart the hold and scroll to the top again.
    val highlightPresent = highlightEmail?.let { target -> uiState.emails.any { it.email == target } } == true
    LaunchedEffect(highlightEmail, highlightPresent) {
        if (highlightEmail == null || !highlightPresent) return@LaunchedEffect
        listState.animateScrollToItem(0)
        delay(HIGHLIGHT_HOLD_MS)
        highlightEmail = null
    }

    LaunchedEffect(highlightEmail) {
        if (highlightEmail == null) return@LaunchedEffect
        delay(HIGHLIGHT_GIVE_UP_MS)
        highlightEmail = null
    }

    val session by viewModel.session.collectAsStateWithLifecycle()
    val tutorialCompleted by viewModel.tutorialCompleted.collectAsStateWithLifecycle()

    // Lambdas created inside itemsIndexed capture the row's `email`, so each
    // recomposition (every search keystroke) hands every MaskRow a fresh pair and
    // defeats skipping. Take the mask as a parameter and remember one pair.
    val currentOnNavigateToDetail by rememberUpdatedState(onNavigateToDetail)
    val onRowOpen = remember {
        { email: MaskedEmail -> currentOnNavigateToDetail(email.id) }
    }
    val copySnackbar = remember { mutableStateOf<Job?>(null) }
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

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(RESUME_REFRESH_DELAY_MS)
            viewModel.refreshIfStale()
        }
    }

    val tutorialBounds = remember { mutableStateMapOf<TutorialTarget, Rect>() }
    var containerOrigin by remember { mutableStateOf(Offset.Zero) }
    var showTutorial by rememberSaveable { mutableStateOf(false) }
    var showBulkArchiveConfirm by rememberSaveable { mutableStateOf(false) }
    val bulkArchiveCount = remember(uiState.selectedIds, uiState.filteredEmails) {
        uiState.selectedEmails.count { it.state != EmailState.DELETED }
    }
    LaunchedEffect(showBulkArchiveConfirm, bulkArchiveCount, uiState.isSelectionMode) {
        if (showBulkArchiveConfirm && (!uiState.isSelectionMode || bulkArchiveCount == 0)) {
            showBulkArchiveConfirm = false
        }
    }
    val localSearchFocus = remember { FocusRequester() }
    val effectiveSearchFocus = searchFocusRequester ?: localSearchFocus
    val focusManager = LocalFocusManager.current

    if (showBulkArchiveConfirm && bulkArchiveCount > 0) {
        ConfirmDialog(
            icon = Icons.Filled.Archive,
            title = pluralStringResource(R.plurals.list_bulk_archive_dialog_title, bulkArchiveCount, bulkArchiveCount),
            message = stringResource(R.string.list_bulk_archive_dialog_message),
            confirmText = stringResource(R.string.email_detail_delete_confirm),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                showBulkArchiveConfirm = false
                viewModel.bulkArchiveSelected()
            },
            onDismiss = { showBulkArchiveConfirm = false },
        )
    }

    val tutorialEligible = session.isDemo && !tutorialCompleted
    val tutorialBoundsReady = TutorialTarget.entries.all { it in tutorialBounds }
    val finishTutorial = {
        viewModel.markTutorialCompleted()
        showTutorial = false
    }
    // Eligibility switches the tutorial off; missing bounds only hold back switching it on.
    // After a rotation `tutorialBounds` starts empty for a frame, and treating that as "hide"
    // made the overlay go hidden -> visible and restart from step 1.
    LaunchedEffect(session, tutorialCompleted, tutorialBoundsReady) {
        if (!tutorialEligible) {
            showTutorial = false
        } else if (tutorialBoundsReady) {
            showTutorial = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (!inPane) {
                    Modifier.fastMaskKeyShortcuts(
                        onNewMask = onNavigateToCreate,
                        onSearch = { runCatching { effectiveSearchFocus.requestFocus() } },
                        onEscape = {
                            when {
                                uiState.isSelectionMode -> {
                                    viewModel.exitSelectionMode()
                                    true
                                }
                                uiState.searchQuery.isNotEmpty() -> {
                                    viewModel.onSearchQueryChange("")
                                    focusManager.clearFocus()
                                    true
                                }
                                else -> false
                            }
                        },
                    )
                } else {
                    Modifier
                },
            )
            .onGloballyPositioned { coords -> containerOrigin = coords.boundsInRoot().topLeft },
    ) {
        MaskedEmailListContent(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            listState = listState,
            highlightEmail = highlightEmail,
            isCreatingQuickMask = quickMaskPostUnlockState is QuickMaskPostUnlockState.Creating,
            selectedEmailId = selectedEmailId,
            inPane = inPane,
            searchFocusRequester = effectiveSearchFocus,
            onSearchQueryChange = viewModel::onSearchQueryChange,
            onFilterSelect = {
                haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                viewModel.onFilterChange(it)
            },
            onSortFieldSelect = viewModel::onSortFieldChange,
            onSortDirectionSelect = viewModel::onSortDirectionChange,
            onRowOpen = onRowOpen,
            onRowCopy = onRowCopy,
            onRowLongClick = { email -> viewModel.enterSelectionMode(email.id) },
            onRowToggleSelection = { email -> viewModel.toggleSelection(email.id) },
            onEnterSelectionMode = { viewModel.enterSelectionMode() },
            onExitSelectionMode = viewModel::exitSelectionMode,
            onToggleSelectAllVisible = viewModel::toggleSelectAllVisible,
            onBulkEnable = viewModel::bulkEnableSelected,
            onBulkDisable = viewModel::bulkDisableSelected,
            onBulkRequestArchive = { showBulkArchiveConfirm = true },
            onRowToggleState = viewModel::toggleMaskState,
            onRowRequestArchive = viewModel::archiveMask,
            onReauthenticate = onReauthenticate,
            onRefresh = viewModel::loadMaskedEmails,
            onDismissError = viewModel::dismissError,
            onNavigateToCreate = onNavigateToCreate,
            onNavigateToCreateForQuery = onNavigateToCreateForQuery,
            onRandomMask = viewModel::createRandomMask,
            onNavigateToSettings = onNavigateToSettings,
            onTutorialBounds = { target, bounds ->
                tutorialBounds[target] = bounds.translate(-containerOrigin)
            },
            demoBanner = {
                if (session.isDemo) {
                    DemoBanner(onSignInClick = onSignInFromBanner, modifier = Modifier.padding(horizontal = ListGutter))
                }
            },
            // The scrim blocks touch but not screen readers: hide the subtree from
            // TalkBack while the tutorial is up.
            modifier = if (showTutorial) Modifier.clearAndSetSemantics { } else Modifier,
        )

        TutorialOverlay(
            visible = showTutorial,
            steps = rememberTutorialSteps(bounds = tutorialBounds),
            onComplete = finishTutorial,
            onSkip = finishTutorial,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MaskedEmailListContent(
    uiState: MaskedEmailListUiState,
    snackbarHostState: SnackbarHostState,
    listState: LazyListState,
    highlightEmail: String?,
    onSearchQueryChange: (String) -> Unit,
    onFilterSelect: (EmailFilter) -> Unit,
    onRowOpen: (MaskedEmail) -> Unit,
    onRowCopy: (MaskedEmail) -> Boolean,
    onReauthenticate: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateToCreate: () -> Unit,
    onRandomMask: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onTutorialBounds: (TutorialTarget, Rect) -> Unit,
    demoBanner: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onDismissError: (() -> Unit)? = null,
    isCreatingQuickMask: Boolean = false,
    selectedEmailId: String? = null,
    inPane: Boolean = false,
    searchFocusRequester: FocusRequester? = null,
    onRowLongClick: ((MaskedEmail) -> Unit)? = null,
    onRowToggleSelection: ((MaskedEmail) -> Unit)? = null,
    onEnterSelectionMode: (() -> Unit)? = null,
    onExitSelectionMode: (() -> Unit)? = null,
    onToggleSelectAllVisible: (() -> Unit)? = null,
    onBulkEnable: (() -> Unit)? = null,
    onBulkDisable: (() -> Unit)? = null,
    onBulkRequestArchive: (() -> Unit)? = null,
    onRowToggleState: ((MaskedEmail) -> Unit)? = null,
    onRowRequestArchive: ((MaskedEmail) -> Unit)? = null,
    onNavigateToCreateForQuery: ((String) -> Unit)? = null,
    onSortFieldSelect: (MaskSortField) -> Unit = {},
    onSortDirectionSelect: (SortDirection) -> Unit = {},
) {
    val context = LocalContext.current
    // Phones in landscape: a large collapsing bar plus pinned search and filters
    // left ~30% of the height for the list. There the bar is the small one and
    // search + filters scroll away with the list.
    val compactHeight = isCompactHeight()
    val scrollBehavior = if (compactHeight) {
        TopAppBarDefaults.pinnedScrollBehavior()
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    }
    val headerState = remember { CollapsingHeaderState() }

    val totalCount = uiState.emails.size
    val activeCount = uiState.activeCount

    val filterCounts = uiState.filterCounts
    val allMatchesCount = filterCounts[EmailFilter.ALL] ?: 0

    var sortSheetVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isSelectionMode) {
        if (uiState.isSelectionMode) {
            sortSheetVisible = false
        }
    }
    BackHandler(enabled = uiState.isSelectionMode) { onExitSelectionMode?.invoke() }

    val motion = MaterialTheme.motionScheme
    val collapseSpec = motion.defaultSpatialSpec<Float>()
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val stateEnterOffset = motion.defaultSpatialSpec<IntOffset>()
    val stateEnterScale = motion.defaultSpatialSpec<Float>()
    val stateExitScale = motion.fastSpatialSpec<Float>()

    val fabScroll = remember { FabScrollState() }
    val atTop by remember { derivedStateOf { !listState.canScrollBackward } }
    val fabExtended = atTop || fabScroll.scrollingUp
    val showingList = !(uiState.isLoading && uiState.emails.isEmpty()) &&
        !(uiState.error != null && uiState.emails.isEmpty()) &&
        uiState.filteredEmails.isNotEmpty()
    LaunchedEffect(showingList, compactHeight) {
        if (!showingList || !compactHeight) headerState.animateExpand(collapseSpec)
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .nestedScroll(fabScroll.connection)
                .then(if (compactHeight) Modifier.nestedScroll(headerState.connection) else Modifier),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                if (uiState.isSelectionMode) {
                    val closeLabel = stringResource(R.string.list_selection_close)
                    val selectAllLabel = stringResource(
                        if (uiState.allVisibleSelected) R.string.list_selection_deselect_all else R.string.list_selection_select_all,
                    )
                    TopAppBar(
                        modifier = Modifier.testTag("selection_top_bar"),
                        navigationIcon = {
                            ActionTooltip(label = closeLabel) {
                                IconButton(
                                    onClick = { onExitSelectionMode?.invoke() },
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = closeLabel,
                                    )
                                }
                            }
                        },
                        title = {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.list_selection_count,
                                    uiState.selectedIds.size,
                                    uiState.selectedIds.size,
                                ),
                                style = MaterialTheme.typography.titleLargeEmphasized,
                                modifier = Modifier.politeLiveRegion(),
                            )
                        },
                        actions = {
                            ActionTooltip(label = selectAllLabel) {
                                IconButton(
                                    onClick = { onToggleSelectAllVisible?.invoke() },
                                    enabled = uiState.filteredEmails.isNotEmpty() && !uiState.isBulkUpdating,
                                ) {
                                    Icon(
                                        imageVector = if (uiState.allVisibleSelected) Icons.Filled.Deselect else Icons.Filled.SelectAll,
                                        contentDescription = selectAllLabel,
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    )
                } else {
                    val barTitle: @Composable () -> Unit = {
                        Text(
                            text = stringResource(R.string.email_list_title),
                            style = if (compactHeight) {
                                MaterialTheme.typography.titleLargeEmphasized
                            } else {
                                MaterialTheme.typography.displaySmallEmphasized
                            },
                            modifier = Modifier.screenHeading(),
                        )
                    }
                    // Two pluralized fragments joined by a translatable format, not one string
                    // with two %d: Polish, Russian, Ukrainian and Arabic inflect the noun by
                    // count, and the separator in the resource lets RTL locales reorder them.
                    val barSubtitle: @Composable () -> Unit = {
                        Text(
                            text = stringResource(
                                R.string.list_stats,
                                pluralStringResource(R.plurals.list_stats_active, activeCount, activeCount),
                                pluralStringResource(R.plurals.list_stats_total, totalCount, totalCount),
                            ),
                        )
                    }
                    val barActions: @Composable RowScope.() -> Unit = {
                        val randomLabel = stringResource(R.string.list_random_mask)
                        val workingDescription = stringResource(R.string.state_working)
                        val randomFadeIn = motion.fastEffectsSpec<Float>()
                        val randomScaleIn = motion.fastSpatialSpec<Float>()
                        val randomFadeOut = motion.fastEffectsSpec<Float>()
                        val randomScaleOut = motion.fastSpatialSpec<Float>()
                        ActionTooltip(label = randomLabel) {
                            IconButton(
                                onClick = onRandomMask,
                                enabled = !uiState.isCreatingRandom,
                                modifier = Modifier
                                    .testTag("random_mask_action")
                                    .semantics {
                                        contentDescription = randomLabel
                                        if (uiState.isCreatingRandom) {
                                            stateDescription = workingDescription
                                        }
                                    },
                            ) {
                                AnimatedContent(
                                    targetState = uiState.isCreatingRandom,
                                    transitionSpec = {
                                        (fadeIn(randomFadeIn) + scaleIn(randomScaleIn, initialScale = 0.9f)) togetherWith
                                            (fadeOut(randomFadeOut) + scaleOut(randomScaleOut, targetScale = 0.9f))
                                    },
                                    label = "randomMaskActionIcon",
                                ) { loading ->
                                    if (loading) {
                                        LoadingIndicator(
                                            modifier = Modifier.size(20.dp),
                                            color = LocalContentColor.current,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.Casino,
                                            contentDescription = null,
                                        )
                                    }
                                }
                            }
                        }
                        if (uiState.emails.isNotEmpty() && onEnterSelectionMode != null) {
                            val selectLabel = stringResource(R.string.list_selection_select)
                            ActionTooltip(label = selectLabel) {
                                IconButton(onClick = onEnterSelectionMode) {
                                    Icon(
                                        imageVector = Icons.Filled.Checklist,
                                        contentDescription = selectLabel,
                                    )
                                }
                            }
                        }
                        val sortTooltip = stringResource(R.string.list_sort_title)
                        val sortDescription = stringResource(
                            R.string.list_sort_action_description,
                            stringResource(uiState.sort.field.labelRes),
                            stringResource(uiState.sort.directionLabelRes()),
                        )
                        ActionTooltip(label = sortTooltip) {
                            IconButton(onClick = { sortSheetVisible = true }) {
                                Box(modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        imageVector = Icons.Filled.SwapVert,
                                        contentDescription = sortDescription,
                                        modifier = Modifier.align(Alignment.Center),
                                    )
                                    if (!uiState.sort.isDefault) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(8.dp)
                                                .background(
                                                    color = MaterialTheme.colorScheme.primary,
                                                    shape = CircleShape,
                                                ),
                                        )
                                    }
                                }
                            }
                        }
                        val settingsLabel = stringResource(R.string.email_list_settings)
                        ActionTooltip(label = settingsLabel) {
                            IconButton(onClick = onNavigateToSettings) {
                                Icon(
                                    imageVector = Icons.Filled.Settings,
                                    contentDescription = settingsLabel,
                                )
                            }
                        }
                    }
                    val barColors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    )
                    if (compactHeight) {
                        TopAppBar(
                            title = barTitle,
                            subtitle = barSubtitle,
                            actions = barActions,
                            colors = barColors,
                            scrollBehavior = scrollBehavior,
                        )
                    } else {
                        LargeFlexibleTopAppBar(
                            title = barTitle,
                            subtitle = barSubtitle,
                            actions = barActions,
                            colors = barColors,
                            scrollBehavior = scrollBehavior,
                        )
                    }
                }
            },
            bottomBar = {
                AnimatedVisibility(
                    visible = uiState.isSelectionMode && uiState.selectedIds.isNotEmpty(),
                    enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
                    exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
                ) {
                    BulkActionBar(
                        canEnable = uiState.canBulkEnable,
                        canDisable = uiState.canBulkDisable,
                        canArchive = uiState.canBulkArchive,
                        isUpdating = uiState.isBulkUpdating,
                        isOffline = uiState.cachedAt != null,
                        onEnable = { onBulkEnable?.invoke() },
                        onDisable = { onBulkDisable?.invoke() },
                        onArchive = { onBulkRequestArchive?.invoke() },
                    )
                }
            },
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(bottom = if (uiState.isSelectionMode) 8.dp else 72.dp),
                )
            },
        ) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                Column(modifier = Modifier.fillMaxSize()) {
                // The list is a cached snapshot — say so. Showing masks that
                // may since have been deleted or renamed without marking them
                // stale would quietly misinform.
                var lastCachedAt by remember { mutableStateOf(uiState.cachedAt) }
                if (uiState.cachedAt != null) lastCachedAt = uiState.cachedAt
                // A failed refresh puts an error banner on screen; two stacked banners
                // both explaining the same trouble help nobody, so the error wins.
                AnimatedVisibility(
                    visible = uiState.cachedAt != null && uiState.inlineError == null,
                    enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
                    exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
                ) {
                    lastCachedAt?.let { cachedAt ->
                        OfflineBanner(
                            text = stringResource(
                                R.string.list_offline_cached,
                                RelativeTime.format(context, cachedAt),
                            ),
                            modifier = if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List),
                        )
                    }
                }

                // A manual refresh can fail while the previous good list is
                // still usable. Keep the data on screen, but do not turn the
                // failed request into a silent no-op.
                var lastInlineError by remember { mutableStateOf(uiState.inlineError) }
                if (uiState.inlineError != null) lastInlineError = uiState.inlineError
                AnimatedVisibility(
                    visible = uiState.inlineError != null,
                    enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
                    exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
                ) {
                    lastInlineError?.let { error ->
                        InlineErrorBanner(
                            error = error,
                            onRetry = onRefresh,
                            onReauthenticate = onReauthenticate,
                            onDismiss = onDismissError,
                            modifier = (if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List))
                                .padding(horizontal = ListGutter, vertical = 4.dp),
                        )
                    }
                }

                // Once the app bar collapses, this block takes the bar's scrolled
                // colour and real breathing room, so bar + search + filters read as
                // one header. In landscape the whole block scrolls away with the list.
                val background = MaterialTheme.colorScheme.background
                val scrolledBackground = MaterialTheme.colorScheme.surfaceContainer
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (compactHeight) with(headerState) { Modifier.collapsing() }
                        else Modifier)
                        .then(if (compactHeight) Modifier.draggable(headerState.dragState, Orientation.Vertical) else Modifier)
                        .drawBehind {
                            val headerColor = if (compactHeight) {
                                background
                            } else {
                                lerp(background, scrolledBackground, scrollBehavior.state.collapsedFraction)
                            }
                            drawRect(headerColor)
                        }
                        .padding(top = 12.dp, bottom = 12.dp)
                        .then(if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List)),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val gutterPx = with(LocalDensity.current) { ListGutter.toPx() }
                    SearchField(
                        query = uiState.searchQuery,
                        onQueryChange = onSearchQueryChange,
                        focusRequester = searchFocusRequester,
                        modifier = Modifier.padding(horizontal = ListGutter).onGloballyPositioned { coords ->
                            onTutorialBounds(TutorialTarget.SEARCH, coords.boundsInRoot())
                        },
                    )

                    FilterGroup(
                        selected = uiState.selectedFilter,
                        counts = filterCounts,
                        onSelect = onFilterSelect,
                        modifier = Modifier.onGloballyPositioned { coords ->
                            val full = coords.boundsInRoot()
                            onTutorialBounds(TutorialTarget.FILTER, full.copy(left = full.left + gutterPx, right = full.right - gutterPx))
                        },
                    )

                    // Live region for TalkBack: announces the hit count while searching. Without a
                    // query the filter buttons already carry the counts, so it stays out of the way.
                    // Wait for appliedSearchQuery to be non-blank too so we never flash an unfiltered
                    // count while the first debounced keystroke is still pending.
                    val showResultCount = uiState.emails.isNotEmpty() &&
                        uiState.searchQuery.isNotBlank() &&
                        uiState.appliedSearchQuery.isNotBlank()
                    val resultCountText = if (showResultCount) {
                        val filterMatches = uiState.filteredEmails.size
                        when {
                            uiState.selectedFilter == EmailFilter.ALL -> stringResource(
                                R.string.email_list_result_count,
                                filterMatches,
                                uiState.emails.size,
                            )
                            allMatchesCount == 0 -> stringResource(R.string.email_list_result_count_none)
                            allMatchesCount > filterMatches -> stringResource(
                                R.string.email_list_result_count_other_statuses,
                                filterMatches,
                                stringResource(uiState.selectedFilter.labelRes),
                                allMatchesCount,
                            )
                            else -> stringResource(
                                R.string.email_list_result_count_in_filter,
                                filterMatches,
                                stringResource(uiState.selectedFilter.labelRes),
                            )
                        }
                    } else {
                        null
                    }
                    // Shown by the first keystroke and hidden by the last one: keyboard-driven, so it
                    // appears at once instead of expanding and pushing the list down.
                    if (resultCountText != null) {
                        Text(
                            text = resultCountText,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = ListGutter)
                                .politeLiveRegion(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.End,
                        )
                    }
                }

                val listMode = when {
                    uiState.isLoading && uiState.emails.isEmpty() -> ListContentMode.LOADING
                    uiState.error != null && uiState.emails.isEmpty() -> ListContentMode.ERROR
                    uiState.filteredEmails.isEmpty() && uiState.emails.isEmpty() -> ListContentMode.EMPTY
                    uiState.filteredEmails.isEmpty() -> ListContentMode.NO_MATCHES
                    else -> ListContentMode.LIST
                }
                var lastFullError by remember { mutableStateOf(uiState.error) }
                if (uiState.error != null) lastFullError = uiState.error

                AnimatedContent(
                    targetState = listMode,
                    transitionSpec = {
                        // A query reaching zero hits, or leaving zero, is a keystroke: no screen-level
                        // transition between the list and "no matches". Loading, error and empty keep theirs.
                        if (initialState in TypingModes && targetState in TypingModes) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            (fadeIn(enterEffects) +
                                slideInVertically(stateEnterOffset) { it / 16 } +
                                scaleIn(stateEnterScale, initialScale = 0.96f)) togetherWith
                                (fadeOut(exitEffects) + scaleOut(stateExitScale, targetScale = 0.96f))
                        }
                    },
                    label = "listState",
                    modifier = Modifier.fillMaxSize(),
                ) { mode ->
                    when (mode) {
                        ListContentMode.LOADING -> {
                            Column(Modifier.fillMaxSize()) {
                                demoBanner()
                                LoadingShimmer(
                                    loadingDescription = stringResource(R.string.state_working),
                                )
                            }
                        }

                        ListContentMode.ERROR -> {
                            Column(Modifier.fillMaxSize()) {
                                demoBanner()
                                lastFullError?.let { error ->
                                    ErrorState(
                                        title = R.string.error_load_emails,
                                        error = error,
                                        onRetry = onRefresh,
                                        onReauthenticate = onReauthenticate,
                                    )
                                }
                            }
                        }

                        ListContentMode.EMPTY -> {
                            // Masks exist check handled in listMode; here the account has 0 masks.
                            Column(Modifier.fillMaxSize()) {
                                demoBanner()
                                EmptyBlock()
                            }
                        }

                        ListContentMode.NO_MATCHES -> {
                            // Masks exist but none match the search/filter → don't
                            // show the "create your first mask" empty state, which
                            // wrongly implies the account is empty.
                            Column(Modifier.fillMaxSize()) {
                                demoBanner()
                                NoMatchesBlock(
                                    hasQuery = uiState.appliedSearchQuery.isNotBlank(),
                                    onClearSearch = { onSearchQueryChange("") },
                                    query = uiState.searchQuery,
                                    onCreateForQuery = onNavigateToCreateForQuery,
                                    selectedFilter = uiState.selectedFilter,
                                    allMatchesCount = allMatchesCount,
                                    onShowAll = { onFilterSelect(EmailFilter.ALL) },
                                )
                            }
                        }

                        ListContentMode.LIST -> {
                            MaskList(
                                uiState = uiState,
                                listState = listState,
                                highlightEmail = highlightEmail,
                                onRefresh = onRefresh,
                                onRowOpen = onRowOpen,
                                onRowCopy = onRowCopy,
                                onTutorialBounds = onTutorialBounds,
                                demoBanner = demoBanner,
                                selectedEmailId = selectedEmailId,
                                inPane = inPane,
                                onRowLongClick = onRowLongClick,
                                onRowToggleSelection = onRowToggleSelection,
                                onRowToggleState = onRowToggleState,
                                onRowRequestArchive = onRowRequestArchive,
                            )
                        }
                    }
                }
            }
            if (isCreatingQuickMask) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .testTag("quick_mask_progress"),
                )
            }
        }
        }

        if (!uiState.isSelectionMode) {
            CreateFab(
                extended = fabExtended,
                onNewMask = onNavigateToCreate,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(16.dp)
                    .onGloballyPositioned { coords ->
                        onTutorialBounds(TutorialTarget.CREATE_FAB, coords.boundsInRoot())
                    },
            )
        }

        if (sortSheetVisible) {
            SortMasksBottomSheet(
                sort = uiState.sort,
                onSelectField = onSortFieldSelect,
                onSelectDirection = onSortDirectionSelect,
                onDismiss = { sortSheetVisible = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BulkActionBar(
    canEnable: Boolean,
    canDisable: Boolean,
    canArchive: Boolean,
    isUpdating: Boolean,
    isOffline: Boolean,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enableText = stringResource(R.string.list_bulk_enable)
    val disableText = stringResource(R.string.list_bulk_disable)
    val archiveText = stringResource(R.string.email_detail_delete_confirm)
    val enableEnabled = canEnable && !isUpdating && !isOffline
    val disableEnabled = canDisable && !isUpdating && !isOffline
    val archiveEnabled = canArchive && !isUpdating && !isOffline

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bulk_action_bar"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            if (isUpdating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (isOffline) {
                Text(
                    text = stringResource(R.string.list_bulk_offline_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .testTag("bulk_offline_hint"),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                ButtonGroup(
                    overflowIndicator = { menuState ->
                        ButtonGroupDefaults.OverflowIndicator(
                            menuState = menuState,
                            modifier = Modifier.testTag("bulk_action_overflow"),
                        )
                    },
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                ) {
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onEnable,
                            enabled = enableEnabled,
                            interactionSource = source,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(enableText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(enableText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                )
                            },
                            enabled = enableEnabled,
                            onClick = {
                                state.dismiss()
                                onEnable()
                            },
                        )
                    },
                )
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onDisable,
                            enabled = disableEnabled,
                            interactionSource = source,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Block,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(disableText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(disableText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Block,
                                    contentDescription = null,
                                )
                            },
                            enabled = disableEnabled,
                            onClick = {
                                state.dismiss()
                                onDisable()
                            },
                        )
                    },
                )
                customItem(
                    buttonGroupContent = {
                        val source = remember { MutableInteractionSource() }
                        TextButton(
                            onClick = onArchive,
                            enabled = archiveEnabled,
                            interactionSource = source,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .animateWidth(source),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(archiveText, maxLines = 1, softWrap = false)
                        }
                    },
                    menuContent = { state ->
                        DropdownMenuItem(
                            text = { Text(archiveText) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Archive,
                                    contentDescription = null,
                                )
                            },
                            colors = MenuDefaults.itemColors(
                                textColor = MaterialTheme.colorScheme.error,
                                leadingIconColor = MaterialTheme.colorScheme.error,
                            ),
                            enabled = archiveEnabled,
                            onClick = {
                                state.dismiss()
                                onArchive()
                            },
                        )
                    },
                )
                }
            }
        }
    }
}

private enum class BulkUndoKind {
    ARCHIVED,
    ENABLED,
    DISABLED,
}

private data class PendingBulkUndo(
    val kind: BulkUndoKind,
    val previousStates: HashMap<String, EmailState>,
    val delivery: String = UUID.randomUUID().toString(),
) : Serializable

private enum class ListContentMode { LOADING, ERROR, EMPTY, NO_MATCHES, LIST }

/** Modes a search query moves between keystroke by keystroke. */
private val TypingModes = setOf(ListContentMode.LIST, ListContentMode.NO_MATCHES)

/** Settle margin so the on-resume refetch does not start mid screen transition. */
private const val RESUME_REFRESH_DELAY_MS = 250L

private const val HIGHLIGHT_GIVE_UP_MS = 10_000L
