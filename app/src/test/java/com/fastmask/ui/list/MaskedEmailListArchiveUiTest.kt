package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.mask
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskedEmailListArchiveUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        watchedRepo: com.fastmask.testutil.FakeWatchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
    ): MaskedEmailListViewModel =
        MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = watchedRepo,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

    @Test
    fun singleMaskOverflowArchiveExecutesDirectlyShowsUndoSnackbarAndRestoresPreviousState() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DISABLED)),
        )
        val viewModel = createViewModel(repo)

        composeRule.setContent {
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

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }

        // Open row overflow menu: disabled mask shows "Turn on" and "Archive mask".
        composeRule.onAllNodesWithContentDescription(string(R.string.list_more_actions))
            .onFirst()
            .performClick()
        composeRule.onNodeWithText("Turn on").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_delete)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // No confirmation dialog appears; mask is archived immediately and Undo snackbar is shown.
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals(EmailState.DELETED, repo.emails.first().state)
        composeRule.onNodeWithText(string(R.string.list_archived_snackbar)).assertIsDisplayed()

        // Tapping Undo restores the mask to its prior Off (DISABLED) state.
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(EmailState.DISABLED, repo.emails.first().state)
    }

    @Test
    fun disabledOnlyBulkArchiveExecutesDirectlyShowsUndoSnackbarAndRestoresPreviousStates() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.DISABLED),
                mask("m2", state = EmailState.DISABLED),
            ),
        )
        val viewModel = createViewModel(repo)

        composeRule.setContent {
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

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithText("m2@fastmail.com").performClick()
        composeRule.onNodeWithText("Archive").performClick()
        composeRule.waitForIdle()

        // Already-disabled masks do not change mail delivery: no confirmation dialog appears.
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("bulk_action_bar").assertDoesNotExist()
        assertEquals(setOf("m1", "m2"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNodeWithText("2 masks archived").assertIsDisplayed()

        // Tapping Undo restores every mask to its exact prior DISABLED state.
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun activeMaskBulkArchiveConfirmsBounceWarningBeforeArchivingAndSupportsUndo() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DISABLED),
                mask("m3", state = EmailState.PENDING),
            ),
        )
        val viewModel = createViewModel(repo)

        composeRule.setContent {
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

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 3 }

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithText("m2@fastmail.com").performClick()
        composeRule.onNodeWithText("m3@fastmail.com").performClick()
        composeRule.onNodeWithText("Archive").performClick()
        composeRule.waitForIdle()

        // Active masks (ENABLED / PENDING) require explicit bounce warning before archiving.
        composeRule.onNode(isDialog()).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_bulk_archive_dialog_message)).assertIsDisplayed()
        assertNull(repo.lastBatchArchiveIds)
        assertEquals(EmailState.ENABLED, repo.emails.first { it.id == "m1" }.state)
        assertEquals(EmailState.PENDING, repo.emails.first { it.id == "m3" }.state)

        // Cancelling leaves active masks untouched and keeps selection mode open.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertNull(repo.lastBatchArchiveIds)
        composeRule.onNodeWithTag("bulk_action_bar").assertIsDisplayed()

        // Confirming executes the batch archive, exits selection mode, and shows Undo.
        composeRule.onNodeWithText("Archive").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(string(R.string.email_detail_delete_confirm)).onLast().performClick()
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("bulk_action_bar").assertDoesNotExist()
        assertEquals(setOf("m1", "m2", "m3"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNodeWithText("3 masks archived").assertIsDisplayed()

        // Tapping Undo restores every mask to its exact prior EmailState.
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "m3" to UpdateMaskedEmailParams(state = EmailState.PENDING),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun multiMaskBulkArchiveUndoRestoresPriorStatesAndWatchWatermarks() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DISABLED),
            ),
        )
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1_500L, "m2" to -1L),
        )
        val viewModel = createViewModel(repo, watchedRepo)

        composeRule.setContent {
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

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }

        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithText("m2@fastmail.com").performClick()
        composeRule.onNodeWithText("Archive").performClick()
        composeRule.waitForIdle()

        // Confirm bulk archive in dialog.
        composeRule.onNode(
            hasText(string(R.string.email_detail_delete_confirm)) and hasAnyAncestor(isDialog()),
        ).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("m1", "m2"), repo.lastBatchArchiveIds?.toSet())
        assertTrue(runBlocking { watchedRepo.currentWatermarks().isEmpty() })

        // Tapping Undo restores both prior EmailStates and exact watch watermarks.
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        assertEquals(
            mapOf("m1" to 1_500L, "m2" to -1L),
            runBlocking { watchedRepo.currentWatermarks() },
        )
    }

    @Test
    fun singleMaskArchiveResultUndoRestoresPriorStateAndWatchWatermark() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED)),
        )
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = emptyMap(),
            currentOwner = "owner-a",
            currentGeneration = 2L,
        )
        val viewModel = createViewModel(repo, watchedRepo)
        val archivedResult = ListResult.Archived(
            id = "m1",
            previousState = EmailState.DISABLED,
            removedWatchWatermark = 3_456L,
            removedWatchOwner = "owner-a",
            removedWatchGeneration = 2L,
        )

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = archivedResult,
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.onNodeWithText(string(R.string.list_undo)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals("m1", repo.lastUpdateId)
        assertEquals(UpdateMaskedEmailParams(state = EmailState.DISABLED), repo.lastUpdateParams)
        assertEquals(
            mapOf("m1" to 3_456L),
            runBlocking { watchedRepo.currentWatermarks() },
        )
    }
}
