package com.fastmask.ui.list

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.ui.common.isCompactHeight
import com.fastmask.ui.components.DemoBannerContent
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.components.ShareToFastMaskBottomSheet
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.io.Serializable
import java.time.Instant

@Composable
fun MaskedEmailListScreen(
    onNavigateToCreate: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToSettings: () -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    onNavigateToSettingsSection: (SettingsSectionFocus) -> Unit = { onNavigateToSettings() },
    pendingResult: ListResult? = null,
    onResultConsumed: (ListResult) -> Unit = {},
    pendingHygieneAudit: Boolean = false,
    onHygieneAuditConsumed: () -> Unit = {},
    quickMaskPostUnlockState: QuickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
    onQuickMaskPostUnlockStateConsumed: (QuickMaskPostUnlockState) -> Boolean = { true },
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
    val session by viewModel.session.collectAsStateWithLifecycle()
    val accountGeneration by viewModel.accountGeneration.collectAsStateWithLifecycle()
    val tutorialCompleted by viewModel.tutorialCompleted.collectAsStateWithLifecycle()
    val accountOnboarding by viewModel.accountOnboarding.collectAsStateWithLifecycle()
    val accountOwner = viewModel.currentAccountOwner()
    val processNonce = LocalAccountSessionProcessNonce.current
    val uiStateMatchesAccount = uiState.accountGeneration == accountGeneration &&
        viewModel.currentAccountGeneration() == accountGeneration
    val effectiveUiState = remember(uiState, uiStateMatchesAccount, accountGeneration, session) {
        if (uiStateMatchesAccount) {
            uiState
        } else {
            uiState.resetForGeneration(
                generation = accountGeneration,
                isLoading = session != Session.SIGNED_OUT,
            ).copy(pendingMutationIds = emptySet())
        }
    }
    LaunchedEffect(accountGeneration) {
        viewModel.syncAccountGenerationIfNeeded(accountGeneration)
    }
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val hygieneSnackbarHostState = remember { SnackbarHostState() }
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val localSearchFocus = remember { FocusRequester() }
    val effectiveSearchFocus = searchFocusRequester ?: localSearchFocus

    val currentOnNavigateToSettingsSection by rememberUpdatedState(onNavigateToSettingsSection)
    val onNavigateToQuickAccess = remember {
        { currentOnNavigateToSettingsSection(SettingsSectionFocus.QUICK_ACCESS) }
    }
    val snackbarCoordinator = rememberListSnackbarCoordinator(
        viewModel = viewModel,
        uiState = effectiveUiState,
        session = session,
        accountGeneration = accountGeneration,
        accountOnboarding = accountOnboarding,
        snackbarHostState = snackbarHostState,
        hygieneSnackbarHostState = hygieneSnackbarHostState,
        hygieneSheetVisible = effectiveUiState.hygieneSheetVisible,
        listState = listState,
        pendingResult = pendingResult,
        onResultConsumed = onResultConsumed,
        quickMaskPostUnlockState = quickMaskPostUnlockState,
        onQuickMaskPostUnlockStateConsumed = onQuickMaskPostUnlockStateConsumed,
        onNavigateToQuickAccess = onNavigateToQuickAccess,
        onRandomCreated = onRandomCreated,
        onMaskArchived = onMaskArchived,
        onMasksArchived = onMasksArchived,
    )

    var presentedMask by rememberSaveable { mutableStateOf<PresentedMaskBinding?>(null) }
    var shareGuidanceSheetVisible by rememberSaveable { mutableStateOf(false) }
    val renderedBinding = RenderedAccountBinding(
        session = session,
        accountGeneration = accountGeneration,
        accountOwner = accountOwner,
        processNonce = processNonce,
    )
    LaunchedEffect(renderedBinding) {
        val current = presentedMask
        if (current != null && !current.matches(renderedBinding)) {
            presentedMask = null
        }
        if (renderedBinding.session != Session.ACCOUNT) {
            shareGuidanceSheetVisible = false
        }
    }
    val activePresentedEmailId = presentedMask
        ?.takeIf { it.matches(renderedBinding) }
        ?.emailId
    val presentedEmail = remember(activePresentedEmailId, effectiveUiState.emails) {
        activePresentedEmailId?.let { id -> effectiveUiState.emails.firstOrNull { it.id == id } }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.onScreenResumed()
            delay(RESUME_REFRESH_DELAY_MS)
            viewModel.refreshIfStale()
        }
    }

    val dialogsAndTutorial = rememberListDialogsAndTutorialState(
        uiState = effectiveUiState,
        session = session,
        tutorialCompleted = tutorialCompleted,
    )

    val callbacks = rememberAccountBoundListCallbacks(
        viewModel = viewModel,
        renderedBinding = renderedBinding,
        currentProcessNonceValue = processNonce,
        snackbarCoordinator = snackbarCoordinator,
        dialogsAndTutorial = dialogsAndTutorial,
        onNavigateToDetail = onNavigateToDetail,
        inPane = inPane,
        onPresentMask = { binding -> presentedMask = binding },
    )
    LaunchedEffect(pendingHygieneAudit, uiStateMatchesAccount) {
        if (pendingHygieneAudit && uiStateMatchesAccount) {
            callbacks.onOpenHygieneSheet()
            onHygieneAuditConsumed()
        }
    }

    val onSearchQueryChange = remember(viewModel) { viewModel::onSearchQueryChange }
    val onClearSearch = remember(viewModel) { { viewModel.onSearchQueryChange("") } }
    val onFilterSelect = remember(viewModel, haptic) {
        { filter: EmailFilter ->
            haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
            viewModel.onFilterChange(filter)
        }
    }
    val onSortFieldSelect = remember(viewModel) { viewModel::onSortFieldChange }
    val onSortDirectionSelect = remember(viewModel) { viewModel::onSortDirectionChange }
    val onCompleteTutorial = remember(viewModel) { viewModel::markTutorialCompleted }
    val onRefresh = remember(viewModel) { viewModel::loadMaskedEmails }
    val onTutorialBounds = remember(dialogsAndTutorial) { dialogsAndTutorial::recordTutorialBounds }
    val isDemo = session.isDemo
    val demoBanner: @Composable () -> Unit = remember(isDemo, onSignInFromBanner, haptic) {
        {
            if (isDemo) {
                DemoBannerContent(
                    onSignInClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        onSignInFromBanner()
                    },
                    modifier = Modifier.padding(horizontal = ListGutter),
                )
            }
        }
    }
    val showWorkflowTip = shouldShowWorkflowTip(
        session = session,
        accountOnboarding = accountOnboarding,
        isSelectionMode = effectiveUiState.isSelectionMode,
    )
    val currentTip = WorkflowTip.at(accountOnboarding.tipIndex)
    val presentableMask = remember(effectiveUiState.filteredEmails, effectiveUiState.emails) {
        effectiveUiState.filteredEmails.firstOrNull() ?: effectiveUiState.emails.firstOrNull()
    }
    val firstNonDeletedMask = remember(effectiveUiState.filteredEmails, effectiveUiState.emails) {
        effectiveUiState.filteredEmails.firstOrNull { it.state != EmailState.DELETED }
            ?: effectiveUiState.emails.firstOrNull { it.state != EmailState.DELETED }
    }
    val workflowTipCard: @Composable () -> Unit = {
        val reducedMotion = LocalReducedMotion.current
        val motion = MaterialTheme.motionScheme
        val expandSpatial = motion.defaultSpatialSpec<IntSize>()
        val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
        val enterEffects = motion.defaultEffectsSpec<Float>()
        val exitEffects = motion.fastEffectsSpec<Float>()
        AnimatedVisibility(
            visible = showWorkflowTip,
            enter = if (reducedMotion) {
                EnterTransition.None
            } else {
                expandVertically(expandSpatial) + fadeIn(enterEffects)
            },
            exit = if (reducedMotion) {
                ExitTransition.None
            } else {
                shrinkVertically(shrinkSpatial) + fadeOut(exitEffects)
            },
            label = "workflowTipVisibility",
        ) {
            val tipAction: (() -> Unit)? = when (currentTip) {
                WorkflowTip.QUICK_ACCESS -> {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.QUICK_ACCESS) }
                }
                WorkflowTip.SHARE_TO_FASTMASK -> {
                    { shareGuidanceSheetVisible = true }
                }
                WorkflowTip.SWIPE_ACTIONS -> {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.APPEARANCE) }
                }
                WorkflowTip.HYGIENE_AUDIT -> callbacks.onOpenHygieneSheet
                WorkflowTip.WATCH_ALERTS -> if (effectiveUiState.watchedCount == 0 && firstNonDeletedMask != null) {
                    { callbacks.rowActions.onOpen(firstNonDeletedMask) }
                } else {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.WATCH_ALERTS) }
                }
                WorkflowTip.QR_PRESENTATION -> presentableMask?.let { mask -> { callbacks.rowActions.onPresent?.invoke(mask) } }
                WorkflowTip.ROTATE_MASK -> firstNonDeletedMask?.let { mask -> { callbacks.rowActions.onOpen(mask) } }
            }
            WorkflowTipCard(
                tip = currentTip,
                stepNumber = currentTip.ordinal + 1,
                totalSteps = WorkflowTip.entries.size,
                onActionClick = tipAction,
                onNextTip = callbacks.onNextWorkflowTip,
                onDismiss = callbacks.onDismissWorkflowTips,
            )
        }
    }
    val hygieneBanner: @Composable () -> Unit = {
        val nowSec by viewModel.nowSec.collectAsStateWithLifecycle()
        val isSearching by remember(viewModel.searchQuery) {
            viewModel.searchQuery.map { it.isNotBlank() }
        }.collectAsStateWithLifecycle(initialValue = effectiveUiState.appliedSearchQuery.isNotBlank())
        val nowMillis = remember(nowSec, accountOnboarding, effectiveUiState.hygieneSummary) {
            viewModel.clockMillis()
        }
        val showHygieneBanner = shouldShowHygieneBanner(
            session = session,
            hygieneSummary = effectiveUiState.hygieneSummary,
            accountOnboarding = accountOnboarding,
            showWorkflowTip = showWorkflowTip,
            isSelectionMode = effectiveUiState.isSelectionMode,
            isSearching = isSearching || effectiveUiState.appliedSearchQuery.isNotBlank(),
            nowMillis = nowMillis,
        )
        val reducedMotion = LocalReducedMotion.current
        val motion = MaterialTheme.motionScheme
        val expandSpatial = motion.defaultSpatialSpec<IntSize>()
        val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
        val enterEffects = motion.defaultEffectsSpec<Float>()
        val exitEffects = motion.fastEffectsSpec<Float>()
        var lastDisplayedCount by remember { mutableIntStateOf(effectiveUiState.hygieneSummary.totalFlaggedCount) }
        if (showHygieneBanner && effectiveUiState.hygieneSummary.totalFlaggedCount > 0) {
            lastDisplayedCount = effectiveUiState.hygieneSummary.totalFlaggedCount
        }
        AnimatedVisibility(
            visible = showHygieneBanner,
            enter = if (reducedMotion) {
                EnterTransition.None
            } else {
                expandVertically(expandSpatial) + fadeIn(enterEffects)
            },
            exit = if (reducedMotion) {
                ExitTransition.None
            } else {
                shrinkVertically(shrinkSpatial) + fadeOut(exitEffects)
            },
            label = "hygieneBannerVisibility",
        ) {
            val isInteractive = showHygieneBanner && transition.targetState == EnterExitState.Visible
            val displayedCount = lastDisplayedCount.coerceAtLeast(1)
            val onReview = remember(callbacks, isInteractive) {
                {
                    if (isInteractive) {
                        callbacks.onOpenHygieneSheet()
                    }
                }
            }
            val onDismiss = remember(callbacks, isInteractive, displayedCount) {
                {
                    if (isInteractive) {
                        callbacks.onDismissHygieneBanner(displayedCount)
                    }
                }
            }
            HygieneBanner(
                totalFlaggedCount = displayedCount,
                onReview = onReview,
                onDismiss = onDismiss,
                enabled = isInteractive,
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .listKeyShortcuts(
                inPane = inPane,
                isSelectionMode = effectiveUiState.isSelectionMode,
                searchQueryFlow = viewModel.searchQuery,
                searchFocusRequester = effectiveSearchFocus,
                focusManager = focusManager,
                onNavigateToCreate = onNavigateToCreate,
                onExitSelectionMode = callbacks.selectionActions.onExitSelectionMode ?: viewModel::exitSelectionMode,
                onClearSearch = onClearSearch,
            ),
    ) {
        MaskedEmailListContent(
            uiState = effectiveUiState,
            searchQueryFlow = viewModel.searchQuery,
            nowSecFlow = viewModel.nowSec,
            snackbarHostState = snackbarHostState,
            hygieneSnackbarHostState = hygieneSnackbarHostState,
            listState = listState,
            displayOptions = ListDisplayOptions(
                highlightEmail = snackbarCoordinator.highlightEmail,
                isCreatingQuickMask = quickMaskPostUnlockState is QuickMaskPostUnlockState.Creating,
                selectedEmailId = selectedEmailId,
                inPane = inPane,
                searchFocusRequester = effectiveSearchFocus,
            ),
            queryActions = ListQueryActions(
                onSearchQueryChange = onSearchQueryChange,
                onFilterSelect = onFilterSelect,
                onSortFieldSelect = onSortFieldSelect,
                onSortDirectionSelect = onSortDirectionSelect,
            ),
            rowActions = callbacks.rowActions,
            selectionActions = callbacks.selectionActions,
            chromeActions = ListChromeActions(
                onReauthenticate = onReauthenticate,
                onRefresh = onRefresh,
                onDismissError = callbacks.onDismissError,
                onNavigateToCreate = onNavigateToCreate,
                onNavigateToCreateForQuery = onNavigateToCreateForQuery,
                onRandomMask = callbacks.onRandomMask,
                onDismissHygieneSheet = callbacks.onDismissHygieneSheet,
                onSelectHygieneBucket = callbacks.onSelectHygieneBucket,
                onOpenHygieneMask = callbacks.onOpenHygieneMask,
                onNavigateToSettings = onNavigateToSettings,
                onTutorialBounds = onTutorialBounds,
            ),
            demoBanner = demoBanner,
            workflowTipCard = workflowTipCard,
            hygieneBanner = hygieneBanner,
        )

        ListDialogsAndTutorial(
            state = dialogsAndTutorial,
            uiState = effectiveUiState,
            onBulkArchiveSelected = callbacks.onBulkArchiveSelected,
            onCompleteTutorial = onCompleteTutorial,
        )

        if (presentedEmail != null) {
            MaskPresentationDialog(
                email = presentedEmail,
                onCopyEmail = { callbacks.rowActions.onCopy(presentedEmail) },
                onDismiss = { presentedMask = null },
            )
        }

        ShareToFastMaskBottomSheet(
            visible = shareGuidanceSheetVisible,
            onDismiss = { shareGuidanceSheetVisible = false },
        )
    }
}

@Composable
internal fun MaskedEmailListContent(
    uiState: MaskedEmailListUiState,
    modifier: Modifier = Modifier,
    searchQueryFlow: StateFlow<String> = remember(uiState.appliedSearchQuery) { MutableStateFlow(uiState.appliedSearchQuery) },
    nowSecFlow: StateFlow<Long> = remember { MutableStateFlow(Instant.now().epochSecond) },
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    hygieneSnackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    listState: LazyListState = rememberLazyListState(),
    displayOptions: ListDisplayOptions = ListDisplayOptions(),
    queryActions: ListQueryActions = ListQueryActions(),
    rowActions: ListRowActions = ListRowActions(),
    selectionActions: ListSelectionActions = ListSelectionActions(),
    chromeActions: ListChromeActions = ListChromeActions(),
    demoBanner: @Composable () -> Unit = {},
    workflowTipCard: @Composable () -> Unit = {},
    hygieneBanner: @Composable () -> Unit = {},
) {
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

    val searchQueryState = searchQueryFlow.collectAsStateWithLifecycle()
    val showQueryControls by remember(uiState.showQueryControls, searchQueryState) {
        derivedStateOf {
            uiState.showQueryControls || searchQueryState.value.isNotBlank()
        }
    }

    var sortSheetVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isSelectionMode, showQueryControls) {
        if (uiState.isSelectionMode || !showQueryControls) {
            sortSheetVisible = false
        }
        if (uiState.isSelectionMode && uiState.hygieneSheetVisible) {
            chromeActions.onDismissHygieneSheet()
        }
    }
    BackHandler(enabled = uiState.isSelectionMode) {
        selectionActions.onExitSelectionMode?.invoke()
    }

    val collapseSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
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
                ListTopBar(
                    uiState = uiState,
                    showQueryControls = showQueryControls,
                    compactHeight = compactHeight,
                    scrollBehavior = scrollBehavior,
                    selectionActions = selectionActions,
                    onRandomMask = chromeActions.onRandomMask,
                    onOpenSortSheet = { sortSheetVisible = true },
                    onNavigateToSettings = chromeActions.onNavigateToSettings,
                )
            },
            bottomBar = {
                ListBulkActionBar(uiState = uiState, selectionActions = selectionActions)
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
                    ListSearchFilterHeader(
                        uiState = uiState,
                        showQueryControls = showQueryControls,
                        searchQueryFlow = searchQueryFlow,
                        compactHeight = compactHeight,
                        inPane = displayOptions.inPane,
                        scrollBehavior = scrollBehavior,
                        headerState = headerState,
                        searchFocusRequester = displayOptions.searchFocusRequester,
                        queryActions = queryActions,
                        chromeActions = chromeActions,
                    )
                    ListContentSwitcher(
                        uiState = uiState,
                        searchQueryFlow = searchQueryFlow,
                        nowSecFlow = nowSecFlow,
                        listState = listState,
                        displayOptions = displayOptions,
                        queryActions = queryActions,
                        rowActions = rowActions,
                        chromeActions = chromeActions,
                        demoBanner = demoBanner,
                        workflowTipCard = workflowTipCard,
                        hygieneBanner = hygieneBanner,
                    )
                }
                if (displayOptions.isCreatingQuickMask) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .testTag("quick_mask_progress"),
                    )
                }
            }
        }

        ListFabAndSortOverlay(
            uiState = uiState,
            fabExtended = fabExtended,
            sortSheetVisible = sortSheetVisible,
            onDismissSortSheet = { sortSheetVisible = false },
            hygieneSheetVisible = uiState.hygieneSheetVisible,
            onDismissHygieneSheet = chromeActions.onDismissHygieneSheet,
            hygieneSnackbarHostState = hygieneSnackbarHostState,
            queryActions = queryActions,
            rowActions = rowActions,
            selectionActions = selectionActions,
            chromeActions = chromeActions,
        )
    }
}

