@file:OptIn(ExperimentalMaterial3AdaptiveApi::class)

package com.fastmask.ui.workspace

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDragHandle
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneAdaptedValue
import androidx.compose.material3.adaptive.layout.PaneExpansionAnchor
import androidx.compose.material3.adaptive.layout.PaneExpansionState
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldRole
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldScope
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldValue
import androidx.compose.material3.adaptive.layout.rememberPaneExpansionState
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.ThreePaneScaffoldNavigator
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.domain.model.EmailState
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.ui.adaptive.FastMaskAdaptiveInfo
import com.fastmask.ui.adaptive.FastMaskAdaptiveRules
import com.fastmask.ui.adaptive.currentFastMaskAdaptiveInfo
import com.fastmask.ui.adaptive.fastMaskKeyShortcuts
import com.fastmask.ui.components.DiscardChangesDialog
import com.fastmask.ui.components.expressive.MorphingShape
import com.fastmask.ui.create.CreateMaskedEmailScreen
import com.fastmask.ui.create.CreateMaskedEmailViewModel
import com.fastmask.ui.detail.MaskedEmailDetailScreen
import com.fastmask.ui.detail.MaskedEmailDetailViewModel
import com.fastmask.ui.list.ListResult
import com.fastmask.ui.list.MaskedEmailListScreen
import com.fastmask.ui.list.MaskedEmailListViewModel
import com.fastmask.ui.routes.SettingsSectionFocus
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.yield

