package com.fastmask.ui.list

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.ErrorState
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun ListContentSwitcher(
    uiState: MaskedEmailListUiState,
    searchQueryFlow: StateFlow<String>,
    nowSecFlow: StateFlow<Long>,
    listState: LazyListState,
    displayOptions: ListDisplayOptions,
    queryActions: ListQueryActions,
    rowActions: ListRowActions,
    chromeActions: ListChromeActions,
    demoBanner: @Composable () -> Unit,
    workflowTipCard: @Composable () -> Unit = {},
) {
    val motion = MaterialTheme.motionScheme
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val stateEnterOffset = motion.defaultSpatialSpec<IntOffset>()
    val stateEnterScale = motion.defaultSpatialSpec<Float>()
    val stateExitScale = motion.fastSpatialSpec<Float>()

    val allMatchesCount = uiState.filterCounts[EmailFilter.ALL] ?: 0
    val listMode = uiState.contentMode()
    var lastFullError by remember(uiState.accountGeneration) { mutableStateOf(uiState.error) }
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
                            onRetry = chromeActions.onRefresh,
                            onReauthenticate = chromeActions.onReauthenticate,
                        )
                    }
                }
            }

            ListContentMode.EMPTY -> {
                // Masks exist check handled in listMode; here the account has 0 masks.
                Column(Modifier.fillMaxSize()) {
                    demoBanner()
                    Box(
                        modifier = if (displayOptions.inPane) Modifier else Modifier.readableWidth(ContentWidth.List),
                    ) {
                        workflowTipCard()
                    }
                    EmptyBlock(
                        onCreateMask = chromeActions.onNavigateToCreate,
                        onRandomMask = chromeActions.onRandomMask,
                        isCreatingRandom = uiState.isCreatingRandom,
                    )
                }
            }

            ListContentMode.NO_MATCHES -> {
                // Masks exist but none match the search/filter → don't
                // show the "create your first mask" empty state, which
                // wrongly implies the account is empty.
                val searchQuery by searchQueryFlow.collectAsStateWithLifecycle()
                Column(Modifier.fillMaxSize()) {
                    demoBanner()
                    NoMatchesBlock(
                        hasQuery = uiState.appliedSearchQuery.isNotBlank(),
                        onClearSearch = { queryActions.onSearchQueryChange("") },
                        query = searchQuery,
                        onCreateForQuery = chromeActions.onNavigateToCreateForQuery,
                        selectedFilter = uiState.selectedFilter,
                        allMatchesCount = allMatchesCount,
                        onShowAll = { queryActions.onFilterSelect(EmailFilter.ALL) },
                    )
                }
            }

            ListContentMode.LIST -> {
                val nowSecState = nowSecFlow.collectAsStateWithLifecycle()
                val nowSecProvider = remember(nowSecState) { { nowSecState.value } }
                val maskListState = remember(
                    uiState.isLoading,
                    uiState.sections,
                    uiState.pinnedIds,
                    uiState.pendingMutationIds,
                    uiState.selectedIds,
                    uiState.isSelectionMode,
                    uiState.rowTapAction,
                    uiState.swipeStartToEnd,
                    uiState.swipeEndToStart,
                    uiState.visibleRowMetadata,
                    uiState.appliedSearchQuery,
                ) {
                    MaskListState(
                        isLoading = uiState.isLoading,
                        sections = uiState.sections,
                        pinnedIds = uiState.pinnedIds,
                        pendingMutationIds = uiState.pendingMutationIds,
                        selectedIds = uiState.selectedIds,
                        isSelectionMode = uiState.isSelectionMode,
                        rowTapAction = uiState.rowTapAction,
                        swipeStartToEnd = uiState.swipeStartToEnd,
                        swipeEndToStart = uiState.swipeEndToStart,
                        visibleRowMetadata = uiState.visibleRowMetadata,
                        appliedSearchQuery = uiState.appliedSearchQuery,
                        isSearching = uiState.appliedSearchQuery.isNotBlank(),
                    )
                }
                MaskList(
                    state = maskListState,
                    nowSecProvider = nowSecProvider,
                    listState = listState,
                    highlightEmail = displayOptions.highlightEmail,
                    onRefresh = chromeActions.onRefresh,
                    onRowOpen = rowActions.onOpen,
                    onRowCopy = rowActions.onCopy,
                    onTutorialBounds = chromeActions.onTutorialBounds,
                    demoBanner = demoBanner,
                    workflowTipCard = workflowTipCard,
                    selectedEmailId = displayOptions.selectedEmailId,
                    inPane = displayOptions.inPane,
                    onRowLongClick = rowActions.onLongClick,
                    onRowToggleSelection = rowActions.onToggleSelection,
                    onRowTogglePin = rowActions.onTogglePin,
                    onRowToggleState = rowActions.onToggleState,
                    onRowRequestArchive = rowActions.onRequestArchive,
                    onRowPresent = rowActions.onPresent,
                )
            }
        }
    }
}

internal enum class ListContentMode { LOADING, ERROR, EMPTY, NO_MATCHES, LIST }

internal fun MaskedEmailListUiState.contentMode(): ListContentMode = when {
    isLoading && emails.isEmpty() -> ListContentMode.LOADING
    error != null && emails.isEmpty() -> ListContentMode.ERROR
    filteredEmails.isEmpty() && emails.isEmpty() -> ListContentMode.EMPTY
    filteredEmails.isEmpty() -> ListContentMode.NO_MATCHES
    else -> ListContentMode.LIST
}

/** Modes a search query moves between keystroke by keystroke. */
private val TypingModes = setOf(ListContentMode.LIST, ListContentMode.NO_MATCHES)