internal fun shouldShowWorkflowTip(
    session: Session,
    accountOnboarding: AccountOnboardingState,
    isSelectionMode: Boolean,
): Boolean = session == Session.ACCOUNT &&
    !accountOnboarding.tipsDismissed &&
    !isSelectionMode

internal fun shouldShowHygieneBanner(
    session: Session,
    hygieneSummary: MaskHygieneSummary,
    accountOnboarding: AccountOnboardingState,
    showWorkflowTip: Boolean,
    isSelectionMode: Boolean,
    isSearching: Boolean,
    nowMillis: Long,
): Boolean {
    if (session == Session.SIGNED_OUT) return false
    if (!hygieneSummary.hasFindings) return false
    if (showWorkflowTip) return false
    if (isSelectionMode) return false
    if (isSearching) return false

    val dismissedCount = accountOnboarding.hygieneBannerDismissedCount
    val dismissedAtMillis = accountOnboarding.hygieneBannerDismissedAtMillis
    if (dismissedCount != null && dismissedAtMillis != null) {
        val hasNewFindings = hygieneSummary.totalFlaggedCount > dismissedCount
        val cooldownElapsed = nowMillis - dismissedAtMillis >= AccountOnboardingState.HYGIENE_BANNER_COOLDOWN_MS
        if (!hasNewFindings && !cooldownElapsed) {
            return false
        }
    }
    return true
}

