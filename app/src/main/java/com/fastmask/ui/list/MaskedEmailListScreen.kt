package com.fastmask.ui.list

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.ui.common.isCompactHeight
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    val session by viewModel.session.collectAsStateWithLifecycle()
    val tutorialCompleted by viewModel.tutorialCompleted.collectAsStateWithLifecycle()
    val accountOnboarding by viewModel.accountOnboarding.collectAsStateWithLifecycle()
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
        uiState = uiState,
        session = session,
        accountOnboarding = accountOnboarding,
        snackbarHostState = snackbarHostState,
        hygieneSnackbarHostState = hygieneSnackbarHostState,
        hygieneSheetVisible = uiState.hygieneSheetVisible,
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

    // Lambdas created inside itemsIndexed capture the row's `email`, so each
    // recomposition (every search keystroke) hands every MaskRow a fresh pair and
    // defeats skipping. Take the mask as a parameter and remember one pair.
    val currentOnNavigateToDetail by rememberUpdatedState(onNavigateToDetail)
    val onRowOpen = remember {
        { email: MaskedEmail -> currentOnNavigateToDetail(email.id) }
    }
    var presentedEmailId by rememberSaveable { mutableStateOf<String?>(null) }
    val onRowPresent = remember {
        { email: MaskedEmail -> presentedEmailId = email.id }
    }
    val presentedEmail = remember(presentedEmailId, uiState.emails) {
        presentedEmailId?.let { id -> uiState.emails.firstOrNull { it.id == id } }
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
        uiState = uiState,
        session = session,
        tutorialCompleted = tutorialCompleted,
    )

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
    val onRowLongClick = remember(viewModel) { { email: MaskedEmail -> viewModel.enterSelectionMode(email.id) } }
    val onRowToggleSelection = remember(viewModel) { { email: MaskedEmail -> viewModel.toggleSelection(email.id) } }
    val onRowTogglePin = remember(viewModel) { viewModel::togglePin }
    val onRowToggleState = remember(viewModel) { viewModel::toggleMaskState }
    val onRowRequestArchive = remember(viewModel) { viewModel::archiveMask }
    val onEnterSelectionMode = remember(viewModel) { { viewModel.enterSelectionMode() } }
    val onExitSelectionMode = remember(viewModel) { viewModel::exitSelectionMode }
    val onToggleSelectAllVisible = remember(viewModel) { viewModel::toggleSelectAllVisible }
    val onBulkPin = remember(viewModel) { viewModel::bulkPinSelected }
    val onBulkUnpin = remember(viewModel) { viewModel::bulkUnpinSelected }
    val onBulkEnable = remember(viewModel) { viewModel::bulkEnableSelected }
    val onBulkDisable = remember(viewModel) { viewModel::bulkDisableSelected }
    val onBulkDisableMasks = remember(viewModel) { viewModel::bulkDisableMasks }
    val onBulkArchiveMasks = remember(viewModel) { viewModel::bulkArchiveMasks }
    val onBulkDeleteMasks = remember(viewModel) { viewModel::bulkDestroyMasks }
    val onBulkArchiveSelected = remember(viewModel) { viewModel::bulkArchiveSelected }
    val onBulkRequestArchive = remember(viewModel, dialogsAndTutorial) {
        {
            val targets = viewModel.uiState.value.selectedEmails.filter { it.state != EmailState.DELETED }
            when {
                targets.isEmpty() -> Unit
                targets.any { it.state.isActive } -> dialogsAndTutorial.requestBulkArchive()
                else -> viewModel.bulkArchiveSelected()
            }
        }
    }
    val onCompleteTutorial = remember(viewModel) { viewModel::markTutorialCompleted }
    val onRefresh = remember(viewModel) { viewModel::loadMaskedEmails }
    val onDismissError = remember(viewModel) { viewModel::dismissError }
    val onRandomMask = remember(viewModel) { viewModel::createRandomMask }
    val onOpenHygieneSheet = remember(viewModel) { viewModel::openHygieneSheet }
    val onDismissHygieneSheet = remember(viewModel) { viewModel::dismissHygieneSheet }
    val onSelectHygieneBucket = remember(viewModel) { viewModel::selectHygieneBucket }
    val currentInPane by rememberUpdatedState(inPane)
    val onOpenHygieneMask = remember(viewModel) {
        { email: MaskedEmail ->
            viewModel.openMaskFromHygiene(inPane = currentInPane)
            onRowOpen(email)
        }
    }
    val onTutorialBounds = remember(dialogsAndTutorial) { dialogsAndTutorial::recordTutorialBounds }
    val isDemo = session.isDemo
    val demoBanner: @Composable () -> Unit = remember(isDemo, onSignInFromBanner) {
        {
            if (isDemo) {
                DemoBanner(onSignInClick = onSignInFromBanner, modifier = Modifier.padding(horizontal = ListGutter))
            }
        }
    }
    val onNextWorkflowTip = remember(viewModel) { { viewModel.nextWorkflowTip() } }
    val onDismissWorkflowTips = remember(viewModel) { viewModel::dismissWorkflowTips }
    val showWorkflowTip = shouldShowWorkflowTip(
        session = session,
        accountOnboarding = accountOnboarding,
        isSelectionMode = uiState.isSelectionMode,
    )
    val currentTip = WorkflowTip.at(accountOnboarding.tipIndex)
    val presentableMask = remember(uiState.filteredEmails, uiState.emails) {
        uiState.filteredEmails.firstOrNull() ?: uiState.emails.firstOrNull()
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
                WorkflowTip.QUICK_ACCESS,
                WorkflowTip.SHARE_TO_FASTMASK,
                -> {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.QUICK_ACCESS) }
                }
                WorkflowTip.SWIPE_ACTIONS -> {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.APPEARANCE) }
                }
                WorkflowTip.HYGIENE_AUDIT -> onOpenHygieneSheet
                WorkflowTip.WATCH_ALERTS -> {
                    { currentOnNavigateToSettingsSection(SettingsSectionFocus.WATCH_ALERTS) }
                }
                WorkflowTip.QR_PRESENTATION -> presentableMask?.let { mask -> { onRowPresent(mask) } }
            }
            WorkflowTipCard(
                tip = currentTip,
                stepNumber = currentTip.ordinal + 1,
                totalSteps = WorkflowTip.entries.size,
                onActionClick = tipAction,
                onNextTip = onNextWorkflowTip,
                onDismiss = onDismissWorkflowTips,
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .listKeyShortcuts(
                inPane = inPane,
                isSelectionMode = uiState.isSelectionMode,
                searchQueryFlow = viewModel.searchQuery,
                searchFocusRequester = effectiveSearchFocus,
                focusManager = focusManager,
                onNavigateToCreate = onNavigateToCreate,
                onExitSelectionMode = onExitSelectionMode,
                onClearSearch = onClearSearch,
            )
            .onGloballyPositioned { coords ->
                dialogsAndTutorial.updateContainerOrigin(coords.boundsInRoot().topLeft)
            },
    ) {
        MaskedEmailListContent(
            uiState = uiState,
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
            rowActions = ListRowActions(
                onOpen = onRowOpen,
                onCopy = snackbarCoordinator.onRowCopy,
                onLongClick = onRowLongClick,
                onToggleSelection = onRowToggleSelection,
                onTogglePin = onRowTogglePin,
                onToggleState = onRowToggleState,
                onRequestArchive = onRowRequestArchive,
                onPresent = onRowPresent,
            ),
            selectionActions = ListSelectionActions(
                onEnterSelectionMode = onEnterSelectionMode,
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
            chromeActions = ListChromeActions(
                onReauthenticate = onReauthenticate,
                onRefresh = onRefresh,
                onDismissError = onDismissError,
                onNavigateToCreate = onNavigateToCreate,
                onNavigateToCreateForQuery = onNavigateToCreateForQuery,
                onRandomMask = onRandomMask,
                onOpenHygieneSheet = onOpenHygieneSheet,
                onDismissHygieneSheet = onDismissHygieneSheet,
                onSelectHygieneBucket = onSelectHygieneBucket,
                onOpenHygieneMask = onOpenHygieneMask,
                onNavigateToSettings = onNavigateToSettings,
                onTutorialBounds = onTutorialBounds,
            ),
            demoBanner = demoBanner,
            workflowTipCard = workflowTipCard,
            // The scrim blocks touch but not screen readers: hide the subtree from TalkBack while the tutorial is up.
            modifier = if (dialogsAndTutorial.showTutorial) Modifier.clearAndSetSemantics { } else Modifier,
        )

        ListDialogsAndTutorial(
            state = dialogsAndTutorial,
            uiState = uiState,
            onBulkArchiveSelected = onBulkArchiveSelected,
            onCompleteTutorial = onCompleteTutorial,
        )

        if (presentedEmail != null) {
            MaskPresentationDialog(
                email = presentedEmail,
                onCopyEmail = { snackbarCoordinator.onRowCopy(presentedEmail) },
                onDismiss = { presentedEmailId = null },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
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

    var sortSheetVisible by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isSelectionMode) {
        if (uiState.isSelectionMode) {
            sortSheetVisible = false
            if (uiState.hygieneSheetVisible) {
                chromeActions.onDismissHygieneSheet()
            }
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
                    compactHeight = compactHeight,
                    scrollBehavior = scrollBehavior,
                    selectionActions = selectionActions,
                    onRandomMask = chromeActions.onRandomMask,
                    onOpenHygieneSheet = chromeActions.onOpenHygieneSheet,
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

/** Settle margin so the on-resume refetch does not start mid screen transition. */
private const val RESUME_REFRESH_DELAY_MS = 250L
