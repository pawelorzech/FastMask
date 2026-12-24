package com.fastmask.ui.list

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
import com.fastmask.domain.model.Session
import com.fastmask.ui.components.TutorialOverlay

@Stable
internal class ListDialogsAndTutorialState(
    val tutorialBounds: SnapshotStateMap<TutorialTarget, Rect>,
    private val containerOriginState: MutableState<Offset>,
    private val showTutorialState: MutableState<Boolean>,
) {
    var showTutorial: Boolean
        get() = showTutorialState.value
        set(value) {
            showTutorialState.value = value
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
    session: Session,
    tutorialCompleted: Boolean,
): ListDialogsAndTutorialState {
    val tutorialBounds = remember { mutableStateMapOf<TutorialTarget, Rect>() }
    val containerOriginState = remember { mutableStateOf(Offset.Zero) }
    val showTutorialState = rememberSaveable { mutableStateOf(false) }

    val state = remember {
        ListDialogsAndTutorialState(
            tutorialBounds = tutorialBounds,
            containerOriginState = containerOriginState,
            showTutorialState = showTutorialState,
        )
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
    onCompleteTutorial: () -> Unit,
) {
    ListTutorialOverlay(
        state = state,
        onCompleteTutorial = onCompleteTutorial,
    )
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
