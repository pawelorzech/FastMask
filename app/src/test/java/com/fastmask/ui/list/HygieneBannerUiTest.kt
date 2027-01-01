package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class HygieneBannerUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        sessionRepo: FakeSessionRepository,
        clockMillis: () -> Long = { BASE_NOW_MILLIS },
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = sessionRepo,
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    ).also {
        it.clockMillis = clockMillis
    }

    private fun setListScreen(
        viewModel: MaskedEmailListViewModel,
        reducedMotion: Boolean = true,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(LocalReducedMotion provides reducedMotion) {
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
        }
        composeRule.waitForIdle()
    }

    @Test
    fun showsFlaggedCountOpensFirstNonEmptyBucketAndKeepsThreeActionTopBar() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                // Unlabeled mask (second bucket, while Pending is empty).
                mask("u1", email = "unlabeled1@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now),
                mask("u2", email = "unlabeled2@fastmail.com", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(60)),
                mask("ok", email = "clean@fastmail.com", state = EmailState.ENABLED, forDomain = "example.com", description = "Clean", createdAt = now.minusSeconds(120), lastMessageAt = now),
            ),
        )
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        val expectedTitle = appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 2, 2)
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
        composeRule.onNodeWithText(expectedTitle).assertIsDisplayed()

        // Both Review and Dismiss controls meet 48dp minimum touch targets.
        composeRule.onNodeWithTag("hygiene_banner_review")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule.onNodeWithTag("hygiene_banner_dismiss")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        // Top bar continues to show only Random mask, Sort, and Settings (no hygiene action icon).
        composeRule.onNodeWithContentDescription(appContext.getString(R.string.list_hygiene_action_description))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(appContext.getString(R.string.list_random_mask))
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(appContext.getString(R.string.settings_title))
            .assertIsDisplayed()

        // Tapping Review opens MaskHygieneBottomSheet directly on the first non-empty bucket (Unlabeled).
        composeRule.onNodeWithTag("hygiene_banner_review").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                appContext.getString(R.string.list_hygiene_selected_state),
            ),
        )
    }

    @Test
    fun dismissHidesImmediatelyPersistsSnapshotAndResurfacesOnNewFindingOrCooldown() {
        var nowMillis = BASE_NOW_MILLIS
        val now = Instant.ofEpochMilli(nowMillis)
        val initialEmails = listOf(
            mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now),
            mask("ok", email = "clean@fastmail.com", state = EmailState.ENABLED, forDomain = "b.com", description = "B", createdAt = now, lastMessageAt = now),
        )
        val repo = FakeMaskedEmailRepository(emails = initialEmails)
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo, clockMillis = { nowMillis })
        setListScreen(viewModel)

        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // Dismiss hides banner immediately and records snooze snapshot.
        composeRule.onNodeWithTag("hygiene_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
        assertEquals(1, sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        assertEquals(nowMillis, sessionRepo.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        // Adding a new flagged mask increases totalFlaggedCount (1 -> 2) and resurfaces banner.
        composeRule.runOnIdle {
            repo.emails = initialEmails + mask(
                "p2",
                email = "pending2@fastmail.com",
                state = EmailState.PENDING,
                forDomain = "c.com",
                description = "C",
                createdAt = now,
            )
            viewModel.loadMaskedEmails()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
        composeRule.onNodeWithText(
            appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 2, 2),
        ).assertIsDisplayed()

        // Dismiss again at count = 2.
        composeRule.onNodeWithTag("hygiene_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()

        // Advancing clock past cooldown and resuming resurfaces banner without count increase.
        nowMillis += AccountOnboardingState.HYGIENE_BANNER_COOLDOWN_MS
        composeRule.runOnIdle { viewModel.onScreenResumed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
    }

    @Test
    fun suppressedDuringWorkflowTipSelectionModeSearchAndZeroFindings() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val pendingMask = mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now)
        val cleanMask = mask("ok", email = "clean@fastmail.com", state = EmailState.ENABLED, forDomain = "b.com", description = "B", createdAt = now, lastMessageAt = now)
        val repo = FakeMaskedEmailRepository(emails = listOf(pendingMask, cleanMask))
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = false),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        // Suppressed while WorkflowTipCard is visible (never stacked).
        composeRule.onNodeWithTag("workflow_tip_card").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()

        // Dismissing WorkflowTipCard reveals HygieneBanner.
        composeRule.onNodeWithTag("workflow_tip_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // Entering selection mode hides HygieneBanner; exiting restores it.
        composeRule.runOnIdle { viewModel.enterSelectionMode(cleanMask.id) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()

        composeRule.runOnIdle { viewModel.exitSelectionMode() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // Non-blank search query hides HygieneBanner; clearing restores it.
        composeRule.runOnIdle { viewModel.onSearchQueryChange("clean") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()

        composeRule.runOnIdle { viewModel.onSearchQueryChange("") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // Resolving all findings hides HygieneBanner cleanly.
        composeRule.runOnIdle {
            repo.emails = listOf(cleanMask)
            viewModel.loadMaskedEmails()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
    }

    @Test
    fun rendersAndDismissesInDemoModeWhenDemoMasksHaveFindings() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("d1", email = "demo.pending@fastmask.com", state = EmailState.PENDING, forDomain = "demo.com", description = "Demo", createdAt = now),
            ),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        composeRule.onNodeWithTag("hygiene_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
        assertNotNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedAtMillis)
    }

    @Test
    fun shouldShowHygieneBannerPureDecisionRules() {
        val findings = MaskHygieneSummary(pendingCount = 2, totalFlaggedCount = 2)
        val empty = MaskHygieneSummary()
        val now = 1_000_000_000L

        assertFalse(
            shouldShowHygieneBanner(
                session = Session.SIGNED_OUT,
                hygieneSummary = findings,
                accountOnboarding = AccountOnboardingState(),
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now,
            ),
        )
        assertFalse(
            shouldShowHygieneBanner(
                session = Session.ACCOUNT,
                hygieneSummary = empty,
                accountOnboarding = AccountOnboardingState(),
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now,
            ),
        )
        assertTrue(
            shouldShowHygieneBanner(
                session = Session.DEMO,
                hygieneSummary = findings,
                accountOnboarding = AccountOnboardingState(),
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now,
            ),
        )
        val snoozed = AccountOnboardingState(
            hygieneBannerDismissedCount = 2,
            hygieneBannerDismissedAtMillis = now,
        )
        assertFalse(
            shouldShowHygieneBanner(
                session = Session.ACCOUNT,
                hygieneSummary = findings,
                accountOnboarding = snoozed,
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now + AccountOnboardingState.HYGIENE_BANNER_COOLDOWN_MS - 1L,
            ),
        )
        assertTrue(
            shouldShowHygieneBanner(
                session = Session.ACCOUNT,
                hygieneSummary = findings,
                accountOnboarding = snoozed,
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now + AccountOnboardingState.HYGIENE_BANNER_COOLDOWN_MS,
            ),
        )
        assertTrue(
            shouldShowHygieneBanner(
                session = Session.ACCOUNT,
                hygieneSummary = MaskHygieneSummary(pendingCount = 3, totalFlaggedCount = 3),
                accountOnboarding = snoozed,
                showWorkflowTip = false,
                isSelectionMode = false,
                isSearching = false,
                nowMillis = now + 1_000L,
            ),
        )
    }

    @Test
    fun outgoingBannerIsDisabledAndHiddenDuringAnimatedExit() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val pendingMask = mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now)
        val cleanMask = mask("ok", email = "clean@fastmail.com", state = EmailState.ENABLED, forDomain = "b.com", description = "B", createdAt = now, lastMessageAt = now)
        val repo = FakeMaskedEmailRepository(emails = listOf(pendingMask, cleanMask))
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel, reducedMotion = false)

        // 1. Trigger AnimatedVisibility exit via selection mode and verify controls are disabled/hidden mid-exit.
        val reviewCenter = composeRule.onNodeWithTag("hygiene_banner_review").fetchSemanticsNode().boundsInRoot.center
        val dismissCenter = composeRule.onNodeWithTag("hygiene_banner_dismiss").fetchSemanticsNode().boundsInRoot.center

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnUiThread { viewModel.enterSelectionMode(cleanMask.id) }
            composeRule.mainClock.advanceTimeBy(48L)

            composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_review").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_dismiss").assertDoesNotExist()

            composeRule.onRoot().performTouchInput { click(dismissCenter) }
            composeRule.onRoot().performTouchInput { click(reviewCenter) }
            composeRule.mainClock.advanceTimeBy(500L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()

        // Restore banner after exiting selection mode.
        composeRule.runOnIdle { viewModel.exitSelectionMode() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // 2. Trigger AnimatedVisibility exit via search and verify outgoing controls ignore taps mid-exit.
        val searchReviewCenter = composeRule.onNodeWithTag("hygiene_banner_review").fetchSemanticsNode().boundsInRoot.center
        val searchDismissCenter = composeRule.onNodeWithTag("hygiene_banner_dismiss").fetchSemanticsNode().boundsInRoot.center

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.runOnUiThread { viewModel.onSearchQueryChange("clean") }
            composeRule.mainClock.advanceTimeBy(48L)

            composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_review").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_dismiss").assertDoesNotExist()

            composeRule.onRoot().performTouchInput { click(searchDismissCenter) }
            composeRule.onRoot().performTouchInput { click(searchReviewCenter) }
            composeRule.mainClock.advanceTimeBy(500L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()

        // Restore banner after clearing search.
        composeRule.runOnIdle { viewModel.onSearchQueryChange("") }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // 3. Trigger AnimatedVisibility exit via dismiss; tapping outgoing controls mid-exit cannot open sheet or snooze newer findings.
        val dismissExitReviewCenter = composeRule.onNodeWithTag("hygiene_banner_review").fetchSemanticsNode().boundsInRoot.center
        val dismissExitDismissCenter = composeRule.onNodeWithTag("hygiene_banner_dismiss").fetchSemanticsNode().boundsInRoot.center

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag("hygiene_banner_dismiss").performClick()
            composeRule.mainClock.advanceTimeBy(16L)

            composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_review").assertDoesNotExist()
            composeRule.onNodeWithTag("hygiene_banner_dismiss").assertDoesNotExist()

            composeRule.onRoot().performTouchInput { click(dismissExitReviewCenter) }
            composeRule.onRoot().performTouchInput { click(dismissExitDismissCenter) }
            composeRule.mainClock.advanceTimeBy(500L)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        assertEquals(1, sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
    }

    @Test
    fun staleDismissBoundToRenderedCountDoesNotSnoozeNewlyArrivedFindings() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val firstPending = mask("p1", email = "pending1@fastmail.com", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now)
        val secondPending = mask("p2", email = "pending2@fastmail.com", state = EmailState.PENDING, forDomain = "b.com", description = "B", createdAt = now)
        val repo = FakeMaskedEmailRepository(emails = listOf(firstPending))
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        composeRule.onNodeWithText(
            appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 1, 1),
        ).assertIsDisplayed()

        // A second finding arrives before a stale dismiss bound to the previously rendered count (1) runs.
        composeRule.runOnIdle {
            repo.emails = listOf(firstPending, secondPending)
            viewModel.loadMaskedEmails()
            viewModel.dismissHygieneBanner(
                flaggedCount = 1,
                expectedGeneration = sessionRepo.accountGeneration,
            )
        }
        composeRule.waitForIdle()

        // Snooze records only the rendered count (1), so the newly arrived 2nd finding remains visible.
        assertEquals(1, sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
        composeRule.onNodeWithText(
            appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 2, 2),
        ).assertIsDisplayed()
    }

    @Test
    fun dismissRejectsStaleGenerationSelectionSearchAndZeroFindings() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val pendingMask = mask("p1", email = "pending@fastmail.com", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now)
        val cleanMask = mask("ok", email = "clean@fastmail.com", state = EmailState.ENABLED, forDomain = "b.com", description = "B", createdAt = now, lastMessageAt = now)
        val repo = FakeMaskedEmailRepository(emails = listOf(pendingMask, cleanMask))
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        // Stale generation is rejected.
        composeRule.runOnIdle {
            viewModel.dismissHygieneBanner(
                flaggedCount = 1,
                expectedGeneration = sessionRepo.accountGeneration + 99L,
            )
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)

        // Dismissal during selection mode is rejected.
        composeRule.runOnIdle {
            viewModel.enterSelectionMode(cleanMask.id)
            viewModel.dismissHygieneBanner(
                flaggedCount = 1,
                expectedGeneration = sessionRepo.accountGeneration,
            )
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.runOnIdle { viewModel.exitSelectionMode() }
        composeRule.waitForIdle()

        // Dismissal during active search is rejected.
        composeRule.runOnIdle {
            viewModel.onSearchQueryChange("clean")
            viewModel.dismissHygieneBanner(
                flaggedCount = 1,
                expectedGeneration = sessionRepo.accountGeneration,
            )
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        composeRule.runOnIdle { viewModel.onSearchQueryChange("") }
        composeRule.waitForIdle()

        // Dismissal after findings drop to 0 is rejected so future findings are not suppressed.
        composeRule.runOnIdle {
            repo.emails = listOf(cleanMask)
            viewModel.loadMaskedEmails()
            viewModel.dismissHygieneBanner(
                flaggedCount = 1,
                expectedGeneration = sessionRepo.accountGeneration,
            )
        }
        composeRule.waitForIdle()
        assertNull(sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)
    }

    @Test
    fun closedSheetBannerPreservesSummaryAcrossSheetReopenDismissNewFindingsAndAccountSwitch() {
        val now = Instant.ofEpochMilli(BASE_NOW_MILLIS)
        val unlabeled1 = mask(
            "u1",
            email = "unlabeled1@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = null,
            description = null,
            createdAt = now,
        )
        val cleanMask = mask(
            "clean1",
            email = "clean@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "example.com",
            description = "Clean",
            createdAt = now,
            lastMessageAt = now,
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(unlabeled1, cleanMask))
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        setListScreen(viewModel)

        // 1. Closed-sheet banner is visible with independent summary count = 1.
        assertFalse(viewModel.uiState.value.hygieneSheetVisible)
        assertEquals(1, viewModel.uiState.value.hygieneSummary.totalFlaggedCount)
        // Verify MaskedEmailListUiState keeps hygieneSummary independent even if hygieneReport is cleared on sheet close.
        val clearedReportState = viewModel.uiState.value.copy(
            hygieneReport = com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY,
        )
        assertEquals(1, clearedReportState.hygieneSummary.totalFlaggedCount)
        assertTrue(clearedReportState.hygieneSummary.hasFindings)
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // 2. Open sheet via Review -> opens on Unlabeled (first non-empty bucket), close, and reopen cleanly.
        composeRule.onNodeWithTag("hygiene_banner_review").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("hygiene_bucket_unlabeled").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                appContext.getString(R.string.list_hygiene_selected_state),
            ),
        )

        composeRule.runOnIdle { viewModel.dismissHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        composeRule.onNodeWithTag("hygiene_banner_review").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_audit_sheet").assertIsDisplayed()
        composeRule.runOnIdle { viewModel.dismissHygieneSheet() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()

        // 3. Dismiss hides the closed-sheet banner and records snooze snapshot.
        composeRule.onNodeWithTag("hygiene_banner_dismiss").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()
        assertEquals(1, sessionRepo.accountOnboarding.value.hygieneBannerDismissedCount)

        // 4. New finding arrives while sheet is closed -> banner resurfaces with count = 2.
        val pending2 = mask(
            "p2",
            email = "pending2@fastmail.com",
            state = EmailState.PENDING,
            forDomain = "new.example.com",
            description = "New",
            createdAt = now,
        )
        composeRule.runOnIdle {
            repo.emails = listOf(unlabeled1, pending2, cleanMask)
            viewModel.loadMaskedEmails()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
        composeRule.onNodeWithText(
            appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 2, 2),
        ).assertIsDisplayed()

        // 5. Account switch to a clean account clears hygieneSummary and hides banner without leaking old findings.
        composeRule.runOnIdle {
            repo.emails = listOf(cleanMask)
            kotlinx.coroutines.runBlocking {
                sessionRepo.signOut()
                sessionRepo.signIn("account-b-token")
                sessionRepo.dismissWorkflowTips(expectedGeneration = sessionRepo.accountGeneration)
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, viewModel.uiState.value.hygieneSummary.totalFlaggedCount)
        composeRule.onNodeWithTag("hygiene_banner").assertDoesNotExist()

        // 6. Account switch to another account with findings surfaces its own banner immediately (no stale snooze).
        val accountCPending = mask(
            "c1",
            email = "accountc@fastmail.com",
            state = EmailState.PENDING,
            forDomain = "c.example.com",
            description = "C",
            createdAt = now,
        )
        composeRule.runOnIdle {
            repo.emails = listOf(accountCPending, cleanMask)
            kotlinx.coroutines.runBlocking {
                sessionRepo.signOut()
                sessionRepo.signIn("account-c-token")
                sessionRepo.dismissWorkflowTips(expectedGeneration = sessionRepo.accountGeneration)
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, viewModel.uiState.value.hygieneSummary.totalFlaggedCount)
        composeRule.onNodeWithTag("hygiene_banner").assertIsDisplayed()
        composeRule.onNodeWithText(
            appContext.resources.getQuantityString(R.plurals.list_hygiene_banner_title, 1, 1),
        ).assertIsDisplayed()
    }

    private companion object {
        const val BASE_NOW_MILLIS = 1_780_000_000_000L
    }
}
