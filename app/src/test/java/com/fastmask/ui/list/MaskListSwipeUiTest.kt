package com.fastmask.ui.list

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.mask
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.theme.LocalReducedMotion
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskListSwipeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private class RecordingHapticFeedback : HapticFeedback {
        val events = mutableListOf<HapticFeedbackType>()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            events += hapticFeedbackType
        }
    }

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
        swipeSetting: FakeSwipeActionSetting = FakeSwipeActionSetting(),
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = pinnedRepo,
        watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        swipeActionSetting = swipeSetting,
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    private fun setListContent(
        viewModel: MaskedEmailListViewModel,
        haptics: HapticFeedback = RecordingHapticFeedback(),
        reducedMotion: Boolean = false,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                FastMaskTheme {
                    CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
                        ProvideFastMaskAdaptiveInfo {
                            MaskedEmailListScreen(
                                onNavigateToCreate = {},
                                onNavigateToDetail = {},
                                onNavigateToSettings = {},
                                onSignInFromBanner = {},
                                onReauthenticate = {},
                                viewModel = viewModel,
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun swipeStartToEndTogglesStateTriggersThresholdHapticAndSettlesRow() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val haptics = RecordingHapticFeedback()
        val viewModel = createViewModel(repo)
        setListContent(viewModel, haptics)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { repo.emails.first().state == EmailState.DISABLED }
        composeRule.waitForIdle()

        assertEquals(EmailState.DISABLED, repo.emails.first().state)
        // The fake answers at once, so the row's new `email` arrives while it is still settling.
        assertEquals("one swipe, one write", 1, repo.updateCalls)
        assertTrue(
            "Expected threshold haptic in ${haptics.events}",
            HapticFeedbackType.GestureThresholdActivate in haptics.events,
        )
        // Row stays visible and settled in place after non-dismissive toggle.
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun swipeEndToStartArchivesShowsUndoSnackbarAndRestoresMask() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DISABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(EmailState.DELETED, repo.emails.first().state)
        composeRule.onNodeWithText(string(R.string.list_archived_snackbar)).assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
    }

    @Test
    fun swipeActionsWorkDuringActiveSearchAndRespectRemappedPinAction() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", description = "Newsletter", state = EmailState.ENABLED),
                mask("m2", description = "Banking", state = EmailState.ENABLED),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository()
        val swipeSetting = FakeSwipeActionSetting(
            initialStartToEnd = SwipeAction.PIN_UNPIN,
            initialEndToStart = SwipeAction.ARCHIVE,
        )
        val viewModel = createViewModel(repo, pinnedRepo = pinnedRepo, swipeSetting = swipeSetting)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        viewModel.onSearchQueryChange("Newsletter")
        ShadowLooper.idleMainLooper(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS + 50L, TimeUnit.MILLISECONDS)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.filteredEmails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertTrue("m1" in pinnedRepo.state.value)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun settingDirectionToNoneDisablesSwipingInThatDirectionImmediately() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val swipeSetting = FakeSwipeActionSetting(
            initialStartToEnd = SwipeAction.NONE,
            initialEndToStart = SwipeAction.NONE,
        )
        val viewModel = createViewModel(repo, swipeSetting = swipeSetting)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(0, repo.updateCalls)
        assertEquals(0, repo.archiveCalls)
        assertEquals(EmailState.ENABLED, repo.emails.first().state)
    }

    @Test
    fun swipeIsDisabledDuringSelectionModeAndOnDeletedRows() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DELETED),
            ),
        )
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }

        // Deleted row ignores both swipe directions.
        composeRule.onNodeWithText("m2@fastmail.com").performTouchInput { swipeRight() }
        composeRule.onNodeWithText("m2@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(0, repo.updateCalls)
        assertEquals(0, repo.archiveCalls)

        // Enter selection mode via long click, then attempt swipes on m1.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.isSelectionMode)

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(0, repo.updateCalls)
        assertEquals(0, repo.archiveCalls)
        assertEquals(EmailState.ENABLED, repo.emails.first().state)
    }

    @Test
    fun talkBackCustomActionsAndOverflowMenuRemainIntact() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }

        val rowNode = composeRule.onNode(hasText("m1@fastmail.com")).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertTrue(actions.any { it.label == string(R.string.action_pin) })
        assertTrue(actions.any { it.label == string(R.string.action_show_full_screen) })
        assertTrue(actions.any { it.label == string(R.string.context_disable_mask) })
        assertTrue(actions.any { it.label == string(R.string.email_detail_delete) })

        composeRule.onAllNodesWithContentDescription(string(R.string.list_more_actions))
            .onFirst()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.context_disable_mask)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertFalse(repo.emails.first().state.isActive)
    }

    @Test
    fun swipeToggleShowsPendingIndicatorBlocksDuplicateSwipesAndShowsUndoSnackbar() {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        repo.beforeUpdate = { gate.await() }
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { "m1" in viewModel.uiState.value.pendingMutationIds }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mask_row_pending_m1", useUnmergedTree = true).assertIsDisplayed()
        val rowNode = composeRule.onNode(hasText("m1@fastmail.com")).fetchSemanticsNode()
        assertEquals(
            string(R.string.state_working),
            rowNode.config.getOrNull(SemanticsProperties.StateDescription),
        )

        // Second swipe while in flight is blocked both by SwipeableMaskRow and ViewModel.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        assertEquals(1, repo.updateCalls)

        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.pendingMutationIds.isEmpty() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mask_row_pending_m1", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed()
    }

    @Test
    fun pausedMaskUnderActiveFilterLeavesListAndUndoRestoresIt() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        viewModel.onFilterChange(EmailFilter.ENABLED)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.selectedFilter == EmailFilter.ENABLED }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.filteredEmails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.filteredEmails.size == 2 }
        composeRule.waitForIdle()

        assertEquals(EmailState.ENABLED, repo.emails.first { it.id == "m1" }.state)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun undoRestoreFailureSurfacesErrorBanner() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()

        repo.failure = IOException("offline")
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.error_network)).assertIsDisplayed()
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
    }

    @Test
    fun stateToggleAndArchiveUndoSnackbarsCleanlySupersedeEachOther() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DISABLED),
            ),
        )
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }

        // First toggle: pause m1 -> shows paused snackbar.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()

        // Second toggle: enable m2 -> supersedes paused snackbar with enabled snackbar.
        composeRule.onNodeWithText("m2@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_enabled_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertDoesNotExist()

        // Archive m1 -> supersedes enabled snackbar with archived snackbar.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_archived_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_enabled_snackbar)).assertDoesNotExist()

        // Pause m2 -> supersedes archived snackbar with paused snackbar; tapping Undo restores m2 to ENABLED.
        composeRule.onNodeWithText("m2@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_archived_snackbar)).assertDoesNotExist()

        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(EmailState.ENABLED, repo.emails.first { it.id == "m2" }.state)
        assertEquals(EmailState.DELETED, repo.emails.first { it.id == "m1" }.state)
    }

    @Test
    fun startingSecondToggleOnSameMaskDismissesStaleUndoSnackbar() {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        // First toggle succeeds and shows Undo snackbar.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { repo.emails.first().state == EmailState.DISABLED }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed()

        // Start a second toggle on the same mask that parks in flight and will fail.
        repo.beforeUpdate = { gate.await() }
        repo.failure = IOException("offline")
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { "m1" in viewModel.uiState.value.pendingMutationIds }
        composeRule.waitForIdle()

        // Stale Undo snackbar for m1 is dismissed immediately when the newer mutation starts.
        composeRule.onNodeWithText(string(R.string.list_disabled_snackbar)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertDoesNotExist()

        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.pendingMutationIds.isEmpty() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.error_network)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertDoesNotExist()
    }

    @Test
    fun swipeCopyCopiesEmailToClipboardAndSettlesRow() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val swipeSetting = FakeSwipeActionSetting(
            initialStartToEnd = SwipeAction.COPY,
            initialEndToStart = SwipeAction.ARCHIVE,
        )
        val viewModel = createViewModel(repo, swipeSetting = swipeSetting)
        setListContent(viewModel)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitForIdle()

        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ClipboardManager::class.java)
        assertEquals("m1@fastmail.com", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, repo.updateCalls)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun swipeToggleDispatchesImmediatelyWhileSpringSettling() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel, reducedMotion = false)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }

            var peakLeft = initialLeft
            var dispatchedWhileDisplaced = false
            var observedMidSpringReturn = false
            repeat(80) {
                composeRule.mainClock.advanceTimeBy(16L)
                val currentLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
                if (repo.updateCalls == 1 && currentLeft > initialLeft + 1f) {
                    dispatchedWhileDisplaced = true
                }
                if (currentLeft > peakLeft) {
                    peakLeft = currentLeft
                } else if (
                    peakLeft > initialLeft + 10f &&
                    currentLeft < peakLeft - 1f &&
                    currentLeft > initialLeft + 1f
                ) {
                    observedMidSpringReturn = true
                }
            }
            assertTrue(
                "Expected TOGGLE_STATE to dispatch immediately on commit while row is still displaced",
                dispatchedWhileDisplaced,
            )
            assertTrue(
                "Expected row to spring-return over multiple frames (peakLeft=$peakLeft, initialLeft=$initialLeft)",
                observedMidSpringReturn,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { repo.updateCalls == 1 }
        composeRule.waitForIdle()

        assertEquals(EmailState.DISABLED, repo.emails.first().state)
        assertEquals(1, repo.updateCalls)
        val settledLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Expected row settled back at initialLeft=$initialLeft but was $settledLeft",
            abs(settledLeft - initialLeft) <= 1f,
        )
    }

    @Test
    fun manualClockCommitThenDisposeMidSpringStillDispatchesToggleAndPinOnce() {
        var showRow by mutableStateOf(true)
        var toggleCalls = 0
        var pinCalls = 0
        val email = mask("m1", state = EmailState.ENABLED)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides false) {
                    if (showRow) {
                        SwipeableMaskRow(
                            email = email,
                            index = 0,
                            count = 1,
                            selectionMode = false,
                            isPinned = false,
                            swipeStartToEnd = SwipeAction.TOGGLE_STATE,
                            swipeEndToStart = SwipeAction.PIN_UNPIN,
                            onTogglePin = { pinCalls++ },
                            onToggleState = { toggleCalls++ },
                            onRequestArchive = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                                    .testTag("dispose_row_content"),
                            ) {
                                Text(email.email)
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithTag("dispose_row_content").fetchSemanticsNode().boundsInRoot.left

        // Commit TOGGLE_STATE then immediately dispose the row while still mid-spring.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("dispose_row_content").performTouchInput { swipeRight() }

            var disposedMidSpring = false
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                if (!disposedMidSpring && toggleCalls == 1) {
                    val currentLeft = composeRule.onNodeWithTag("dispose_row_content").fetchSemanticsNode().boundsInRoot.left
                    assertTrue(
                        "Expected row to still be displaced mid-spring when disposed (currentLeft=$currentLeft, initialLeft=$initialLeft)",
                        currentLeft > initialLeft + 1f,
                    )
                    showRow = false
                    Snapshot.sendApplyNotifications()
                    composeRule.mainClock.advanceTimeByFrame()
                    disposedMidSpring = true
                    return@repeat
                }
            }
            assertTrue("Expected TOGGLE_STATE to commit and dispose mid-spring", disposedMidSpring)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertEquals("TOGGLE_STATE must fire exactly once even when disposed mid-spring", 1, toggleCalls)
        assertEquals(0, pinCalls)

        // Re-mount row and repeat for PIN_UNPIN (swipeLeft -> dispose mid-spring).
        showRow = true
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("dispose_row_content").performTouchInput { swipeLeft() }

            var disposedMidSpring = false
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                if (!disposedMidSpring && pinCalls == 1) {
                    val currentLeft = composeRule.onNodeWithTag("dispose_row_content").fetchSemanticsNode().boundsInRoot.left
                    assertTrue(
                        "Expected row to still be displaced left mid-spring when disposed (currentLeft=$currentLeft, initialLeft=$initialLeft)",
                        currentLeft < initialLeft - 1f,
                    )
                    showRow = false
                    Snapshot.sendApplyNotifications()
                    composeRule.mainClock.advanceTimeByFrame()
                    disposedMidSpring = true
                    return@repeat
                }
            }
            assertTrue("Expected PIN_UNPIN to commit and dispose mid-spring", disposedMidSpring)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertEquals("PIN_UNPIN must fire exactly once even when disposed mid-spring", 1, pinCalls)
        assertEquals(1, toggleCalls)
    }

    @Test
    fun restoringRowMidResetWithSaveableStateHolderDoesNotRefireCallback() {
        var showRow by mutableStateOf(true)
        var copyCalls = 0
        var toggleCalls = 0
        val email = mask("m1", state = EmailState.ENABLED)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides false) {
                    val stateHolder = rememberSaveableStateHolder()
                    if (showRow) {
                        stateHolder.SaveableStateProvider(key = email.id) {
                            SwipeableMaskRow(
                                email = email,
                                index = 0,
                                count = 1,
                                selectionMode = false,
                                isPinned = false,
                                swipeStartToEnd = SwipeAction.COPY,
                                swipeEndToStart = SwipeAction.TOGGLE_STATE,
                                onCopy = {
                                    copyCalls++
                                    true
                                },
                                onTogglePin = null,
                                onToggleState = { toggleCalls++ },
                                onRequestArchive = null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(72.dp)
                                        .testTag("restore_row_content"),
                                ) {
                                    Text(email.email)
                                }
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithTag("restore_row_content").fetchSemanticsNode().boundsInRoot.left

        // Commit COPY, dispose mid-reset while displaced, then restore under the same SaveableStateProvider key.
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("restore_row_content").performTouchInput { swipeRight() }

            var disposedMidReset = false
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                if (!disposedMidReset && copyCalls == 1) {
                    val currentLeft = composeRule.onNodeWithTag("restore_row_content").fetchSemanticsNode().boundsInRoot.left
                    assertTrue(
                        "Expected COPY row to be displaced mid-reset before disposal",
                        currentLeft > initialLeft + 1f,
                    )
                    showRow = false
                    Snapshot.sendApplyNotifications()
                    composeRule.mainClock.advanceTimeByFrame()
                    disposedMidReset = true
                    return@repeat
                }
            }
            assertTrue("Expected COPY to commit and dispose mid-reset", disposedMidReset)

            showRow = true
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertEquals("Restoring row mid-reset must not re-fire COPY", 1, copyCalls)
        val restoredCopyLeft = composeRule.onNodeWithTag("restore_row_content").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Restored row must start settled at initialLeft=$initialLeft but was $restoredCopyLeft",
            abs(restoredCopyLeft - initialLeft) <= 1f,
        )

        // Repeat for TOGGLE_STATE (swipeLeft -> dispose mid-reset -> restore under same saveable key).
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("restore_row_content").performTouchInput { swipeLeft() }

            var disposedMidReset = false
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                if (!disposedMidReset && toggleCalls == 1) {
                    val currentLeft = composeRule.onNodeWithTag("restore_row_content").fetchSemanticsNode().boundsInRoot.left
                    assertTrue(
                        "Expected TOGGLE_STATE row to be displaced left mid-reset before disposal",
                        currentLeft < initialLeft - 1f,
                    )
                    showRow = false
                    Snapshot.sendApplyNotifications()
                    composeRule.mainClock.advanceTimeByFrame()
                    disposedMidReset = true
                    return@repeat
                }
            }
            assertTrue("Expected TOGGLE_STATE to commit and dispose mid-reset", disposedMidReset)

            showRow = true
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertEquals("Restoring row mid-reset must not re-fire TOGGLE_STATE", 1, toggleCalls)
        assertEquals(1, copyCalls)
        val restoredToggleLeft = composeRule.onNodeWithTag("restore_row_content").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Restored row must start settled at initialLeft=$initialLeft but was $restoredToggleLeft",
            abs(restoredToggleLeft - initialLeft) <= 1f,
        )
    }

    @Test
    fun pendingFlipWhileDisplacedSettlesRowWithoutStickingOrFiring() {
        var isPending by mutableStateOf(false)
        var toggleCalls = 0
        val email = mask("m1", state = EmailState.ENABLED)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides false) {
                    SwipeableMaskRow(
                        email = email,
                        index = 0,
                        count = 1,
                        selectionMode = false,
                        isPinned = false,
                        isPending = isPending,
                        swipeStartToEnd = SwipeAction.TOGGLE_STATE,
                        swipeEndToStart = SwipeAction.NONE,
                        onTogglePin = null,
                        onToggleState = { toggleCalls++ },
                        onRequestArchive = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(72.dp)
                                .testTag("pending_row_content"),
                        ) {
                            Text(email.email)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithTag("pending_row_content").fetchSemanticsNode().boundsInRoot.left

        composeRule.mainClock.autoAdvance = false
        try {
            // Drag well past threshold, then flip isPending=true before release/commit completes.
            composeRule.onNodeWithTag("pending_row_content").performTouchInput {
                down(Offset(24f, centerY))
                advanceEventTime(16L)
                moveBy(Offset(width * 0.25f, 0f))
                advanceEventTime(16L)
                moveBy(Offset(width * 0.55f, 0f))
                advanceEventTime(16L)
            }
            composeRule.mainClock.advanceTimeByFrame()
            val draggedLeft = composeRule.onNodeWithTag("pending_row_content").fetchSemanticsNode().boundsInRoot.left
            assertTrue(
                "Expected row to be displaced during drag (draggedLeft=$draggedLeft, initialLeft=$initialLeft)",
                draggedLeft > initialLeft + 10f,
            )

            isPending = true
            Snapshot.sendApplyNotifications()
            composeRule.onNodeWithTag("pending_row_content").performTouchInput { up() }
            repeat(30) {
                composeRule.mainClock.advanceTimeBy(16L)
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertEquals("Pending row must not fire swipe callback", 0, toggleCalls)
        val settledLeft = composeRule.onNodeWithTag("pending_row_content").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Expected pending flip to settle row back to initialLeft=$initialLeft instead of sticking at $settledLeft",
            abs(settledLeft - initialLeft) <= 1f,
        )
    }

    @Test
    fun commitTriggeredPendingTransitionStillSpringSettlesRowAndFiresOnce() {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        repo.beforeUpdate = { gate.await() }
        val viewModel = createViewModel(repo)
        setListContent(viewModel, reducedMotion = false)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }

            var peakLeft = initialLeft
            var observedSpringReturnWhilePending = false
            repeat(80) {
                composeRule.mainClock.advanceTimeBy(16L)
                val currentLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
                val isPending = "m1" in viewModel.uiState.value.pendingMutationIds
                if (currentLeft > peakLeft) {
                    peakLeft = currentLeft
                } else if (
                    isPending &&
                    peakLeft > initialLeft + 10f &&
                    currentLeft < peakLeft - 1f &&
                    currentLeft > initialLeft + 1f
                ) {
                    observedSpringReturnWhilePending = true
                }
            }
            assertTrue(
                "Expected row to spring-return smoothly even after TOGGLE_STATE flips isPending=true",
                observedSpringReturnWhilePending,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()

        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        composeRule.onNodeWithTag("mask_row_pending_m1", useUnmergedTree = true).assertIsDisplayed()
        val settledLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Expected pending row settled at initialLeft=$initialLeft but was $settledLeft",
            abs(settledLeft - initialLeft) <= 1f,
        )
        assertEquals(1, repo.updateCalls)

        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.pendingMutationIds.isEmpty() }
        composeRule.waitForIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
    }

    @Test
    fun swipeCopyInvokesImmediatelyWhileSpringSettling() {
        val clipboard = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("clear", ""))

        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val swipeSetting = FakeSwipeActionSetting(
            initialStartToEnd = SwipeAction.COPY,
            initialEndToStart = SwipeAction.ARCHIVE,
        )
        val viewModel = createViewModel(repo, swipeSetting = swipeSetting)
        setListContent(viewModel, reducedMotion = false)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }

            var copiedWhileStillDisplaced = false
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString()
                val currentLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
                if (clipText == "m1@fastmail.com" && currentLeft > initialLeft + 1f) {
                    copiedWhileStillDisplaced = true
                    return@repeat
                }
            }
            assertTrue(
                "Expected COPY to write clipboard immediately while row is still spring-settling",
                copiedWhileStillDisplaced,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        composeRule.waitForIdle()
        assertEquals("m1@fastmail.com", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, repo.updateCalls)
        val settledLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
        assertTrue(
            "Expected row settled back at initialLeft=$initialLeft but was $settledLeft",
            abs(settledLeft - initialLeft) <= 1f,
        )
    }

    @Test
    fun reducedMotionSnapsInPlaceSwipeWithoutSpringSettle() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setListContent(viewModel, reducedMotion = true)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        val initialLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeRight() }

            var invokeFrameLeft: Float? = null
            repeat(60) {
                composeRule.mainClock.advanceTimeBy(16L)
                if (repo.updateCalls == 1 && invokeFrameLeft == null) {
                    invokeFrameLeft = composeRule.onNodeWithText("m1@fastmail.com").fetchSemanticsNode().boundsInRoot.left
                    return@repeat
                }
            }
            assertEquals("Expected reduced-motion swipe to invoke once", 1, repo.updateCalls)
            assertTrue(
                "Expected row snapped back to initialLeft=$initialLeft on invoke frame, was $invokeFrameLeft",
                invokeFrameLeft != null && abs(invokeFrameLeft!! - initialLeft) <= 1f,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        composeRule.waitForIdle()
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
        assertEquals(1, repo.updateCalls)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun swipeActionBackgroundEmphasizesColorsAndIconScaleAtThreshold() {
        var thresholdReached by mutableStateOf(false)
        lateinit var scheme: ColorScheme

        composeRule.setContent {
            FastMaskTheme {
                scheme = MaterialTheme.colorScheme
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .testTag("swipe_bg"),
                ) {
                    SwipeActionBackground(
                        action = SwipeAction.TOGGLE_STATE,
                        email = mask("m1", state = EmailState.ENABLED),
                        isPinned = false,
                        direction = SwipeToDismissBoxValue.StartToEnd,
                        isThresholdReached = thresholdReached,
                        reducedMotion = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mutedBitmap = composeRule.onNodeWithTag("swipe_bg").captureToImage().asAndroidBitmap()
        val mutedBg = scheme.surfaceContainerHighest.toArgb()
        assertEquals(mutedBg, mutedBitmap.getPixel(4, 4))
        val unscaledIconHeight = measureLeadingIconPixelHeight(mutedBitmap, mutedBg)

        thresholdReached = true
        composeRule.waitForIdle()

        val activeBitmap = composeRule.onNodeWithTag("swipe_bg").captureToImage().asAndroidBitmap()
        val activeBg = scheme.primaryContainer.toArgb()
        assertEquals(activeBg, activeBitmap.getPixel(4, 4))
        val scaledIconHeight = measureLeadingIconPixelHeight(activeBitmap, activeBg)

        assertTrue(
            "Expected icon pixel height to grow at threshold (unscaled=$unscaledIconHeight, scaled=$scaledIconHeight)",
            scaledIconHeight > unscaledIconHeight,
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun swipeActionBackgroundUnderReducedMotionAppliesTargetColorsImmediatelyWithoutIconScale() {
        var thresholdReached by mutableStateOf(false)
        lateinit var scheme: ColorScheme

        composeRule.setContent {
            FastMaskTheme {
                scheme = MaterialTheme.colorScheme
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .testTag("swipe_bg_reduced"),
                ) {
                    SwipeActionBackground(
                        action = SwipeAction.TOGGLE_STATE,
                        email = mask("m1", state = EmailState.ENABLED),
                        isPinned = false,
                        direction = SwipeToDismissBoxValue.StartToEnd,
                        isThresholdReached = thresholdReached,
                        reducedMotion = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(72.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val mutedBitmap = composeRule.onNodeWithTag("swipe_bg_reduced").captureToImage().asAndroidBitmap()
        val mutedBg = scheme.surfaceContainerHighest.toArgb()
        assertEquals(mutedBg, mutedBitmap.getPixel(4, 4))
        val beforeIconHeight = measureLeadingIconPixelHeight(mutedBitmap, mutedBg)

        composeRule.mainClock.autoAdvance = false
        try {
            thresholdReached = true
            Snapshot.sendApplyNotifications()
            composeRule.mainClock.advanceTimeByFrame()

            val activeBitmap = composeRule.onNodeWithTag("swipe_bg_reduced").captureToImage().asAndroidBitmap()
            val activeBg = scheme.primaryContainer.toArgb()
            assertEquals(activeBg, activeBitmap.getPixel(4, 4))
            val afterIconHeight = measureLeadingIconPixelHeight(activeBitmap, activeBg)
            assertEquals(
                "Expected icon scale to remain 1f under reduced motion",
                beforeIconHeight,
                afterIconHeight,
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun pinSwipeAcrossSectionsAndFilterRemovedToggleFireExactlyOnce() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository()
        val swipeSetting = FakeSwipeActionSetting(
            initialStartToEnd = SwipeAction.PIN_UNPIN,
            initialEndToStart = SwipeAction.TOGGLE_STATE,
        )
        val viewModel = createViewModel(repo, pinnedRepo = pinnedRepo, swipeSetting = swipeSetting)
        setListContent(viewModel, reducedMotion = false)

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        composeRule.waitForIdle()

        // Swipe m2 right to pin it (moves m2 across sections into Pinned). Must fire once, not unpin.
        composeRule.onNodeWithText("m2@fastmail.com").performTouchInput { swipeRight() }
        composeRule.waitUntil(timeoutMillis = 5_000) { "m2" in pinnedRepo.state.value }
        composeRule.waitForIdle()
        assertEquals(setOf("m2"), pinnedRepo.state.value)
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed()

        // Enable filter and swipe m1 left to pause (removes m1 from filtered list). Must fire once.
        viewModel.onFilterChange(EmailFilter.ENABLED)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.selectedFilter == EmailFilter.ENABLED }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { swipeLeft() }
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.filteredEmails.size == 1 }
        composeRule.waitForIdle()

        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.emails.first { it.id == "m1" }.state)
        composeRule.onNodeWithText("m1@fastmail.com").assertDoesNotExist()

        // Undo restores m1 to the list; restored row must not re-fire onDismiss.
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.filteredEmails.size == 2 }
        composeRule.waitForIdle()

        assertEquals(2, repo.updateCalls) // 1 pause + 1 undo restore, no spurious extra fire.
        assertEquals(EmailState.ENABLED, repo.emails.first { it.id == "m1" }.state)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }

    private fun measureLeadingIconPixelHeight(bitmap: android.graphics.Bitmap, backgroundArgb: Int): Int {
        // Leading icon sits within the start 48dp slice (20dp padding + 24dp icon) before the 8dp gap and label.
        val iconRegionRightPx = (bitmap.width * 48f / 411f).toInt().coerceAtMost(bitmap.width)
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        for (y in 0 until bitmap.height) {
            for (x in 0 until iconRegionRightPx) {
                if (bitmap.getPixel(x, y) != backgroundArgb) {
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        assertTrue("Expected non-background icon pixels in leading region", maxY >= minY)
        return maxY - minY + 1
    }
}
