package com.fastmask.ui.list

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.ui.components.ArchiveMaskDialog
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.TutorialOverlay

@Stable
internal class ListDialogsAndTutorialState(
    val tutorialBounds: SnapshotStateMap<TutorialTarget, Rect>,
    private val containerOriginState: MutableState<Offset>,
    private val showTutorialState: MutableState<Boolean>,
    private val archiveConfirmIdState: MutableState<String?>,
    private val showBulkArchiveConfirmState: MutableState<Boolean>,
) {
    var showTutorial: Boolean
        get() = showTutorialState.value
        set(value) {
            showTutorialState.value = value
        }

    var archiveConfirmId: String?
        get() = archiveConfirmIdState.value
        set(value) {
            archiveConfirmIdState.value = value
        }

    var showBulkArchiveConfirm: Boolean
        get() = showBulkArchiveConfirmState.value
        set(value) {
            showBulkArchiveConfirmState.value = value
        }

    fun requestArchive(id: String) {
        archiveConfirmId = id
    }

    fun requestBulkArchive() {
        showBulkArchiveConfirm = true
    }

    fun updateContainerOrigin(origin: Offset) {
        containerOriginState.value = origin
    }

    fun recordTutorialBounds(target: TutorialTarget, bounds: Rect) {
        tutorialBounds[target] = bounds.translate(-containerOriginState.value)
    }
}

@Composable
internal fun rememberListDialogsAndTutorialState(
    uiState: MaskedEmailListUiState,
    session: Session,
    tutorialCompleted: Boolean,
): ListDialogsAndTutorialState {
    val tutorialBounds = remember { mutableStateMapOf<TutorialTarget, Rect>() }
    val containerOriginState = remember { mutableStateOf(Offset.Zero) }
    val showTutorialState = rememberSaveable { mutableStateOf(false) }
    val archiveConfirmIdState = rememberSaveable { mutableStateOf<String?>(null) }
    val showBulkArchiveConfirmState = rememberSaveable { mutableStateOf(false) }

    val state = remember {
        ListDialogsAndTutorialState(
            tutorialBounds = tutorialBounds,
            containerOriginState = containerOriginState,
            showTutorialState = showTutorialState,
            archiveConfirmIdState = archiveConfirmIdState,
            showBulkArchiveConfirmState = showBulkArchiveConfirmState,
        )
    }

    val archiveConfirmId = state.archiveConfirmId
    val archiveConfirmEmail = remember(archiveConfirmId, uiState.emails) {
        archiveConfirmId?.let { id -> uiState.emails.find { it.id == id && it.state != EmailState.DELETED } }
    }
    val bulkArchiveCount = remember(uiState.selectedIds, uiState.emails) {
        uiState.selectedEmails.count { it.state != EmailState.DELETED }
    }
    // The target is gone (archived elsewhere, deleted, account switched): forget the id, or the
    // dialog would pop back up if a later refetch brought a mask with that id back. Not while the
    // list is still loading, where an empty list just means "not here yet".
    LaunchedEffect(archiveConfirmId, archiveConfirmEmail, uiState.isLoading) {
        if (archiveConfirmId != null && archiveConfirmEmail == null && !uiState.isLoading) {
            state.archiveConfirmId = null
        }
    }
    LaunchedEffect(state.showBulkArchiveConfirm, bulkArchiveCount, uiState.isSelectionMode) {
        if (state.showBulkArchiveConfirm && (!uiState.isSelectionMode || bulkArchiveCount == 0)) {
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
    onArchiveMask: (MaskedEmail) -> Unit,
    onBulkArchiveSelected: () -> Unit,
    onCompleteTutorial: () -> Unit,
) {
    ListArchiveDialogs(
        state = state,
        uiState = uiState,
        onArchiveMask = onArchiveMask,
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
    onArchiveMask: (MaskedEmail) -> Unit,
    onBulkArchiveSelected: () -> Unit,
) {
    val archiveConfirmId = state.archiveConfirmId
    val archiveConfirmEmail = remember(archiveConfirmId, uiState.emails) {
        archiveConfirmId?.let { id -> uiState.emails.find { it.id == id && it.state != EmailState.DELETED } }
    }
    val bulkArchiveCount = remember(uiState.selectedIds, uiState.emails) {
        uiState.selectedEmails.count { it.state != EmailState.DELETED }
    }

    if (archiveConfirmEmail != null) {
        ArchiveMaskDialog(
            onConfirm = {
                state.archiveConfirmId = null
                onArchiveMask(archiveConfirmEmail)
            },
            onDismiss = { state.archiveConfirmId = null },
        )
    }

    if (state.showBulkArchiveConfirm && bulkArchiveCount > 0) {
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