/** Settle margin so the on-resume refetch does not start mid screen transition. */
private const val RESUME_REFRESH_DELAY_MS = 250L

internal data class RenderedAccountBinding(
    val session: Session,
    val accountGeneration: Long,
    val accountOwner: String?,
    val processNonce: String,
)

@Stable
internal class AccountBoundListCallbacks(
    val canDispatchAccountAction: () -> Boolean,
    val rowActions: ListRowActions,
    val selectionActions: ListSelectionActions,
    val onBulkArchiveSelected: () -> Unit,
    val onRandomMask: () -> Unit,
    val onOpenHygieneSheet: () -> Unit,
    val onDismissHygieneSheet: () -> Unit,
    val onSelectHygieneBucket: (MaskHygieneBucket) -> Unit,
    val onOpenHygieneMask: (MaskedEmail) -> Unit,
    val onNextWorkflowTip: () -> Unit,
    val onDismissWorkflowTips: () -> Unit,
    val onDismissHygieneBanner: (Int) -> Unit,
    val onDismissError: () -> Unit,
)

@Composable
internal fun rememberAccountBoundListCallbacks(
    viewModel: MaskedEmailListViewModel,
    renderedBinding: RenderedAccountBinding,
    currentProcessNonceValue: String,
    snackbarCoordinator: ListSnackbarState,
    dialogsAndTutorial: ListDialogsAndTutorialState,
    onNavigateToDetail: (String) -> Unit,
    inPane: Boolean,
    onPresentMask: (PresentedMaskBinding) -> Unit,
): AccountBoundListCallbacks {
    // Capture immutable render-time binding values (not delegated Compose State) so stale
    // callbacks invoked after an account switch cannot read the new account's generation/session.
    val currentOnNavigateToDetail by rememberUpdatedState(onNavigateToDetail)
    val currentInPane by rememberUpdatedState(inPane)
    val currentProcessNonce by rememberUpdatedState(currentProcessNonceValue)
    val currentOnPresentMask by rememberUpdatedState(onPresentMask)
    val canDispatchAccountAction = remember(viewModel, renderedBinding) {
        {
            viewModel.matchesCurrentAccountBinding(
                expectedSession = renderedBinding.session,
                expectedGeneration = renderedBinding.accountGeneration,
                expectedOwner = renderedBinding.accountOwner,
            ) &&
                renderedBinding.processNonce == currentProcessNonce &&
                viewModel.uiState.value.accountGeneration == renderedBinding.accountGeneration
        }
    }
    val onRowOpen = remember(canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                currentOnNavigateToDetail(email.id)
            }
        }
    }
    val onRowCopy = remember(canDispatchAccountAction, snackbarCoordinator) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                snackbarCoordinator.onRowCopy(email)
            } else {
                false
            }
        }
    }
    val onRowPresent = remember(canDispatchAccountAction, renderedBinding) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                currentOnPresentMask(
                    PresentedMaskBinding(
                        emailId = email.id,
                        session = renderedBinding.session,
                        accountGeneration = renderedBinding.accountGeneration,
                        accountOwner = renderedBinding.accountOwner,
                        processNonce = renderedBinding.processNonce,
                    ),
                )
            }
        }
    }
    val onRowLongClick = remember(viewModel, canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.enterSelectionMode(email.id)
            }
        }
    }
    val onRowToggleSelection = remember(viewModel, canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.toggleSelection(email.id)
            }
        }
    }
    val onRowTogglePin = remember(viewModel, canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.togglePin(email)
            }
        }
    }
    val onRowToggleState = remember(viewModel, canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.toggleMaskState(email)
            }
        }
    }
    val onRowRequestArchive = remember(viewModel, canDispatchAccountAction) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.archiveMask(email)
            }
        }
    }
    val onExitSelectionMode = remember(viewModel) { viewModel::exitSelectionMode }
    val onToggleSelectAllVisible = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.toggleSelectAllVisible()
            }
        }
    }
    val onBulkPin = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.bulkPinSelected()
            }
        }
    }
    val onBulkUnpin = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.bulkUnpinSelected()
            }
        }
    }
    val onBulkEnable = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.bulkEnableSelected()
            }
        }
    }
    val onBulkDisable = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.bulkDisableSelected()
            }
        }
    }
    val onBulkDisableMasks = remember(viewModel, canDispatchAccountAction) {
        { ids: Set<String> ->
            if (canDispatchAccountAction()) {
                viewModel.bulkDisableMasks(ids)
            }
        }
    }
    val onBulkArchiveMasks = remember(viewModel, canDispatchAccountAction) {
        { ids: Set<String> ->
            if (canDispatchAccountAction()) {
                viewModel.bulkArchiveMasks(ids)
            }
        }
    }
    val onBulkDeleteMasks = remember(viewModel, canDispatchAccountAction) {
        { ids: Set<String> ->
            if (canDispatchAccountAction()) {
                viewModel.bulkDestroyMasks(ids)
            }
        }
    }
    val onBulkArchiveSelected = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.bulkArchiveSelected()
            }
        }
    }
    val onBulkRequestArchive = remember(viewModel, dialogsAndTutorial, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                val targets = viewModel.uiState.value.selectedEmails.filter { it.state != EmailState.DELETED }
                when {
                    targets.isEmpty() -> Unit
                    targets.any { it.state.isActive } -> dialogsAndTutorial.requestBulkArchive()
                    else -> viewModel.bulkArchiveSelected()
                }
            }
        }
    }
    val onRandomMask = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.createRandomMask()
            }
        }
    }
    val onOpenHygieneSheet = remember(viewModel, renderedBinding, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.openHygieneSheet(expectedGeneration = renderedBinding.accountGeneration)
            }
        }
    }
    val onDismissHygieneSheet = remember(viewModel) { viewModel::dismissHygieneSheet }
    val onSelectHygieneBucket = remember(viewModel, canDispatchAccountAction) {
        { bucket: MaskHygieneBucket ->
            if (canDispatchAccountAction()) {
                viewModel.selectHygieneBucket(bucket)
            }
        }
    }
    val onOpenHygieneMask = remember(viewModel, canDispatchAccountAction, onRowOpen) {
        { email: MaskedEmail ->
            if (canDispatchAccountAction()) {
                viewModel.openMaskFromHygiene(inPane = currentInPane)
                onRowOpen(email)
            }
        }
    }
    val onNextWorkflowTip = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.nextWorkflowTip()
            }
        }
    }
    val onDismissWorkflowTips = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.dismissWorkflowTips()
            }
        }
    }
    val onDismissHygieneBanner = remember(viewModel, renderedBinding, canDispatchAccountAction) {
        { renderedFlaggedCount: Int ->
            if (canDispatchAccountAction()) {
                viewModel.dismissHygieneBanner(
                    flaggedCount = renderedFlaggedCount,
                    expectedGeneration = renderedBinding.accountGeneration,
                )
            }
        }
    }
    val onDismissError = remember(viewModel, canDispatchAccountAction) {
        {
            if (canDispatchAccountAction()) {
                viewModel.dismissError()
            }
        }
    }
    return remember(
        canDispatchAccountAction,
        onRowOpen,
        onRowCopy,
        onRowLongClick,
        onRowToggleSelection,
        onRowTogglePin,
        onRowToggleState,
        onRowRequestArchive,
        onRowPresent,
        onExitSelectionMode,
        onToggleSelectAllVisible,
        onBulkPin,
        onBulkUnpin,
        onBulkEnable,
        onBulkDisable,
        onBulkRequestArchive,
        onBulkDisableMasks,
        onBulkArchiveMasks,
        onBulkDeleteMasks,
        onBulkArchiveSelected,
        onRandomMask,
        onOpenHygieneSheet,
        onDismissHygieneSheet,
        onSelectHygieneBucket,
        onOpenHygieneMask,
        onNextWorkflowTip,
        onDismissWorkflowTips,
        onDismissHygieneBanner,
        onDismissError,
    ) {
        AccountBoundListCallbacks(
            canDispatchAccountAction = canDispatchAccountAction,
            rowActions = ListRowActions(
                onOpen = onRowOpen,
                onCopy = onRowCopy,
                onLongClick = onRowLongClick,
                onToggleSelection = onRowToggleSelection,
                onTogglePin = onRowTogglePin,
                onToggleState = onRowToggleState,
                onRequestArchive = onRowRequestArchive,
                onPresent = onRowPresent,
            ),
            selectionActions = ListSelectionActions(
                onExitSelectionMode = onExitSelectionMode,
                onToggleSelectAllVisible = onToggleSelectAllVisible,
                onBulkPin = onBulkPin,
                onBulkUnpin = onBulkUnpin,
                onBulkEnable = onBulkEnable,
                onBulkDisable = onBulkDisable,
                onBulkRequestArchive = onBulkRequestArchive,
                onBulkDisableMasks = onBulkDisableMasks,
                onBulkArchiveMasks = onBulkArchiveMasks,
                onBulkDeleteMasks = onBulkDeleteMasks,
            ),
            onBulkArchiveSelected = onBulkArchiveSelected,
            onRandomMask = onRandomMask,
            onOpenHygieneSheet = onOpenHygieneSheet,
            onDismissHygieneSheet = onDismissHygieneSheet,
            onSelectHygieneBucket = onSelectHygieneBucket,
            onOpenHygieneMask = onOpenHygieneMask,
            onNextWorkflowTip = onNextWorkflowTip,
            onDismissWorkflowTips = onDismissWorkflowTips,
            onDismissHygieneBanner = onDismissHygieneBanner,
            onDismissError = onDismissError,
        )
    }
}

internal data class PresentedMaskBinding(
    val emailId: String,
    val session: Session,
    val accountGeneration: Long,
    val accountOwner: String?,
    val processNonce: String,
) : Serializable {
    fun matches(binding: RenderedAccountBinding): Boolean = session == binding.session &&
        accountGeneration == binding.accountGeneration &&
        accountOwner == binding.accountOwner &&
        processNonce == binding.processNonce
}
