package com.fastmask.ui.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.TutorialOverlay

internal fun LayoutCoordinates.boundsOnScreen(): Rect? {
    if (!isAttached) return null
    val topLeft = localToScreen(Offset.Zero)
    val bottomRight = localToScreen(Offset(size.width.toFloat(), size.height.toFloat()))
    if (topLeft.isUnspecified || bottomRight.isUnspecified) return null
    return Rect(topLeft, bottomRight)
}

@Stable
internal class ListDialogsAndTutorialState(
    val tutorialBounds: SnapshotStateMap<TutorialTarget, Rect>,
    private val showTutorialState: MutableState<Boolean>,
    private val showBulkArchiveConfirmState: MutableState<Boolean>,
) {
    var showTutorial: Boolean
        get() = showTutorialState.value
        set(value) {
            showTutorialState.value = value
        }

    var showBulkArchiveConfirm: Boolean
        get() = showBulkArchiveConfirmState.value
        set(value) {
            showBulkArchiveConfirmState.value = value
        }

    fun requestBulkArchive() {
        showBulkArchiveConfirmState.value = true
    }

    fun recordTutorialBounds(target: TutorialTarget, bounds: Rect) {
        tutorialBounds[target] = bounds
    }
}

@Composable
internal fun rememberListDialogsAndTutorialState(
    uiState: MaskedEmailListUiState,
    session: Session,
    tutorialCompleted: Boolean,
): ListDialogsAndTutorialState {
    val tutorialBounds = remember { mutableStateMapOf<TutorialTarget, Rect>() }
    val showTutorialState = rememberSaveable { mutableStateOf(false) }
    val showBulkArchiveConfirmState = rememberSaveable { mutableStateOf(false) }

    val state = remember {
        ListDialogsAndTutorialState(
            tutorialBounds = tutorialBounds,
            showTutorialState = showTutorialState,
            showBulkArchiveConfirmState = showBulkArchiveConfirmState,
        )
    }

    val bulkArchiveCount = remember(uiState.selectedIds, uiState.filteredEmails) {
        uiState.selectedEmails.count { it.state != EmailState.DELETED }
    }
    val bulkArchiveHasActive = remember(uiState.selectedIds, uiState.filteredEmails) {
        uiState.selectedEmails.any { it.state.isActive }
    }
    LaunchedEffect(uiState.accountGeneration, bulkArchiveCount, bulkArchiveHasActive) {
        if ((bulkArchiveCount == 0 || !bulkArchiveHasActive) && state.showBulkArchiveConfirm) {
            state.showBulkArchiveConfirm = false
        }
    }
    LaunchedEffect(uiState.accountGeneration) {
        if (state.showBulkArchiveConfirm) {
            state.showBulkArchiveConfirm = false
        }
    }

    val tutorialEligible = session.isDemo && !tutorialCompleted
    val tutorialBoundsReady = TutorialTarget.entries.all { it in tutorialBounds }
    // Eligibility switches the tutorial off; missing bounds only hold back switching it on.
    // After a rotation `tutorialBounds` starts empty for a frame, and treating that as "hide"
    // made the overlay go hidden -> visible and restart from step 1.
    LaunchedEffect(session, tutorialCompleted, tutorialBoundsReady) {
        if (!tutorialEligible) {
            state.showTutorial = false
        } else if (tutorialBoundsReady) {
            state.showTutorial = true
        }
    }

    return state
}

@Composable
internal fun ListDialogsAndTutorial(
    state: ListDialogsAndTutorialState,
    uiState: MaskedEmailListUiState,
    onBulkArchiveSelected: () -> Unit,
    onCompleteTutorial: () -> Unit,
) {
    ListArchiveDialogs(
        state = state,
        uiState = uiState,
        onBulkArchiveSelected = onBulkArchiveSelected,
    )
    ListTutorialOverlay(
        state = state,
        onCompleteTutorial = onCompleteTutorial,
    )
}

@Composable
internal fun ListArchiveDialogs(
    state: ListDialogsAndTutorialState,
    uiState: MaskedEmailListUiState,
    onBulkArchiveSelected: () -> Unit,
) {
    val bulkArchiveCount = remember(uiState.selectedIds, uiState.filteredEmails) {
        uiState.selectedEmails.count { it.state != EmailState.DELETED }
    }
    val bulkArchiveHasActive = remember(uiState.selectedIds, uiState.filteredEmails) {
        uiState.selectedEmails.any { it.state.isActive }
    }

    if (state.showBulkArchiveConfirm && bulkArchiveCount > 0 && bulkArchiveHasActive) {
        ConfirmDialog(
            icon = Icons.Filled.Archive,
            title = pluralStringResource(R.plurals.list_bulk_archive_dialog_title, bulkArchiveCount, bulkArchiveCount),
            message = stringResource(R.string.list_bulk_archive_dialog_message),
            confirmText = stringResource(R.string.email_detail_delete_confirm),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                state.showBulkArchiveConfirm = false
                onBulkArchiveSelected()
            },
            onDismiss = { state.showBulkArchiveConfirm = false },
        )
    }
}

@Composable
internal fun ListTutorialOverlay(
    state: ListDialogsAndTutorialState,
    onCompleteTutorial: () -> Unit,
) {
    val finishTutorial = {
        onCompleteTutorial()
        state.showTutorial = false
    }
    TutorialOverlay(
        visible = state.showTutorial,
        steps = rememberTutorialSteps(bounds = state.tutorialBounds),
        onComplete = finishTutorial,
        onSkip = finishTutorial,
    )
}
