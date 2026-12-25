package com.fastmask.ui.list

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.FastMaskTheme
import io.mockk.every
import io.mockk.mockk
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class QuickAccessPromptAndTipCardUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun createViewModel(
        repo: FakeMaskedEmailRepository = FakeMaskedEmailRepository(),
        sessionRepo: FakeSessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = sessionRepo,
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun signedInMaskCreationShowsQuickAccessActionOnceAndNavigatesOnTap() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val firstEmail = "first.mask@fastmail.com"
        val secondEmail = "second.mask@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = firstEmail, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(ListResult.Created(firstEmail))
        val navigatedSections = mutableListOf<SettingsSectionFocus>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onNavigateToSettingsSection = { navigatedSections += it },
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        val quickAccessLabel = appContext.getString(R.string.list_quick_access_action)
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(SettingsSectionFocus.QUICK_ACCESS), navigatedSections)
        assertTrue(sessionRepo.accountOnboarding.value.quickAccessPromptShown)

        // Second creation must not show Quick Access action again.
        composeRule.runOnIdle {
            pendingResult = ListResult.Created(secondEmail)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, secondEmail))
            .assertIsDisplayed()
        composeRule.onNodeWithText(quickAccessLabel).assertDoesNotExist()
    }

    @Test
    fun demoSessionNeverShowsQuickAccessSnackbarActionOrWorkflowTipCard() {
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val email = "demo.mask@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = email, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(ListResult.Created(email))
        var quickAccessTapped = false

        assertFalse(
            shouldShowWorkflowTip(
                session = Session.DEMO,
                accountOnboarding = AccountOnboardingState(),
                isSelectionMode = false,
            ),
        )
        assertTrue(
            shouldShowWorkflowTip(
                session = Session.ACCOUNT,
                accountOnboarding = AccountOnboardingState(),
                isSelectionMode = false,
            ),
        )

        composeRule.setContent {
            val snackbarHostState = remember { SnackbarHostState() }
            val hygieneSnackbarHostState = remember { SnackbarHostState() }
            val listState = rememberLazyListState()
            FastMaskTheme {
                SnackbarHost(snackbarHostState)
                rememberListSnackbarCoordinator(
                    viewModel = viewModel,
                    uiState = MaskedEmailListUiState(
                        emails = listOf(mask("1", email = email, createdAt = Instant.now())),
                    ),
                    session = Session.DEMO,
                    accountOnboarding = AccountOnboardingState(),
                    snackbarHostState = snackbarHostState,
                    hygieneSnackbarHostState = hygieneSnackbarHostState,
                    hygieneSheetVisible = false,
                    listState = listState,
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    quickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
                    onQuickMaskPostUnlockStateConsumed = {},
                    onNavigateToQuickAccess = { quickAccessTapped = true },
                    onRandomCreated = null,
                    onMaskArchived = null,
                    onMasksArchived = null,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, email))
            .assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.list_quick_access_action))
            .assertDoesNotExist()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
        assertFalse(quickAccessTapped)
    }

    @Test
    fun clipboardFailureKeepsCopyActionPriorityOverQuickAccess() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val failingClipboard = mockk<ClipboardManager> {
            every { setPrimaryClip(any()) } throws SecurityException("Clipboard denied")
        }
        val email = "copy.fail@fastmail.com"
        val viewModel = createViewModel(sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(ListResult.Created(email))

        composeRule.setContent {
            val baseContext = LocalContext.current
            val failingContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) failingClipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(LocalContext provides failingContext) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = { pendingResult = null },
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_copy_action)).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.list_quick_access_action)).assertDoesNotExist()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
    }

    @Test
    fun hiddenMaskByFilterKeepsShowAllPriorityOverQuickAccess() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val disabledMask = mask("off-1", email = "off@fastmail.com", state = EmailState.DISABLED, createdAt = Instant.now())
        val newMask = mask("on-1", email = "on@fastmail.com", state = EmailState.ENABLED, createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(disabledMask, newMask))
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        viewModel.onFilterChange(EmailFilter.DISABLED)
        var pendingResult by mutableStateOf<ListResult?>(ListResult.Created(newMask.email))

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.email_list_show_all)).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.list_quick_access_action)).assertDoesNotExist()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
    }

    @Test
    fun workflowTipCardCyclesThroughAllSixTipsTriggersWorkflowsAndDismissesPermanently() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = true),
        )
        val sampleMask = mask("m1", email = "shop@fastmail.com", forDomain = "shop.example", createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(sampleMask))
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        val navigatedSections = mutableListOf<SettingsSectionFocus>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onNavigateToSettingsSection = { navigatedSections += it },
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        // Tip card must not announce itself via polite liveRegion on list load.
        composeRule.onNodeWithTag("workflow_tip_card")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        // 1: Quick Access -> Settings QUICK_ACCESS
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_quick_access_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(listOf(SettingsSectionFocus.QUICK_ACCESS), navigatedSections)

        // 2: Share-to-FastMask -> Settings QUICK_ACCESS
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_share_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(SettingsSectionFocus.QUICK_ACCESS, navigatedSections.last())

        // 3: Swipe actions -> Settings APPEARANCE
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_swipe_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(SettingsSectionFocus.APPEARANCE, navigatedSections.last())

        // 4: Hygiene audit -> opens Hygiene bottom sheet
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_hygiene_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        composeRule.runOnIdle { viewModel.dismissHygieneSheet() }
        composeRule.waitForIdle()

        // 5: Watch alerts -> Settings WATCH_ALERTS
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_watch_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(SettingsSectionFocus.WATCH_ALERTS, navigatedSections.last())

        // 6: QR / phonetic presentation -> opens MaskPresentationDialog
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_qr_title)).assertIsDisplayed()
        assertEquals(5, sessionRepo.accountOnboarding.value.tipIndex)

        // Dismiss permanently in one tap via accessible content description.
        composeRule.onNodeWithContentDescription(appContext.getString(R.string.list_tip_dismiss_cd))
            .performClick()
        composeRule.waitForIdle()
        assertTrue(sessionRepo.accountOnboarding.value.tipsDismissed)
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
    }
}
