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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
    fun demoSessionNeverShowsQuickAccessSnackbarAction() {
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val email = "demo.mask@fastmail.com"
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("1", email = email, createdAt = Instant.now())),
        )
        val viewModel = createViewModel(repo = repo, sessionRepo = sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(boundCreated(email, sessionRepo))
        var quickAccessTapped = false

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
    fun signedInMaskListRendersNoWorkflowTipNodesInListOrEmptyMode() {
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(quickAccessPromptShown = false),
        )
        val sampleMask = mask("m1", email = "shop@fastmail.com", forDomain = "shop.example", createdAt = Instant.now())
        val repo = FakeMaskedEmailRepository(emails = listOf(sampleMask))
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
        composeRule.onNodeWithText("shop@fastmail.com").assertIsDisplayed()
        assertNoWorkflowTipNodes()

        // Transition to ListContentMode.EMPTY and verify no workflow tip nodes appear above EmptyBlock.
        composeRule.runOnIdle {
            repo.emails = emptyList()
            viewModel.loadMaskedEmails()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.email_list_empty)).assertIsDisplayed()
        assertNoWorkflowTipNodes()
    }

    private fun assertNoWorkflowTipNodes() {
        composeRule.onNodeWithTag("workflow_tip_card").assertDoesNotExist()
        composeRule.onNodeWithTag("workflow_tip_action").assertDoesNotExist()
        composeRule.onNodeWithTag("workflow_tip_next").assertDoesNotExist()
        composeRule.onNodeWithTag("workflow_tip_dismiss").assertDoesNotExist()
    }
}