@Composable
fun MasksWorkspace(
    onNavigateToSettings: () -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    onNavigateToSettingsSection: (SettingsSectionFocus) -> Unit = { onNavigateToSettings() },
    externalPendingResult: ListResult? = null,
    onExternalResultConsumed: (ListResult) -> Unit = {},
    externalPendingHygieneAudit: Boolean = false,
    onExternalHygieneAuditConsumed: () -> Unit = {},
    externalPendingDetailId: String? = null,
    onExternalDetailConsumed: (String) -> Unit = {},
    externalPendingCreate: PendingWorkspaceCreate? = null,
    onExternalCreateConsumed: (PendingWorkspaceCreate) -> Unit = {},
    quickMaskPostUnlockState: QuickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
    onQuickMaskPostUnlockStateConsumed: (QuickMaskPostUnlockState) -> Boolean = { true },
    workspaceViewModel: WorkspaceViewModel = hiltViewModel(),
    listViewModel: MaskedEmailListViewModel = hiltViewModel(),
    createViewModel: CreateMaskedEmailViewModel = hiltViewModel(key = "ws_create"),
    detailViewModel: MaskedEmailDetailViewModel = hiltViewModel(key = "ws_detail"),
    modifier: Modifier = Modifier,
) {
    val recompositionTracker = LocalWorkspaceRecompositionTracker.current
    recompositionTracker?.let { it.rootCompositions++ }
    val adaptiveInfo = currentFastMaskAdaptiveInfo()
    val detailPane by workspaceViewModel.detailPane.collectAsStateWithLifecycle()
    val workspacePendingResult by workspaceViewModel.pendingListResult.collectAsStateWithLifecycle()
    val workspacePendingRotationNotice by workspaceViewModel.pendingRotationNotice.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val searchFocusRequester = remember { FocusRequester() }
    val createVm = createViewModel
    val isCreatePaneActive = detailPane is WorkspaceDetailPane.Create
    LaunchedEffect(createVm, isCreatePaneActive) {
        createVm.setPaneActive(isCreatePaneActive)
    }
    // Same instance the detail pane uses (same key and owner); read here so a switch to another
    // mask can ask whether the open one holds unsaved edits.
    val detailVm = detailViewModel
    val pendingNavigation by workspaceViewModel.pendingNavigation.collectAsStateWithLifecycle()
    // The mask being rotated or permanently deleted cannot be changed or archived from the list meanwhile.
    LaunchedEffect(detailVm, listViewModel) {
        detailVm.uiState
            .map { if (it.isRotating || it.isDestroying) it.email?.id else null }
            .distinctUntilChanged()
            .collectLatest { lockedId -> if (lockedId != null) listViewModel.holdWhile(lockedId) }
    }
    fun activePaneHasUnsavedChanges(): Boolean = when (workspaceViewModel.detailPane.value) {
        is WorkspaceDetailPane.Create -> createVm.uiState.value.isDirty
        is WorkspaceDetailPane.Detail -> detailVm.uiState.value.hasChanges
        WorkspaceDetailPane.None -> false
    }
    fun isActivePaneBusy(): Boolean = isPaneBusy(
        pane = workspaceViewModel.detailPane.value,
        createIsLoading = createVm.uiState.value.isLoading,
        detailIsRotating = detailVm.uiState.value.isRotating,
        detailIsDestroying = detailVm.uiState.value.isDestroying,
    )
    suspend fun awaitActivePaneIdle() {
        combine(
            workspaceViewModel.detailPane,
            createVm.uiState,
            detailVm.uiState,
        ) { pane, createState, detailState ->
            isPaneBusy(pane, createState.isLoading, detailState.isRotating, detailState.isDestroying)
        }.first { busy -> !busy }
    }
    fun selectEmail(id: String): Boolean {
        if (isActivePaneBusy()) return false
        val wasCreate = workspaceViewModel.detailPane.value is WorkspaceDetailPane.Create
        val hasUnsavedChanges = activePaneHasUnsavedChanges()
        workspaceViewModel.requestSelectEmail(id, hasUnsavedChanges = hasUnsavedChanges)
        if (wasCreate && !hasUnsavedChanges) {
            createVm.resetForm()
        }
        return true
    }
    fun openCreate(forDomain: String?, expandCustom: Boolean = false): Boolean {
        if (isActivePaneBusy()) return false
        val openedImmediately = workspaceViewModel.requestOpenCreate(
            hasUnsavedChanges = activePaneHasUnsavedChanges(),
            forDomain = forDomain,
            expandCustom = expandCustom,
        )
        if (openedImmediately && forDomain != null) {
            createVm.resetForm(forDomain = forDomain)
        }
        return true
    }
    val confirmPendingNavigation: () -> Unit = {
        val pending = workspaceViewModel.pendingNavigation.value
        when (workspaceViewModel.detailPane.value) {
            is WorkspaceDetailPane.Create -> {
                if (pending is PendingWorkspaceNavigation.OpenCreate) {
                    createVm.resetForm(forDomain = pending.forDomain.orEmpty())
                } else {
                    createVm.resetForm()
                }
            }
            is WorkspaceDetailPane.Detail -> {
                detailVm.discardEdits()
                if (pending is PendingWorkspaceNavigation.OpenCreate && pending.forDomain != null) {
                    createVm.resetForm(forDomain = pending.forDomain)
                }
            }
            WorkspaceDetailPane.None -> {
                if (pending is PendingWorkspaceNavigation.OpenCreate && pending.forDomain != null) {
                    createVm.resetForm(forDomain = pending.forDomain)
                }
            }
        }
        workspaceViewModel.confirmPendingNavigation()
    }
    if (pendingNavigation != null) {
        // Collected only while the dialog is up, so typing in the form does not recompose the workspace.
        val activePaneDirty = when (detailPane) {
            is WorkspaceDetailPane.Create -> createVm.uiState.collectAsStateWithLifecycle().value.isDirty
            is WorkspaceDetailPane.Detail -> detailVm.uiState.collectAsStateWithLifecycle().value.hasChanges
            WorkspaceDetailPane.None -> false
        }
        if (activePaneDirty) {
            DiscardChangesDialog(
                onConfirm = confirmPendingNavigation,
                onDismiss = workspaceViewModel::dismissPendingNavigation,
            )
        } else {
            // The draft vanished under the dialog (save finished, reset): just carry on.
            LaunchedEffect(pendingNavigation) { confirmPendingNavigation() }
        }
    }
    // One way out of the detail pane: drop any leftover Create or Detail draft, clear the selection,
    // and let the navigation effect below pop the pane. Callers must not navigate on their own.
    val clearDetailPane = {
        when (workspaceViewModel.detailPane.value) {
            is WorkspaceDetailPane.Create -> createVm.resetForm()
            is WorkspaceDetailPane.Detail -> detailVm.discardEdits()
            WorkspaceDetailPane.None -> Unit
        }
        workspaceViewModel.clearDetail()
    }
    val closeDetail: () -> Unit = {
        if (!isActivePaneBusy()) {
            clearDetailPane()
        }
    }

    LaunchedEffect(externalPendingResult) {
        if (externalPendingResult != null) {
            workspaceViewModel.postListResult(externalPendingResult)
            onExternalResultConsumed(externalPendingResult)
        }
    }

    LaunchedEffect(externalPendingDetailId) {
        val targetId = externalPendingDetailId ?: return@LaunchedEffect
        while (!selectEmail(targetId)) {
            awaitActivePaneIdle()
            // Let any completion event (e.g., rotation) finish updating detailPane before retrying.
            yield()
        }
        onExternalDetailConsumed(targetId)
    }

    LaunchedEffect(externalPendingCreate) {
        val target = externalPendingCreate ?: return@LaunchedEffect
        while (!openCreate(forDomain = target.forDomain, expandCustom = target.expandCustom)) {
            awaitActivePaneIdle()
            // Let any completion event (e.g., rotation) finish updating detailPane before retrying.
            yield()
        }
        onExternalCreateConsumed(target)
    }

    val directive = FastMaskAdaptiveRules.paneDirective(adaptiveInfo, allowTwoPanesOnMedium = false)
    val navigator = rememberListDetailPaneScaffoldNavigator<String>(scaffoldDirective = directive)
    val expansionState = rememberPaneExpansionState(
        keyProvider = navigator.scaffoldValue,
        anchors = listOf(
            PaneExpansionAnchor.Proportion(0.36f),
            PaneExpansionAnchor.Proportion(0.45f),
            PaneExpansionAnchor.Proportion(0.56f),
        ),
    )

    val isSinglePane = directive.maxHorizontalPartitions == 1
    val detailStandsAlone = detailIsOnlyVisiblePane(navigator.scaffoldValue, ListDetailPaneScaffoldRole.Detail)
    val selectedEmailId = (detailPane as? WorkspaceDetailPane.Detail)?.emailId
    fun currentSelectedEmail() =
        (workspaceViewModel.detailPane.value as? WorkspaceDetailPane.Detail)?.emailId?.let { id ->
            listViewModel.uiState.value.emails.find { it.id == id }
        }

    // The navigator only tracks whether the Detail pane is visible; WHICH mask or form it shows is
    // owned by WorkspaceViewModel.detailPane. So a switch between masks never pushes another
    // destination (A -> B -> C used to stack three, and system back then popped to a stale one),
    // and every way of closing the pane (toolbar, Esc, archive, create) just clears the selection
    // and lets this effect be the single place that navigates.
    LaunchedEffect(detailPane) {
        when (detailPane) {
            is WorkspaceDetailPane.Detail, is WorkspaceDetailPane.Create -> {
                if (navigator.currentDestination?.pane != ListDetailPaneScaffoldRole.Detail) {
                    navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, "detail")
                }
            }
            WorkspaceDetailPane.None -> navigator.leaveDetailPane()
        }
    }

    // System/gesture back in single-pane mode leaves the detail pane without our toolbar callback;
    // clear the selection so the detail pane does not immediately reopen on recomposition.
    ForgetSelectionWhenPaneLeft(navigator, ListDetailPaneScaffoldRole.Detail) { clearDetailPane() }

    NavigableListDetailPaneScaffold(
        navigator = navigator,
        paneExpansionState = expansionState,
        paneExpansionDragHandle = paneDragHandleIfFlat(adaptiveInfo),
        modifier = modifier
            .fillMaxSize()
            .fastMaskKeyShortcuts(
                onNewMask = { openCreate(null) },
                onSearch = { runCatching { searchFocusRequester.requestFocus() } },
                onCopySelected = {
                    val target = currentSelectedEmail() ?: return@fastMaskKeyShortcuts false
                    if (copyToClipboard(context, target.email)) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    true
                },
                onArchiveSelected = {
                    val target = currentSelectedEmail()?.takeIf { it.state != EmailState.DELETED }
                        ?: return@fastMaskKeyShortcuts false
                    listViewModel.archiveMask(target)
                    true
                },
                onEscape = {
                    val currentPane = workspaceViewModel.detailPane.value
                    when {
                        listViewModel.uiState.value.isSelectionMode -> {
                            listViewModel.exitSelectionMode()
                            true
                        }
                        listViewModel.searchQuery.value.isNotEmpty() -> {
                            listViewModel.onSearchQueryChange("")
                            focusManager.clearFocus()
                            true
                        }
                        // Unlike the toolbar X, Esc has no discard confirmation, so a dirty Create or Detail
                        // is left alone: the unhandled Esc may fall through to Back, which shows the
                        // discard dialog.
                        currentPane is WorkspaceDetailPane.Create &&
                            (createVm.uiState.value.isDirty || createVm.uiState.value.isLoading) -> false
                        currentPane is WorkspaceDetailPane.Detail &&
                            (detailVm.uiState.value.hasChanges || detailVm.uiState.value.isRotating) -> false
                        currentPane != WorkspaceDetailPane.None -> {
                            closeDetail()
                            true
                        }
                        else -> false
                    }
                },
                onMoveSelection = { delta ->
                    val items = listViewModel.uiState.value.filteredEmails
                    if (items.isEmpty()) return@fastMaskKeyShortcuts false
                    val currentId = (workspaceViewModel.detailPane.value as? WorkspaceDetailPane.Detail)?.emailId
                    val currentIndex = currentId?.let { id -> items.indexOfFirst { it.id == id } } ?: -1
                    val nextIndex = if (currentIndex == -1) {
                        if (delta > 0) 0 else items.lastIndex
                    } else {
                        (currentIndex + delta).coerceIn(0, items.lastIndex)
                    }
                    selectEmail(items[nextIndex].id)
                    true
                },
            )
            .testTag("masks_workspace"),
        listPane = {
            AnimatedPane(Modifier.preferredWidth(380.dp).focusGroup().testTag("pane_masks_list")) {
                MaskedEmailListScreen(
                    onNavigateToCreate = { openCreate(null) },
                    onNavigateToCreateForQuery = { query -> openCreate(query) },
                    onNavigateToDetail = { selectEmail(it) },
                    onNavigateToSettings = onNavigateToSettings,
                    onNavigateToSettingsSection = onNavigateToSettingsSection,
                    onSignInFromBanner = onSignInFromBanner,
                    onReauthenticate = onReauthenticate,
                    pendingResult = workspacePendingResult,
                    onResultConsumed = workspaceViewModel::consumeListResult,
                    pendingHygieneAudit = externalPendingHygieneAudit,
                    onHygieneAuditConsumed = onExternalHygieneAuditConsumed,
                    quickMaskPostUnlockState = quickMaskPostUnlockState,
                    onQuickMaskPostUnlockStateConsumed = onQuickMaskPostUnlockStateConsumed,
                    selectedEmailId = if (!isSinglePane) selectedEmailId else null,
                    inPane = true,
                    onRandomCreated = { id, _ ->
                        if (!isSinglePane) {
                            selectEmail(id)
                        }
                    },
                    onMaskArchived = { archivedId ->
                        if (selectedEmailId == archivedId) {
                            workspaceViewModel.clearDetail()
                        }
                    },
                    onMasksArchived = { archivedIds ->
                        if (selectedEmailId != null && selectedEmailId in archivedIds) {
                            workspaceViewModel.clearDetail()
                        }
                    },
                    searchFocusRequester = searchFocusRequester,
                    viewModel = listViewModel,
                )
            }
        },
        detailPane = {
            AnimatedPane(Modifier.focusGroup().testTag("pane_masks_detail")) {
                val motion = MaterialTheme.motionScheme
                val detailSelection = remember(detailVm) { DetailSelection() }
                (detailPane as? WorkspaceDetailPane.Detail)?.let { detail ->
                    // Hand the selection to the detail ViewModel once per change, in composition,
                    // so frame 0 reads from the RAM cache synchronously without bouncing.
                    detailSelection.follow(detailVm, detail.emailId)
                }
                AnimatedContent(
                    targetState = detailPane,
                    transitionSpec = {
                        ContentTransform(
                            targetContentEnter = fadeIn(motion.defaultEffectsSpec()) +
                                scaleIn(motion.defaultSpatialSpec(), initialScale = 0.96f),
                            initialContentExit = fadeOut(motion.fastEffectsSpec()) +
                                scaleOut(motion.fastSpatialSpec(), targetScale = 0.96f),
                            sizeTransform = null,
                        )
                    },
                    // One screen instance per pane type: two detail screens alive at once would race for the
                    // same ViewModel events and rotation notice.
                    contentKey = { it.javaClass },
                    label = "workspaceDetailPane",
                    modifier = Modifier.fillMaxSize(),
                ) { pane ->
                    when (pane) {
                        WorkspaceDetailPane.None -> MaskDetailEmptyPlaceholder()
                        is WorkspaceDetailPane.Detail -> {
                            recompositionTracker?.let { it.detailBranchCompositions++ }
                            val isOfflineFlow = remember(listViewModel) {
                                listViewModel.uiState
                                    .map { it.cachedAt != null }
                                    .distinctUntilChanged()
                            }
                            val isOffline by key(listViewModel) {
                                isOfflineFlow.collectAsStateWithLifecycle(
                                    initialValue = currentIsOffline(listViewModel),
                                )
                            }
                            val isMutationLockedFlow = remember(listViewModel, detailVm, pane.emailId) {
                                combine(
                                    listViewModel.uiState
                                        .map { pane.emailId in it.pendingMutationIds }
                                        .distinctUntilChanged(),
                                    detailVm.uiState
                                        .map { !it.isDestroying && !it.isRotating }
                                        .distinctUntilChanged(),
                                ) { inPending, notDetailBusy -> inPending && notDetailBusy }
                                    .distinctUntilChanged()
                            }
                            val isMutationLocked by key(listViewModel, detailVm, pane.emailId) {
                                isMutationLockedFlow.collectAsStateWithLifecycle(
                                    initialValue = currentIsMutationLocked(
                                        listViewModel = listViewModel,
                                        detailVm = detailVm,
                                        emailId = pane.emailId,
                                    ),
                                )
                            }
                            MaskedEmailDetailScreen(
                                onNavigateBack = closeDetail,
                                onArchived = { id, previousState, removedWatch ->
                                    workspaceViewModel.onMaskArchived(id, previousState, removedWatch)
                                },
                                onPermanentlyDeleted = { id ->
                                    workspaceViewModel.onMaskPermanentlyDeleted(id)
                                },
                                isOffline = isOffline,
                                isMutationLocked = isMutationLocked,
                                onRotated = workspaceViewModel::onMaskRotated,
                                pendingRotationNotice = workspacePendingRotationNotice,
                                onRotationNoticeConsumed = workspaceViewModel::consumeRotationNotice,
                                onSignInFromBanner = onSignInFromBanner,
                                onReauthenticate = onReauthenticate,
                                onNavigateToSettings = onNavigateToSettings,
                                showBackButton = detailStandsAlone,
                                showDemoBanner = detailStandsAlone,
                                viewModel = detailVm,
                            )
                        }
                        is WorkspaceDetailPane.Create -> {
                            CreateMaskedEmailScreen(
                                onNavigateBack = closeDetail,
                                onCreated = { created ->
                                    createVm.resetForm()
                                    workspaceViewModel.onMaskCreated(
                                        id = created.id,
                                        email = created.email,
                                        session = created.session,
                                        accountGeneration = created.accountGeneration,
                                        accountOwner = created.accountOwner,
                                        processNonce = created.processNonce,
                                    )
                                },
                                onOpenExistingMask = { selectEmail(it) },
                                onSignInFromBanner = onSignInFromBanner,
                                onReauthenticate = onReauthenticate,
                                showDemoBanner = detailStandsAlone,
                                expandCustom = pane.expandCustom,
                                expandCustomRequestId = pane.expandCustomRequestId,
                                viewModel = createVm,
                            )
                        }
                    }
                }
            }
        },
    )
}

