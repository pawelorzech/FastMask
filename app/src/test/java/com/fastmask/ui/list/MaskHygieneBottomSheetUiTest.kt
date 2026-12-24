package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskHygieneBottomSheetUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun hygieneSheetShowsCountsGroupsDuplicatesNavigatesToDetailAndExposesSemantics() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "pending.com", createdAt = now.minusSeconds(20 * 86_400L)),
            mask("u1", email = "blank@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(60)),
            mask("dup1", email = "shop1@fastmail.com", state = EmailState.ENABLED, forDomain = "https://www.shop.com", createdAt = now.minusSeconds(5 * 86_400L)),
            mask("dup2", email = "shop2@fastmail.com", state = EmailState.ENABLED, forDomain = "http://shop.com", createdAt = now.minusSeconds(6 * 86_400L)),
            mask("dorm1", email = "old@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        var openedId: String? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    onOpenMask = { openedId = it.id },
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }

        // Bucket chips display accurate counts and TalkBack stateDescription.
        composeRule.onNodeWithTag("hygiene_bucket_pending")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.list_hygiene_selected_state)))
        composeRule.onNodeWithText("Pending (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Unlabeled (1)").assertIsDisplayed()
        composeRule.onNodeWithText("Duplicates (2)").assertIsDisplayed()
        composeRule.onNodeWithText("Dormant (1)").assertIsDisplayed()

        // Switch to Duplicates bucket and verify canonical host header + grouped rows.
        composeRule.onNodeWithTag("hygiene_bucket_duplicate_domains").performClick()
        composeRule.onNodeWithTag("hygiene_duplicate_host_shop.com").assertIsDisplayed()
        composeRule.onNodeWithText("shop.com (2)").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_dup1").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_dup2").assertIsDisplayed()

        // Tap a mask to navigate to its detail screen.
        composeRule.onNodeWithTag("hygiene_row_dup1").performClick()
        assertEquals("dup1", openedId)
    }

    @Test
    fun offlineAuditSheetShowsHintAndDisablesBulkButtons() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "pending.com", createdAt = now.minusSeconds(86_400L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = true,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_offline_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_archive").assertIsNotEnabled()
    }

    @Test
    fun topBarOpensAuditSheetRunsBulkDisableAndUndoRestoresPreviousState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L)),
                mask("p2", email = "pending2@fastmail.com", state = EmailState.PENDING, forDomain = "two.com", createdAt = now.minusSeconds(5 * 86_400L)),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }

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
        composeRule.waitForIdle()

        // Hygiene action exposes contentDescription, stateDescription, and badge dot.
        composeRule.onNodeWithContentDescription(string(R.string.list_hygiene_action_description))
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    string(R.string.list_hygiene_action_state_findings, 2),
                ),
            )
        composeRule.onNodeWithTag("hygiene_audit_badge", useUnmergedTree = true).assertIsDisplayed()

        // Open sheet, select all pending masks, and tap Turn off.
        composeRule.onNodeWithTag("hygiene_audit_action").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_select_all").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
        composeRule.waitForIdle()

        // Both masks were sent to repository as DISABLED and the existing Undo snackbar is visible.
        assertEquals(
            mapOf(
                "p1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "p2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        composeRule.onNodeWithText("2 masks disabled").assertIsDisplayed()

        // Tapping Undo restores both masks to their prior PENDING state.
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "p1" to UpdateMaskedEmailParams(state = EmailState.PENDING),
                "p2" to UpdateMaskedEmailParams(state = EmailState.PENDING),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun auditSheetDisabledOnlyBulkArchiveExecutesDirectlyEmitsUndoSnackbarAndRestoresState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("u1", email = "unlabeled1@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(200 * 86_400L)),
                mask("u2", email = "unlabeled2@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(210 * 86_400L)),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }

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
        composeRule.waitForIdle()

        // Open sheet (lands directly on Unlabeled bucket since it's the first non-empty bucket).
        composeRule.onNodeWithTag("hygiene_audit_action").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_u1").performClick()
        composeRule.onNodeWithTag("hygiene_checkbox_u2").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()

        // Sheet dismisses immediately with no confirmation dialog, masks archive, and Undo snackbar is shown.
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
        assertEquals(setOf("u1", "u2"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNodeWithText("2 masks archived").assertIsDisplayed()

        // Tap Undo to restore each mask's exact prior DISABLED state.
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "u1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "u2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun auditSheetActiveMaskBulkArchiveConfirmsBounceWarningBeforeArchivingAndRestoresState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("u1", email = "unlabeled1@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(200 * 86_400L)),
                mask("u2", email = "unlabeled2@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(210 * 86_400L)),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }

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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_audit_action").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_u1").performClick()
        composeRule.onNodeWithTag("hygiene_checkbox_u2").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()

        // Active mask u1 requires bounce confirmation before archiving; server is not called yet.
        composeRule.onNodeWithText("Archive 2 masks?").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_bulk_archive_dialog_message)).assertIsDisplayed()
        assertNull(repo.lastBatchArchiveIds)
        assertEquals(EmailState.ENABLED, repo.emails.first { it.id == "u1" }.state)

        // Cancelling keeps the sheet open and leaves active masks unarchived.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_bulk_archive_dialog_message)).assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        assertNull(repo.lastBatchArchiveIds)

        // Confirming dismisses the sheet, archives both masks, and emits the Undo snackbar.
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(string(R.string.email_detail_delete_confirm)).onLast().performClick()
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
        assertEquals(setOf("u1", "u2"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNodeWithText("2 masks archived").assertIsDisplayed()

        // Tap Undo to restore each mask's exact prior EmailState.
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "u1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "u2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun enteringSelectionModeClosesHygieneAuditSheet() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(86_400L)),
            ),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }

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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_audit_action").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()

        composeRule.runOnIdle { viewModel.enterSelectionMode("p1") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
    }

    @Test
    fun switchingBucketsAndTogglingSelectionTransitionsContentAndBulkFooter() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "pending.com", createdAt = now.minusSeconds(20 * 86_400L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Populated Pending bucket initially shows mask list and no bulk footer.
        composeRule.onNodeWithTag("hygiene_mask_list").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()

        // Selecting a mask animates HygieneBulkFooter in; deselecting animates it out.
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertIsDisplayed()

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()

        // Switching to an empty bucket transitions to hygiene_empty_bucket; switching back restores the list.
        composeRule.onNodeWithTag("hygiene_bucket_dormant").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_mask_list").assertDoesNotExist()

        composeRule.onNodeWithTag("hygiene_bucket_pending").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_mask_list").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertDoesNotExist()
    }

    @Test
    fun outgoingBucketSelectAllAndRowClicksDuringPausedClockTransitionDoNotSelectHiddenMasks() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "pending.com", createdAt = now.minusSeconds(20 * 86_400L)),
            mask("d1", email = "dormant@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        val openedIds = mutableListOf<String>()
        var lastDisabledIds: Set<String> = emptySet()
        var lastArchivedIds: Set<String> = emptySet()

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    onOpenMask = { openedIds += it.id },
                    onBulkDisable = { lastDisabledIds = it },
                    onBulkArchive = { lastArchivedIds = it },
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_p1").assertIsDisplayed()

        try {
            // Switch from Pending to empty Unlabeled bucket with the clock paused so the outgoing bucket stays composed.
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("hygiene_bucket_unlabeled").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Outgoing Pending select-all and row controls remain composed mid-transition but are gated off.
            composeRule.onNodeWithTag("hygiene_select_all")
                .assertIsNotEnabled()
                .performClick()
            composeRule.onNodeWithTag("hygiene_checkbox_p1")
                .assertIsNotEnabled()
                .performClick()
            composeRule.onNodeWithTag("hygiene_row_p1")
                .assertIsNotEnabled()
                .performClick()

            composeRule.mainClock.advanceTimeBy(1_000L)
            composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
            composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()
            assertEquals(emptyList<String>(), openedIds)
            assertEquals(emptySet<String>(), lastDisabledIds)
            assertEquals(emptySet<String>(), lastArchivedIds)

            // Return to Pending, let transition settle, then switch to populated Dormant bucket with paused clock.
            composeRule.mainClock.autoAdvance = true
            composeRule.onNodeWithTag("hygiene_bucket_pending").performClick()
            composeRule.waitForIdle()

            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("hygiene_bucket_dormant").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Invoking outgoing Pending select-all and checkbox must not select hidden p1 into Dormant's selection.
            composeRule.onAllNodesWithTag("hygiene_select_all")
                .filter(isNotEnabled())
                .assertCountEquals(1)
                .onFirst()
                .performClick()
            composeRule.onNodeWithTag("hygiene_checkbox_p1")
                .assertIsNotEnabled()
                .performClick()

            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()

            // Settling and selecting Dormant mask d1 only dispatches d1.
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_checkbox_d1").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
            composeRule.waitForIdle()

            assertEquals(setOf("d1"), lastDisabledIds)
            assertEquals(emptyList<String>(), openedIds)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
