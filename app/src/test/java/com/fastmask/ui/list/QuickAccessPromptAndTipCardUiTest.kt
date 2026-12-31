package com.fastmask.ui.list

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import com.fastmask.ui.theme.LocalReducedMotion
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
        watchedRepo: FakeWatchedMasksRepository = FakeWatchedMasksRepository(),
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = sessionRepo,
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = watchedRepo,
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    private fun boundCreated(email: String, sessionRepo: FakeSessionRepository) = ListResult.Created(
        email = email,
        session = sessionRepo.session.value,
        accountGeneration = sessionRepo.accountGeneration,
        accountOwner = sessionRepo.accountOwner,
        processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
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
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(firstEmail, sessionRepo))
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
            pendingResult = boundCreated(secondEmail, sessionRepo)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, secondEmail))
            .assertIsDisplayed()
        composeRule.onNodeWithText(quickAccessLabel).assertDoesNotExist()
    }

    @Test
    fun cancellingSnackbarCoroutineBeforeCompletionDoesNotMarkQuickAccessPromptShown() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val firstEmail = "first.cancel@fastmail.com"
        val secondEmail = "second.cancel@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = firstEmail, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(firstEmail, sessionRepo))
        var hostComposed by mutableStateOf(true)

        composeRule.setContent {
            FastMaskTheme {
                if (hostComposed) {
                    val snackbarHostState = remember { SnackbarHostState() }
                    val hygieneSnackbarHostState = remember { SnackbarHostState() }
                    val listState = rememberLazyListState()
                    SnackbarHost(snackbarHostState)
                    rememberListSnackbarCoordinator(
                        viewModel = viewModel,
                        uiState = MaskedEmailListUiState(
                            emails = listOf(mask("1", email = firstEmail, createdAt = Instant.now())),
                        ),
                        session = Session.ACCOUNT,
                        accountOnboarding = sessionRepo.accountOnboarding.collectAsState().value,
                        snackbarHostState = snackbarHostState,
                        hygieneSnackbarHostState = hygieneSnackbarHostState,
                        hygieneSheetVisible = false,
                        listState = listState,
                        pendingResult = pendingResult,
                        onResultConsumed = { pendingResult = null },
                        quickMaskPostUnlockState = QuickMaskPostUnlockState.Idle,
                        onQuickMaskPostUnlockStateConsumed = { true },
                        onNavigateToQuickAccess = {},
                        onRandomCreated = null,
                        onMaskArchived = null,
                        onMasksArchived = null,
                    )
                }
            }
        }

        val quickAccessLabel = appContext.getString(R.string.list_quick_access_action)
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()
        // Prompt must NOT be marked shown while the snackbar is still up.
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)

        // Leave composition before the snackbar settles, cancelling showSnackbar().
        composeRule.runOnIdle { hostComposed = false }
        composeRule.waitForIdle()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)

        // Returning and creating a subsequent mask still offers Quick Access.
        composeRule.runOnIdle {
            pendingResult = boundCreated(secondEmail, sessionRepo)
            hostComposed = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()
    }

    @Test
    fun twoForegroundSnackbarTimeoutsMarkQuickAccessPromptShownAndSuppressThird() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val firstEmail = "first.timeout@fastmail.com"
        val secondEmail = "second.timeout@fastmail.com"
        val thirdEmail = "third.timeout@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = firstEmail, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(firstEmail, sessionRepo))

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

        val quickAccessLabel = appContext.getString(R.string.list_quick_access_action)
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)

        // First full foreground timeout records 1 impression and keeps the prompt eligible.
        composeRule.mainClock.advanceTimeBy(11_000L)
        composeRule.waitForIdle()
        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
        assertEquals(1, sessionRepo.accountOnboarding.value.quickAccessPromptImpressions)

        // Second copied mask still shows Quick Access; completing a second foreground display marks shown.
        composeRule.runOnIdle {
            pendingResult = boundCreated(secondEmail, sessionRepo)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()

        composeRule.mainClock.advanceTimeBy(11_000L)
        composeRule.waitForIdle()
        assertTrue(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
        assertEquals(2, sessionRepo.accountOnboarding.value.quickAccessPromptImpressions)

        // Third copied mask suppresses the Quick Access action.
        composeRule.runOnIdle {
            pendingResult = boundCreated(thirdEmail, sessionRepo)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, thirdEmail))
            .assertIsDisplayed()
        composeRule.onNodeWithText(quickAccessLabel).assertDoesNotExist()
    }

    @Test
    fun backgroundingDuringSnackbarDoesNotBurnQuickAccessPrompt() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val firstEmail = "first.bg@fastmail.com"
        val secondEmail = "second.bg@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = firstEmail, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(firstEmail, sessionRepo))
        val testLifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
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

        val quickAccessLabel = appContext.getString(R.string.list_quick_access_action)
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()

        // User switches apps to paste the copied mask before the snackbar expires.
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.currentState = Lifecycle.State.CREATED
        }
        composeRule.mainClock.advanceTimeBy(11_000L)
        composeRule.waitForIdle()

        assertFalse(sessionRepo.accountOnboarding.value.quickAccessPromptShown)
        assertEquals(0, sessionRepo.accountOnboarding.value.quickAccessPromptImpressions)

        // Returning to foreground and creating another mask still shows Quick Access.
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
            pendingResult = boundCreated(secondEmail, sessionRepo)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(quickAccessLabel).assertIsDisplayed()
    }

    @Test
    fun snackbarStartedMidTransitionStillCountsAsForegroundImpression() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val email = "transition@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = email, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email, sessionRepo))
        // A destination popped back to is only STARTED until the transition ends.
        val testLifecycleOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.STARTED
            }
            override val lifecycle: Lifecycle get() = registry
        }

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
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

        composeRule.onNodeWithText(appContext.getString(R.string.list_quick_access_action)).assertIsDisplayed()
        composeRule.runOnUiThread {
            testLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.mainClock.advanceTimeBy(11_000L)
        composeRule.waitForIdle()

        assertEquals(1, sessionRepo.accountOnboarding.value.quickAccessPromptImpressions)
    }

    @Test
    fun demoSessionNeverShowsQuickAccessSnackbarActionOrWorkflowTipCard() {
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val email = "demo.mask@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = email, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email, sessionRepo))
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
                    onQuickMaskPostUnlockStateConsumed = { true },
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
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email, sessionRepo))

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
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(newMask.email, sessionRepo))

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
    fun workflowTipCardCyclesThroughAllSevenTipsTriggersWorkflowsAndDismissesPermanently() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = true),
        )
        val sampleMask = mask("m1", email = "shop@fastmail.com", forDomain = "shop.example", createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(sampleMask))
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        val navigatedSections = mutableListOf<SettingsSectionFocus>()
        val openedDetailIds = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = { openedDetailIds += it },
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

        // 2: Share-to-FastMask -> opens in-place Share guidance bottom sheet without navigating to Settings
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_share_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(SettingsSectionFocus.QUICK_ACCESS), navigatedSections)
        composeRule.onNodeWithText(appContext.getString(R.string.share_guidance_title)).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.share_guidance_browser_title)).assertIsDisplayed()
        composeRule.onNodeWithText(appContext.getString(R.string.share_guidance_text_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("share_to_fastmask_done").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("share_to_fastmask_sheet").assertDoesNotExist()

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

        // 5: Watch alerts with 0 watched masks -> opens first non-deleted mask detail screen
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_watch_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(listOf("m1"), openedDetailIds)
        assertEquals(SettingsSectionFocus.APPEARANCE, navigatedSections.last())

        // 6: QR / phonetic presentation -> opens MaskPresentationDialog
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_qr_title)).assertIsDisplayed()
        assertEquals(5, sessionRepo.accountOnboarding.value.tipIndex)

        // 7: Rotate mask -> opens first non-deleted mask detail screen
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_rotate_title)).assertIsDisplayed()
        assertEquals(6, sessionRepo.accountOnboarding.value.tipIndex)
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertEquals(listOf("m1", "m1"), openedDetailIds)

        // Dismiss permanently in one tap via accessible content description.
        composeRule.onNodeWithContentDescription(appContext.getString(R.string.list_tip_dismiss_cd))
            .performClick()
        composeRule.waitForIdle()
        assertTrue(sessionRepo.accountOnboarding.value.tipsDismissed)
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
    }

    @Test
    fun watchAlertsTipRoutesToSettingsWhenMaskIsAlreadyWatched() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(
                quickAccessPromptShown = true,
                tipIndex = WorkflowTip.WATCH_ALERTS.ordinal,
            ),
        )
        val sampleMask = mask("m1", email = "shop@fastmail.com", createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(sampleMask))
        val watchedRepo = FakeWatchedMasksRepository(initial = mapOf("m1" to 1000L))
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo, watchedRepo = watchedRepo)
        val navigatedSections = mutableListOf<SettingsSectionFocus>()
        val openedDetailIds = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = { openedDetailIds += it },
                    onNavigateToSettings = {},
                    onNavigateToSettingsSection = { navigatedSections += it },
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_watch_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()

        assertTrue(openedDetailIds.isEmpty())
        assertEquals(listOf(SettingsSectionFocus.WATCH_ALERTS), navigatedSections)
    }

    @Test
    fun watchAlertsTipRoutesToSettingsAndRotateTipHidesActionWhenNoNonDeletedMaskExists() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(
                quickAccessPromptShown = true,
                tipIndex = WorkflowTip.WATCH_ALERTS.ordinal,
            ),
        )
        val deletedMask = mask("m1", email = "old@fastmail.com", state = EmailState.DELETED, createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(deletedMask))
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        val navigatedSections = mutableListOf<SettingsSectionFocus>()
        val openedDetailIds = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = { openedDetailIds += it },
                    onNavigateToSettings = {},
                    onNavigateToSettingsSection = { navigatedSections += it },
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_watch_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").performClick()
        assertTrue(openedDetailIds.isEmpty())
        assertEquals(listOf(SettingsSectionFocus.WATCH_ALERTS), navigatedSections)

        // Advance past QR_PRESENTATION to ROTATE_MASK: action is hidden when no non-deleted mask exists.
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_rotate_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").assertDoesNotExist()
    }

    @Test
    fun workflowTipDismissButtonMeets48dpMinimumTouchTarget() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = true),
        )
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", email = "shop@fastmail.com", createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)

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
        composeRule.onNodeWithTag("workflow_tip_dismiss")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun workflowTipCyclingStripsOutgoingSemanticsKeepsNoLiveRegionAndHandlesEmptyQrTip() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = true),
        )
        val viewModel = createViewModel(repo = FakeMaskedEmailRepository(), sessionRepo = sessionRepo)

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
        val firstTitle = appContext.getString(R.string.list_tip_quick_access_title)
        val secondTitle = appContext.getString(R.string.list_tip_share_title)
        composeRule.onNodeWithText(firstTitle).assertIsDisplayed()

        // Mid-crossfade: outgoing tip content must be stripped from semantics so TalkBack
        // does not read duplicate tip text while the card stays free of LiveRegion.
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.mainClock.advanceTimeBy(32L)
        composeRule.onNodeWithText(firstTitle).assertDoesNotExist()
        composeRule.onNodeWithText(secondTitle).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_card")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        // Cycle to QR_PRESENTATION (tip 6) on an empty list where action is unavailable.
        repeat(4) {
            composeRule.onNodeWithTag("workflow_tip_next").performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText(appContext.getString(R.string.list_tip_qr_title)).assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_action").assertDoesNotExist()
        composeRule.onNodeWithTag("workflow_tip_next").assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_dismiss").assertIsDisplayed()
        composeRule.onNodeWithTag("workflow_tip_card")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
    }

    @Test
    fun workflowTipCardSettlesImmediatelyUnderReducedMotionAndTogglesWithSelectionMode() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = true),
        )
        val sampleMask = mask("m1", email = "shop@fastmail.com", createdAt = Instant.now())
        val viewModel = createViewModel(
            repo = FakeMaskedEmailRepository(emails = listOf(sampleMask)),
            sessionRepo = sessionRepo,
        )

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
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
        val firstTitle = appContext.getString(R.string.list_tip_quick_access_title)
        val secondTitle = appContext.getString(R.string.list_tip_share_title)
        composeRule.onNodeWithText(firstTitle).assertIsDisplayed()

        // Tip cycling settles immediately on the next frame when reduced motion is enabled.
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("workflow_tip_next").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithText(firstTitle).assertDoesNotExist()
        composeRule.onNodeWithText(secondTitle).assertIsDisplayed()

        // Entering selection mode hides the card immediately; exiting restores it immediately.
        composeRule.runOnUiThread { viewModel.enterSelectionMode(sampleMask.id) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()

        composeRule.runOnUiThread { viewModel.exitSelectionMode() }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("workflow_tip_card").assertIsDisplayed()

        // Dismissing settles immediately without multi-frame exit animation.
        composeRule.onNodeWithTag("workflow_tip_dismiss").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
    }
}
