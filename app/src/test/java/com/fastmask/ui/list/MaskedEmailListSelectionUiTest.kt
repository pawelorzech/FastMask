package com.fastmask.ui.list

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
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
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskedEmailListSelectionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longPressEntersSelectionModeTapTogglesAndSelectAllSelectsVisible() {
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED),
            mask("m2", state = EmailState.DISABLED),
        )
        var openedId: String? = null
        var archiveRequested = false

        composeRule.setContent {
            FastMaskTheme {
                var state by remember { mutableStateOf(MaskedEmailListUiState(emails = masks)) }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = { openedId = it.id },
                    onRowCopy = { true },
                    onRowLongClick = { email ->
                        state = state.copy(isSelectionMode = true, selectedIds = state.selectedIds + email.id)
                    },
                    onRowToggleSelection = { email ->
                        val next = if (email.id in state.selectedIds) {
                            state.selectedIds - email.id
                        } else {
                            state.selectedIds + email.id
                        }
                        state = state.copy(selectedIds = next)
                    },
                    onEnterSelectionMode = { state = state.copy(isSelectionMode = true) },
                    onExitSelectionMode = { state = state.copy(isSelectionMode = false, selectedIds = emptySet()) },
                    onToggleSelectAllVisible = {
                        val visible = state.filteredEmails.map { it.id }.toSet()
                        val next = if (visible.all { it in state.selectedIds }) {
                            state.selectedIds - visible
                        } else {
                            state.selectedIds + visible
                        }
                        state = state.copy(selectedIds = next)
                    },
                    onBulkRequestArchive = { archiveRequested = true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        // Long-press first row to enter selection mode.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithTag("selection_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("bulk_action_bar").assertIsDisplayed()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertIsSelected()

        // Tap second row toggles selection instead of opening detail.
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(null, openedId)
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        // Verify unified action labels and tap Archive button in bottom bulk bar.
        composeRule.onNodeWithText("Turn on").assertIsDisplayed()
        composeRule.onNodeWithText("Turn off").assertIsDisplayed()
        composeRule.onNodeWithText("Archive").performClick()
        assertTrue(archiveRequested)

        // Exit selection mode via close button.
        composeRule.onNodeWithContentDescription("Exit selection").performClick()
        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("bulk_action_bar").assertDoesNotExist()
    }

    @Test
    fun systemBackDuringBulkWorkFollowedByPartialResultDoesNotLeakIntoNewSelection() {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
                mask("m3", state = EmailState.ENABLED),
            ),
        )
        repo.beforeBatchUpdate = { gate.await() }
        repo.batchResult = Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            FastMaskTheme {
                val state by viewModel.uiState.collectAsState()
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onFilterSelect = viewModel::onFilterChange,
                    onRowOpen = {},
                    onRowCopy = { true },
                    onRowLongClick = { email -> viewModel.enterSelectionMode(email.id) },
                    onRowToggleSelection = { email -> viewModel.toggleSelection(email.id) },
                    onEnterSelectionMode = { viewModel.enterSelectionMode() },
                    onExitSelectionMode = viewModel::exitSelectionMode,
                    onToggleSelectAllVisible = viewModel::toggleSelectAllVisible,
                    onBulkEnable = viewModel::bulkEnableSelected,
                    onBulkDisable = viewModel::bulkDisableSelected,
                    onBulkRequestArchive = viewModel::bulkArchiveSelected,
                    onReauthenticate = {},
                    onRefresh = viewModel::loadMaskedEmails,
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        // Wait for initial load, then select m1 and m2 and start a bulk disable.
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 3 }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithText("m2@fastmail.com").performClick()
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        composeRule.onNodeWithText("Turn off").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.isBulkUpdating }

        // Press system Back while the bulk update is in flight.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        assertFalse(viewModel.uiState.value.isSelectionMode)

        // Release the partial failure response after selection has been exited.
        gate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) { !viewModel.uiState.value.isBulkUpdating }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())

        // Long-pressing a new mask must select only that mask, not the stale failed ID.
        composeRule.onNodeWithText("m3@fastmail.com").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        assertEquals(setOf("m3"), viewModel.uiState.value.selectedIds)
    }

    @Test
    fun filterChangePrunesHiddenSelectionAndHidesBulkActionBar() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DISABLED),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            FastMaskTheme {
                val state by viewModel.uiState.collectAsState()
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onFilterSelect = viewModel::onFilterChange,
                    onRowOpen = {},
                    onRowCopy = { true },
                    onRowLongClick = { email -> viewModel.enterSelectionMode(email.id) },
                    onRowToggleSelection = { email -> viewModel.toggleSelection(email.id) },
                    onEnterSelectionMode = { viewModel.enterSelectionMode() },
                    onExitSelectionMode = viewModel::exitSelectionMode,
                    onToggleSelectAllVisible = viewModel::toggleSelectAllVisible,
                    onBulkEnable = viewModel::bulkEnableSelected,
                    onBulkDisable = viewModel::bulkDisableSelected,
                    onBulkRequestArchive = viewModel::bulkArchiveSelected,
                    onReauthenticate = {},
                    onRefresh = viewModel::loadMaskedEmails,
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithTag("bulk_action_bar").assertIsDisplayed()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()

        // Filter to Disabled so the selected Enabled mask is no longer visible.
        viewModel.onFilterChange(EmailFilter.DISABLED)
        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.selectedIds.isEmpty() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("bulk_action_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("selection_top_bar").assertIsDisplayed()
        composeRule.onNodeWithText("0 selected").assertIsDisplayed()
    }

    @Test
    fun bulkDisableShowsUndoSnackbarAndUndoRestoresPreviousStates() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.PENDING),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            FastMaskTheme {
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

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithText("m2@fastmail.com").performClick()
        composeRule.onNodeWithText("Turn off").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { repo.batchUpdateCalls == 1 }
        composeRule.onNodeWithText("2 masks disabled").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) { repo.batchUpdateCalls == 2 }
        assertEquals(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.PENDING),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun bulkActionBarShowsOfflineHintWhenOfflineAndHidesItOnline() {
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED),
            mask("m2", state = EmailState.DISABLED),
        )
        var cachedAt by mutableStateOf<Instant?>(Instant.now())

        composeRule.setContent {
            FastMaskTheme {
                val state = MaskedEmailListUiState(
                    emails = masks,
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                    cachedAt = cachedAt,
                )
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        composeRule.onNodeWithTag("bulk_offline_hint").assertIsDisplayed()
        composeRule.onNodeWithText("Offline · Reconnect to update selected masks").assertIsDisplayed()
        composeRule.onNodeWithText("Turn on").assertIsNotEnabled()
        composeRule.onNodeWithText("Turn off").assertIsNotEnabled()
        composeRule.onNodeWithText("Archive").assertIsNotEnabled()

        cachedAt = null
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("bulk_offline_hint").assertDoesNotExist()
    }

    @Test
    fun bulkActionBarOverflowsIntoMenuOnNarrowWidth() {
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED),
            mask("m2", state = EmailState.DISABLED),
        )
        var archiveClicked = false

        composeRule.setContent {
            FastMaskTheme {
                Box(modifier = Modifier.width(160.dp)) {
                    val state = MaskedEmailListUiState(
                        emails = masks,
                        isSelectionMode = true,
                        selectedIds = setOf("m1", "m2"),
                    )
                    MaskedEmailListContent(
                        uiState = state,
                        snackbarHostState = remember { SnackbarHostState() },
                        listState = rememberLazyListState(),
                        highlightEmail = null,
                        onSearchQueryChange = {},
                        onFilterSelect = {},
                        onRowOpen = {},
                        onRowCopy = { true },
                        onBulkRequestArchive = { archiveClicked = true },
                        onReauthenticate = {},
                        onRefresh = {},
                        onNavigateToCreate = {},
                        onRandomMask = {},
                        onNavigateToSettings = {},
                        onTutorialBounds = { _, _ -> },
                        demoBanner = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("bulk_action_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("bulk_action_overflow").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Archive")
            .filterToOne(hasAnyAncestor(isPopup()))
            .assertIsDisplayed()
            .performClick()
        assertTrue(archiveClicked)
    }
}