/**
 * Leaves the Detail pane through the navigator: pops it when there is a history to pop to, otherwise
 * (a restored navigator that starts on Detail) navigates to List. Does nothing when Detail is not
 * current, so it is safe to run again after system back already left.
 */
internal suspend fun ThreePaneScaffoldNavigator<String>.leaveDetailPane() {
    if (currentDestination?.pane != ListDetailPaneScaffoldRole.Detail) return
    if (canNavigateBack(BackNavigationBehavior.PopLatest)) {
        navigateBack(BackNavigationBehavior.PopLatest)
    } else {
        navigateTo(ListDetailPaneScaffoldRole.List)
    }
}

/**
 * Calls [onLeft] when the navigator moves away from [detailRole] (toolbar, system, or predictive
 * gesture back). Only an actual Detail -> elsewhere transition counts, so restored state is never
 * cleared before it opens.
 */
@Composable
internal fun ForgetSelectionWhenPaneLeft(
    navigator: ThreePaneScaffoldNavigator<String>,
    detailRole: ThreePaneScaffoldRole,
    onLeft: () -> Unit,
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    LaunchedEffect(navigator) {
        var previous = navigator.currentDestination?.pane
        snapshotFlow { navigator.currentDestination?.pane }.collect { pane ->
            if (previous == detailRole && pane != detailRole) currentOnLeft()
            previous = pane
        }
    }
}

