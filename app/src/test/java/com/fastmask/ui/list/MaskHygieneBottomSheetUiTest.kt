package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.components.expressive.LocalReducedMotion
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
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
    fun pendingHygieneTriggerOpensAuditSheetRunsBulkDisableAndUndoRestoresPreviousState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L)),
                mask("p2", email = "pending2@fastmail.com", state = EmailState.PENDING, forDomain = "two.com", createdAt = now.minusSeconds(5 * 86_400L)),
            ),
        ).apply {
            beforeBatchUpdate = {
                val updates = lastBatchUpdates.orEmpty()
                emails = emails.map { email ->
                    updates[email.id]?.state?.let { newState -> email.copy(state = newState) } ?: email
                }
            }
        }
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
        var pendingHygieneAudit by mutableStateOf(false)
        var consumedCount = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingHygieneAudit = pendingHygieneAudit,
                    onHygieneAuditConsumed = {
                        consumedCount++
                        pendingHygieneAudit = false
                    },
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Hygiene action and badge dot are no longer rendered in NormalListTopBar.
        composeRule.onNodeWithTag("hygiene_audit_action").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_badge", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.list_hygiene_action_description)).assertDoesNotExist()

        // Open sheet via one-shot pending trigger, select all pending masks, and tap Turn off.
        pendingHygieneAudit = true
        composeRule.waitForIdle()
        assertEquals(1, consumedCount)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_select_all").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
        composeRule.waitForIdle()

        // Sheet stays open, resolved items are pruned, and Undo snackbar appears inside the sheet.
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()
        assertEquals(
            mapOf(
                "p1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "p2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        composeRule.onNode(
            hasText("2 masks disabled") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()

        // Tapping in-sheet Undo restores both masks to their prior PENDING state inside the open sheet.
        composeRule.onNode(
            hasText(string(R.string.list_undo)) and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "p1" to UpdateMaskedEmailParams(state = EmailState.PENDING),
                "p2" to UpdateMaskedEmailParams(state = EmailState.PENDING),
            ),
            repo.lastBatchUpdates,
        )
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_p1").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_p2").assertIsDisplayed()
    }

    @Test
    fun auditSheetDisabledOnlyBulkArchiveExecutesDirectlyEmitsUndoSnackbarAndRestoresState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("u1", email = "unlabeled1@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(200 * 86_400L)),
                mask("u2", email = "unlabeled2@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(210 * 86_400L)),
            ),
        ).apply {
            beforeBatchUpdate = {
                val archiveIds = lastBatchArchiveIds?.toSet().orEmpty()
                val updates = lastBatchUpdates.orEmpty()
                emails = emails.map { email ->
                    when {
                        email.id in updates -> updates[email.id]?.state?.let { email.copy(state = it) } ?: email
                        email.id in archiveIds -> email.copy(state = EmailState.DELETED)
                        else -> email
                    }
                }
            }
        }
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
        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_u1").performClick()
        composeRule.onNodeWithTag("hygiene_checkbox_u2").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()

        // Sheet stays open with no confirmation dialog, masks archive, and Undo snackbar appears inside the sheet.
        composeRule.onNodeWithText(string(R.string.list_bulk_archive_dialog_message)).assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        assertEquals(setOf("u1", "u2"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNode(
            hasText("2 masks archived") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()

        // Tap in-sheet Undo to restore each mask's exact prior DISABLED state inside the open sheet.
        composeRule.onNode(
            hasText(string(R.string.list_undo)) and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "u1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "u2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_u1").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_u2").assertIsDisplayed()
    }

    @Test
    fun auditSheetActiveMaskBulkArchiveConfirmsBounceWarningBeforeArchivingAndRestoresState() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("u1", email = "unlabeled1@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(200 * 86_400L)),
                mask("u2", email = "unlabeled2@fastmail.com", state = EmailState.DISABLED, forDomain = null, description = null, createdAt = now.minusSeconds(210 * 86_400L)),
            ),
        ).apply {
            beforeBatchUpdate = {
                val archiveIds = lastBatchArchiveIds?.toSet().orEmpty()
                val updates = lastBatchUpdates.orEmpty()
                emails = emails.map { email ->
                    when {
                        email.id in updates -> updates[email.id]?.state?.let { email.copy(state = it) } ?: email
                        email.id in archiveIds -> email.copy(state = EmailState.DELETED)
                        else -> email
                    }
                }
            }
        }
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

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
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

        // Confirming keeps the sheet open, archives both masks, and emits the Undo snackbar inside the sheet.
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(string(R.string.email_detail_delete_confirm)).onLast().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.list_bulk_archive_dialog_message)).assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        assertEquals(setOf("u1", "u2"), repo.lastBatchArchiveIds?.toSet())
        composeRule.onNode(
            hasText("2 masks archived") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()

        // Tap in-sheet Undo to restore each mask's exact prior EmailState inside the open sheet.
        composeRule.onNode(
            hasText(string(R.string.list_undo)) and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf(
                "u1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "u2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_u1").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_u2").assertIsDisplayed()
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

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()

        composeRule.runOnIdle { viewModel.enterSelectionMode("p1") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
    }

    @Test
    fun bulkCleanupAcrossMultipleBucketsShowsProgressAndStaysOpen() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val gate = CompletableDeferred<Unit>()
        var useGate = true
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L)),
                mask("d1", email = "dormant1@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L)),
            ),
        ).apply {
            beforeBatchUpdate = {
                if (useGate) {
                    useGate = false
                    gate.await()
                }
                val updates = lastBatchUpdates.orEmpty()
                val archiveIds = lastBatchArchiveIds?.toSet().orEmpty()
                emails = emails.map { email ->
                    when {
                        email.id in updates -> updates[email.id]?.state?.let { email.copy(state = it) } ?: email
                        email.id in archiveIds -> email.copy(state = EmailState.DELETED)
                        else -> email
                    }
                }
            }
        }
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

        // Open sheet on Pending bucket and start bulk disable while request is held in flight.
        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
        composeRule.waitForIdle()

        // Progress indicator is rendered inside HygieneBulkFooter while in flight.
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_progress").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsNotEnabled()

        // Release request: Pending clears, sheet stays open, and user switches directly to Dormant.
        gate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pending (0)").assertIsDisplayed()
        composeRule.onNode(
            hasText("1 mask disabled") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()

        composeRule.onNodeWithTag("hygiene_bucket_dormant").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_d1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText(string(R.string.email_detail_delete_confirm)) and !hasTestTag("hygiene_bulk_archive"),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Dormant (0)").assertIsDisplayed()
        composeRule.onNode(
            hasText("1 mask archived") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()
    }

    @Test
    fun closingSheetDuringInFlightBulkShowsUndoOnceOnMainScreen() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val gate = CompletableDeferred<Unit>()
        var useGate = true
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L)),
            ),
        ).apply {
            beforeBatchUpdate = {
                if (useGate) {
                    useGate = false
                    gate.await()
                }
            }
        }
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

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
        composeRule.waitForIdle()

        // Close the sheet while the bulk disable request is still running.
        composeRule.onNodeWithTag("hygiene_close_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()

        // Complete the request and verify Undo appears once on the main screen.
        gate.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("1 mask disabled").assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            mapOf("p1" to UpdateMaskedEmailParams(state = EmailState.PENDING)),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun compactScreenOpeningMaskRestoresHygieneSheetOnSameBucketWithUpdatedCounts() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val unlabeled = mask("u1", email = "blank@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(60))
        val dormant = mask("d1", email = "old@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L))
        val repo = FakeMaskedEmailRepository(emails = listOf(unlabeled, dormant))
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
        val lifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }
        var navigatedId: String? = null

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = { navigatedId = it },
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        inPane = false,
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open sheet, select Unlabeled bucket, and tap the unlabeled mask.
        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_row_u1").performClick()
        composeRule.waitForIdle()

        assertEquals("u1", navigatedId)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()

        // Simulate navigating to detail, labeling the mask, and pressing Back to resume the list screen.
        composeRule.runOnIdle {
            lifecycleOwner.registry.currentState = Lifecycle.State.CREATED
            val updated = unlabeled.copy(forDomain = "labeled.com")
            repo.emails = listOf(updated, dormant)
            repo.emitChange(MaskedEmailChange.Upserted(updated))
            lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()

        // Sheet reopens on Unlabeled bucket with refreshed counts.
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.list_hygiene_selected_state)))
        composeRule.onNodeWithText("Unlabeled (0)").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
    }

    @Test
    fun expandedTwoPaneOpeningMaskDismissesSheetAndReopeningRestoresLastBucket() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(86_400L)),
                mask("d1", email = "old@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L)),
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
        var navigatedId: String? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = { navigatedId = it },
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    inPane = true,
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bucket_dormant").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_row_d1").performClick()
        composeRule.waitForIdle()

        assertEquals("d1", navigatedId)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()

        // Reopening restores the Dormant bucket rather than resetting to Pending.
        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bucket_dormant")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.list_hygiene_selected_state)))
    }

    @Test
    fun bulkFailureWhileSheetOpenShowsErrorSnackbarInsideSheet() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(86_400L)),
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

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        repo.failure = IOException("network down")
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_disable").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNode(
            hasText(string(R.string.error_network)) and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()
    }

    @Test
    fun sameBucketStateRestorationPreservesSelectionAndArchiveConfirmation() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L)),
            mask("d1", email = "dormant1@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        var selectedBucket by mutableStateOf(MaskHygieneBucket.PENDING)
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    selectedBucket = selectedBucket,
                    onSelectBucket = { selectedBucket = it },
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Select a mask and open the archive confirmation dialog.
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_archive").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Archive 1 mask?").assertIsDisplayed()

        // Emulate rotation / saved-instance-state restoration on the same bucket.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Archive 1 mask?").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_checkbox_p1")
            .assert(isOn())

        // An actual bucket transition clears selection and archive confirmation.
        composeRule.runOnIdle { selectedBucket = MaskHygieneBucket.DORMANT }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Archive 1 mask?").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()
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

    @Test
    fun closeButtonAnimatesHideBeforeInvokingDismissAndGuardsDoubleTap() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val report = MaskHygieneAnalyzer.analyze(
            listOf(mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, createdAt = now)),
            now,
        )
        var visible by mutableStateOf(true)
        var dismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneBottomSheet(
                    visible = visible,
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onDismiss = {
                        dismissCalls++
                        visible = false
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("hygiene_close_button").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Still hiding: onDismiss has not fired yet, and a repeated tap is ignored.
            assertEquals(0, dismissCalls)
            composeRule.onNodeWithTag("hygiene_audit_sheet").assertExists()
            composeRule.onNodeWithTag("hygiene_close_button").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
            assertEquals(1, dismissCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun hygieneSheetPendingBucketBulkDeleteConfirmsDestroysAndShowsNoUndoSnackbar() {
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

        composeRule.runOnIdle { viewModel.openHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_select_all").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsDisplayed().performClick()

        // Destructive confirmation dialog appears with plural count.
        composeRule.onNodeWithText("Delete 2 masks permanently?").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_destroy_confirm)).performClick()
        composeRule.waitForIdle()

        assertEquals(1, repo.batchDestroyCalls)
        assertEquals(setOf("p1", "p2"), repo.lastBatchDestroyIds?.toSet())
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        composeRule.onNode(
            hasText("2 masks deleted permanently") and hasAnyAncestor(hasTestTag("hygiene_snackbar_host")),
        ).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertDoesNotExist()
    }

    @Test
    fun hygieneSheetHidesBulkDeleteWhenSelectedMaskHasReceivedMailAndDisablesWhenOfflineOrLocked() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "pending.com", createdAt = now.minusSeconds(10 * 86_400L), lastMessageAt = null),
            mask("u1", email = "used@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(5 * 86_400L), lastMessageAt = now.minusSeconds(3_600L)),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        var offline by mutableStateOf(false)
        var pendingIds by mutableStateOf(emptySet<String>())

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = offline,
                    pendingMutationIds = pendingIds,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onBulkDelete = {},
                    onClose = {},
                )
            }
        }

        // Pending mask with lastMessageAt == null shows Delete enabled.
        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsDisplayed()

        // PendingMutationLock disables Delete.
        pendingIds = setOf("p1")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsNotEnabled()

        // Offline disables Delete.
        pendingIds = emptySet()
        offline = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsNotEnabled()

        // Switching to Unlabeled mask with lastMessageAt != null hides Delete.
        offline = false
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_u1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertDoesNotExist()
    }

    @Test
    fun stackedFooterAtLargeFontScaleRendersActionsInOrderAndInvokesCallbacks() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask(
                "p1",
                email = "pending@fastmail.com",
                state = EmailState.PENDING,
                forDomain = "pending.com",
                createdAt = now.minusSeconds(10 * 86_400L),
                lastMessageAt = null,
            ),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        var disabledIds: Set<String>? = null
        var archivedIds: Set<String>? = null
        var deletedIds: Set<String>? = null

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                FastMaskTheme {
                    MaskHygieneSheetContent(
                        report = report,
                        isBulkUpdating = false,
                        isOffline = false,
                        onOpenMask = {},
                        onBulkDisable = { disabledIds = it },
                        onBulkArchive = { archivedIds = it },
                        onBulkDelete = { deletedIds = it },
                        onClose = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.waitForIdle()

        val disableNode = composeRule.onNodeWithTag("hygiene_bulk_disable")
            .assertIsDisplayed()
            .assertIsEnabled()
        val archiveNode = composeRule.onNodeWithTag("hygiene_bulk_archive")
            .assertIsDisplayed()
            .assertIsEnabled()
        val deleteNode = composeRule.onNodeWithTag("hygiene_bulk_delete")
            .assertIsDisplayed()
            .assertIsEnabled()

        val disableBounds = disableNode.fetchSemanticsNode().boundsInRoot
        val archiveBounds = archiveNode.fetchSemanticsNode().boundsInRoot
        val deleteBounds = deleteNode.fetchSemanticsNode().boundsInRoot

        assertTrue("Disable should appear to the left of Archive", disableBounds.right <= archiveBounds.left)
        assertTrue("Delete should be stacked below Disable", deleteBounds.top >= disableBounds.bottom)
        assertTrue("Delete should be stacked below Archive", deleteBounds.top >= archiveBounds.bottom)
        assertTrue("Stacked Delete should span wider than Disable", deleteBounds.width > disableBounds.width)
        assertTrue("Stacked Delete should span wider than Archive", deleteBounds.width > archiveBounds.width)

        disableNode.performClick()
        assertEquals(setOf("p1"), disabledIds)

        archiveNode.performClick()
        composeRule.onAllNodesWithText(string(R.string.email_detail_delete_confirm)).onLast().performClick()
        assertEquals(setOf("p1"), archivedIds)

        deleteNode.performClick()
        composeRule.onNodeWithText(string(R.string.email_detail_destroy_confirm)).performClick()
        assertEquals(setOf("p1"), deletedIds)
    }

    @Test
    fun stackedFooterAtLargeFontScaleHidesDeleteWhenMaskReceivedMailAndDisablesWhenOfflineOrUpdating() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val masks = listOf(
            mask(
                "p1",
                email = "pending@fastmail.com",
                state = EmailState.PENDING,
                forDomain = "pending.com",
                createdAt = now.minusSeconds(10 * 86_400L),
                lastMessageAt = null,
            ),
            mask(
                "u1",
                email = "used@fastmail.com",
                state = EmailState.ENABLED,
                forDomain = null,
                description = null,
                createdAt = now.minusSeconds(5 * 86_400L),
                lastMessageAt = now.minusSeconds(3_600L),
            ),
        )
        val report = MaskHygieneAnalyzer.analyze(masks, now)
        var offline by mutableStateOf(false)
        var updating by mutableStateOf(false)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 1.3f),
            ) {
                FastMaskTheme {
                    MaskHygieneSheetContent(
                        report = report,
                        isBulkUpdating = updating,
                        isOffline = offline,
                        onOpenMask = {},
                        onBulkDisable = {},
                        onBulkArchive = {},
                        onBulkDelete = {},
                        onClose = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_archive").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsDisplayed().assertIsEnabled()

        // Offline disables all three stacked footer actions.
        offline = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_offline_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_archive").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsNotEnabled()

        // Updating disables all three stacked footer actions and shows progress.
        offline = false
        updating = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_progress").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_archive").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertIsNotEnabled()

        // Selecting a mask with lastMessageAt != null hides Delete cleanly in the stacked layout.
        updating = false
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_checkbox_u1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_bulk_disable").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_archive").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("hygiene_bulk_delete").assertDoesNotExist()
    }

    @Test
    fun clearingFinalMaskCrossfadesWhenMotionEnabledAndSnapsUnderReducedMotion() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val initialMask = mask(
            "p1",
            email = "pending@fastmail.com",
            state = EmailState.PENDING,
            forDomain = "pending.com",
            createdAt = now.minusSeconds(10 * 86_400L),
        )
        var reducedMotion by mutableStateOf(false)
        var report by mutableStateOf(MaskHygieneAnalyzer.analyze(listOf(initialMask), now))

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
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
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_mask_list").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertDoesNotExist()

        try {
            // With motion enabled, clearing the last mask keeps both list (fading out) and empty state (fading in)
            // mounted on an intermediate animation frame before settling to empty.
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                report = MaskHygieneAnalyzer.analyze(emptyList(), now)
                Snapshot.sendApplyNotifications()
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithTag("hygiene_mask_list").assertExists()
            composeRule.onNodeWithTag("hygiene_empty_bucket").assertExists()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hygiene_mask_list").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()

            // Restore the mask and enable reduced motion: clearing the last mask switches immediately.
            composeRule.runOnIdle {
                reducedMotion = true
                report = MaskHygieneAnalyzer.analyze(listOf(initialMask), now)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("hygiene_mask_list").assertIsDisplayed()

            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                report = MaskHygieneAnalyzer.analyze(emptyList(), now)
                Snapshot.sendApplyNotifications()
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithTag("hygiene_mask_list").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_empty_bucket").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun hygieneSheetRespectsReducedMotionForBucketSwitchItemUpdateAndFooterVisibility() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val p1 = mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "one.com", createdAt = now.minusSeconds(10 * 86_400L))
        val p2 = mask("p2", email = "pending2@fastmail.com", state = EmailState.PENDING, forDomain = "two.com", createdAt = now.minusSeconds(5 * 86_400L))
        val d1 = mask("d1", email = "dormant@fastmail.com", state = EmailState.ENABLED, forDomain = "old.com", createdAt = now.minusSeconds(200 * 86_400L))
        var report by mutableStateOf(MaskHygieneAnalyzer.analyze(listOf(p1, p2, d1), now))

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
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
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_row_p1").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_p2").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()

        try {
            composeRule.mainClock.autoAdvance = false

            // Footer visibility snaps in and out without intermediate exit frames under reduced motion.
            composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("hygiene_bulk_bar").assertIsDisplayed()

            composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()

            // Removing one item from the list updates immediately without leaving a fading-out row behind.
            composeRule.runOnIdle {
                report = MaskHygieneAnalyzer.analyze(listOf(p2, d1), now)
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("hygiene_row_p1").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_row_p2").assertIsDisplayed()

            // Switching buckets settles immediately without keeping the previous bucket mounted.
            composeRule.onNodeWithTag("hygiene_bucket_dormant").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("hygiene_row_p2").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_row_d1").assertIsDisplayed()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun hygieneSheetLoadingStateHidesStaleRowsDisablesBucketChipsAndKeepsCloseEnabled() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val dormant = mask(
            id = "d1",
            email = "dormant@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "old.com",
            createdAt = now.minusSeconds(200 * 86_400L),
        )
        val staleReport = MaskHygieneAnalyzer.analyze(listOf(dormant), now)
        var closeClicked = false

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = staleReport,
                    isBulkUpdating = false,
                    isOffline = false,
                    isLoading = true,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = { closeClicked = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_loading_state").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_row_d1").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_mask_list").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_empty_bucket").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_bulk_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_bucket_dormant").assertIsNotEnabled()
        composeRule.onNodeWithTag("hygiene_close_button").assertIsEnabled().performClick()
        assertTrue(closeClicked)
    }
}
