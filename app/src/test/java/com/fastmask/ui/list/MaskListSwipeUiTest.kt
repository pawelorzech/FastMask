package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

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
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                FastMaskTheme {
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
            .getSystemService(android.content.ClipboardManager::class.java)
        assertEquals("m1@fastmail.com", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, repo.updateCalls)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }
}