@Composable
internal fun paneDragHandleIfFlat(
    adaptiveInfo: FastMaskAdaptiveInfo,
): (@Composable ThreePaneScaffoldScope.(PaneExpansionState) -> Unit)? =
    if (!adaptiveInfo.posture.hasSeparatingVerticalHinge) {
        { state ->
            VerticalDragHandle(
                modifier = Modifier.paneExpansionDraggable(
                    state = state,
                    minTouchTargetSize = LocalMinimumInteractiveComponentSize.current,
                    interactionSource = remember { MutableInteractionSource() },
                ),
            )
        }
    } else {
        null
    }

@Composable
fun MaskDetailEmptyPlaceholder(modifier: Modifier = Modifier) {
    val shapes = remember {
        listOf(
            MaterialShapes.Cookie9Sided,
            MaterialShapes.Clover4Leaf,
            MaterialShapes.Sunny,
            MaterialShapes.Cookie6Sided,
        )
    }
    Surface(
        modifier = modifier.fillMaxSize().testTag("mask_detail_empty_placeholder"),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 380.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                MorphingShape(
                    polygons = shapes,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    rotationStepDegrees = 45f,
                    modifier = Modifier.size(96.dp).clearAndSetSemantics { },
                ) {
                    Icon(
                        imageVector = Icons.Filled.AlternateEmail,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(36.dp),
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.workspace_empty_title),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.workspace_empty_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(R.string.workspace_shortcuts_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * Hands the workspace's selected email ID to the detail ViewModel once per change.
 */
internal class DetailSelection {
    private var id: String? = null

    fun follow(viewModel: MaskedEmailDetailViewModel, emailId: String) {
        if (emailId == this.id) return
        this.id = emailId
        viewModel.openEmail(emailId)
    }
}

/**
 * The detail pane keeps its back arrow only when it is the single visible pane (medium single-pane
 * workspace). Shown beside the list it needs no back arrow because the list pane is already visible.
 */
internal fun detailIsOnlyVisiblePane(
    value: ThreePaneScaffoldValue,
    detailRole: ThreePaneScaffoldRole,
): Boolean =
    value[detailRole] == PaneAdaptedValue.Expanded &&
        listOf(
            ListDetailPaneScaffoldRole.List,
            ListDetailPaneScaffoldRole.Detail,
            ListDetailPaneScaffoldRole.Extra,
        ).count { value[it] == PaneAdaptedValue.Expanded } == 1

internal fun isPaneBusy(
    pane: WorkspaceDetailPane,
    createIsLoading: Boolean,
    detailIsRotating: Boolean,
    detailIsDestroying: Boolean = false,
): Boolean =
    // A rotation or permanent delete outlives the pane that started it, so it counts whatever the pane shows now.
    (pane is WorkspaceDetailPane.Create && createIsLoading) || detailIsRotating || detailIsDestroying

private fun currentIsOffline(listViewModel: MaskedEmailListViewModel): Boolean =
    listViewModel.uiState.value.cachedAt != null

private fun currentIsMutationLocked(
    listViewModel: MaskedEmailListViewModel,
    detailVm: MaskedEmailDetailViewModel,
    emailId: String,
): Boolean =
    emailId in listViewModel.uiState.value.pendingMutationIds &&
        !detailVm.uiState.value.isDestroying &&
        !detailVm.uiState.value.isRotating

internal class WorkspaceRecompositionTracker {
    var rootCompositions = 0
    var detailBranchCompositions = 0
}

internal val LocalWorkspaceRecompositionTracker =
    staticCompositionLocalOf<WorkspaceRecompositionTracker?> { null }
