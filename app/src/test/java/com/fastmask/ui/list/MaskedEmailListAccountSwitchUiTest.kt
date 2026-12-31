package com.fastmask.ui.list

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
class MaskedEmailListAccountSwitchUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun idleDirectAccountAToBSwitchHidesARowsAndActionsBeforeBResponseIncludingRecycledMaskId() {
        val t1 = Instant.parse("2026-04-01T10:00:00Z")
        val t2 = Instant.parse("2026-04-02T10:00:00Z")
        val recycledId = "shared-mask-1"
        val aliceShared = mask(
            id = recycledId,
            email = "alice.shared@fastmail.com",
            description = "Alice shared",
            state = EmailState.ENABLED,
            createdAt = t1,
        )
        val aliceOnly = mask(
            id = "alice-only",
            email = "alice.only@fastmail.com",
            description = "Alice only",
            state = EmailState.ENABLED,
            createdAt = t1,
        )
        val bobShared = mask(
            id = recycledId,
            email = "bob.shared@fastmail.com",
            description = "Bob shared",
            state = EmailState.ENABLED,
            createdAt = t2,
        )
        val bobOnly = mask(
            id = "bob-only",
            email = "bob.only@fastmail.com",
            description = "Bob only",
            state = EmailState.ENABLED,
            createdAt = t2,
        )

        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        ).apply {
            accountOwner = "account:a"
        }
        val bFetchGate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(aliceShared, aliceOnly))
        repo.beforeGet = {
            if (repo.getCalls > 1) bFetchGate.await()
        }
        val pinnedRepo = FakePinnedMasksRepository()
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val openedDetailIds = mutableListOf<String>()

        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = androidx.compose.runtime.remember(baseContext) {
                object : ContextWrapper(baseContext) {
                    override fun getSystemService(name: String): Any? =
                        if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
                }
            }
            CompositionLocalProvider(LocalContext provides wrappedContext) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = { id -> openedDetailIds += id },
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }

        // Wait until Account A is displayed and idle (no fetch in flight).
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(aliceShared.email).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(aliceShared.email).assertIsDisplayed()
        composeRule.onNodeWithText(aliceOnly.email).assertIsDisplayed()
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(1, repo.getCalls)

        val copyLabel = appContext.getString(R.string.list_copy_action)
        val moreActionsLabel = appContext.getString(R.string.list_more_actions)
        assertTrue(composeRule.onAllNodesWithContentDescription(copyLabel).fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeRule.onAllNodesWithContentDescription(moreActionsLabel).fetchSemanticsNodes().isNotEmpty())

        // Switch directly Account A -> Account B while idle:
        // - NO Session.SIGNED_OUT intermediate state
        // - NO lifecycle pause/resume
        // - Account B's network fetch is paused behind bFetchGate.
        composeRule.runOnIdle {
            runBlocking {
                repo.emails = listOf(bobShared, bobOnly)
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitForIdle()

        // Before any Account B network response:
        assertEquals(Session.ACCOUNT, sessionRepo.session.value)
        assertEquals(sessionRepo.accountGeneration, viewModel.uiState.value.accountGeneration)
        assertTrue(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.emails.isEmpty())
        assertTrue(viewModel.uiState.value.filteredEmails.isEmpty())
        assertEquals(2, repo.getCalls)

        // Account A's rows and row actions must be gone from the composed screen.
        composeRule.onNodeWithText(aliceShared.email).assertDoesNotExist()
        composeRule.onNodeWithText(aliceOnly.email).assertDoesNotExist()
        composeRule.onNodeWithText("Alice shared").assertDoesNotExist()
        composeRule.onNodeWithText("Alice only").assertDoesNotExist()
        assertTrue(composeRule.onAllNodesWithContentDescription(copyLabel).fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithContentDescription(moreActionsLabel).fetchSemanticsNodes().isEmpty())
        assertTrue(openedDetailIds.isEmpty())
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }

        // Release Account B's network response (including recycled mask ID "shared-mask-1").
        bFetchGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(bobShared.email).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(bobShared.email).assertIsDisplayed()
        composeRule.onNodeWithText(bobOnly.email).assertIsDisplayed()
        composeRule.onNodeWithText(aliceShared.email).assertDoesNotExist()
        composeRule.onNodeWithText(aliceOnly.email).assertDoesNotExist()

        // Tapping Account B's recycled mask ID opens B's mask cleanly.
        composeRule.onNodeWithText(bobShared.email).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(recycledId), openedDetailIds)
    }

    @Test
    fun idleDirectAccountAToBSwitchDismissesPresentationDialogAndDoesNotReopenOnRecycledMaskId() {
        val t1 = Instant.parse("2026-04-01T10:00:00Z")
        val t2 = Instant.parse("2026-04-02T10:00:00Z")
        val recycledId = "shared-mask-present"
        val aliceShared = mask(
            id = recycledId,
            email = "alice.present@fastmail.com",
            description = "Alice present",
            state = EmailState.ENABLED,
            createdAt = t1,
        )
        val bobShared = mask(
            id = recycledId,
            email = "bob.present@fastmail.com",
            description = "Bob present",
            state = EmailState.ENABLED,
            createdAt = t2,
        )

        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = true),
        ).apply {
            accountOwner = "account:a"
        }
        val bFetchGate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(aliceShared))
        repo.beforeGet = {
            if (repo.getCalls > 1) bFetchGate.await()
        }
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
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

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(aliceShared.email).fetchSemanticsNodes().isNotEmpty()
        }

        // Open MaskPresentationDialog for Account A's mask (id = "shared-mask-present").
        val moreActionsLabel = appContext.getString(R.string.list_more_actions)
        val presentLabel = appContext.getString(R.string.action_show_full_screen)
        val closeLabel = appContext.getString(R.string.action_close)
        composeRule.onNodeWithContentDescription(moreActionsLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(presentLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("presentation_large_local").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(closeLabel).assertIsDisplayed()

        // Switch directly A -> B while idle (no signed-out state, no lifecycle resume).
        composeRule.runOnIdle {
            runBlocking {
                repo.emails = listOf(bobShared)
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitForIdle()

        // Before B's network response: presentation dialog and Account A row are both gone.
        assertTrue(composeRule.onAllNodesWithTag("presentation_large_local").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithContentDescription(closeLabel).assertDoesNotExist()
        composeRule.onNodeWithText(aliceShared.email).assertDoesNotExist()

        // After B's network response with the recycled mask ID:
        // Bob's row appears, and Account A's presentation dialog MUST NOT reopen for Bob's mask.
        bFetchGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(bobShared.email).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(bobShared.email).assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithTag("presentation_large_local").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithContentDescription(closeLabel).assertDoesNotExist()
    }

    @Test
    fun staleRenderTimeCallbacksCapturedForAccountAAreRejectedAfterSwitchToBWithNullOwner() {
        verifyStaleCallbacksRejectedAfterDirectSwitch(ownerA = null, ownerB = null)
    }

    @Test
    fun staleRenderTimeCallbacksCapturedForAccountAAreRejectedAfterSwitchToBWithSameOwner() {
        verifyStaleCallbacksRejectedAfterDirectSwitch(ownerA = "account:shared", ownerB = "account:shared")
    }

    private fun verifyStaleCallbacksRejectedAfterDirectSwitch(
        ownerA: String?,
        ownerB: String?,
    ) {
        val t1 = Instant.parse("2026-04-01T10:00:00Z")
        val t2 = Instant.parse("2026-04-02T10:00:00Z")
        val recycledId = "shared-stale-cb"
        val aliceMask = mask(
            id = recycledId,
            email = "alice.cb@fastmail.com",
            description = "Alice cb",
            state = EmailState.ENABLED,
            createdAt = t1,
        )
        val bobMask = mask(
            id = recycledId,
            email = "bob.cb@fastmail.com",
            description = "Bob cb",
            state = EmailState.ENABLED,
            createdAt = t2,
        )
        val sessionRepo = FakeSessionRepository(
            initial = Session.ACCOUNT,
            initialOnboarding = AccountOnboardingState(tipsDismissed = false),
        ).apply {
            accountOwner = ownerA
        }
        val repo = FakeMaskedEmailRepository(emails = listOf(aliceMask))
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        val openedIds = mutableListOf<String>()
        val presentedBindings = mutableListOf<PresentedMaskBinding>()
        var capturedCallbacksA: AccountBoundListCallbacks? = null
        var latestGenerationInCompose = -1L

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            val session by viewModel.session.collectAsStateWithLifecycle()
            val accountGeneration by viewModel.accountGeneration.collectAsStateWithLifecycle()
            val accountOnboarding by viewModel.accountOnboarding.collectAsStateWithLifecycle()
            val tutorialCompleted by viewModel.tutorialCompleted.collectAsStateWithLifecycle()
            androidx.compose.runtime.LaunchedEffect(accountGeneration) {
                viewModel.syncAccountGenerationIfNeeded(accountGeneration)
            }
            latestGenerationInCompose = accountGeneration
            androidx.compose.material3.Text(
                text = "gen=$accountGeneration;emails=${uiState.emails.joinToString(",") { it.email }}",
            )
            val snackbarHostState = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
            val hygieneSnackbarHostState = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            val snackbarCoordinator = rememberListSnackbarCoordinator(
                viewModel = viewModel,
                uiState = uiState,
                session = session,
                accountGeneration = accountGeneration,
                accountOnboarding = accountOnboarding,
                snackbarHostState = snackbarHostState,
                hygieneSnackbarHostState = hygieneSnackbarHostState,
                hygieneSheetVisible = uiState.hygieneSheetVisible,
                listState = listState,
                pendingResult = null,
                onResultConsumed = {},
                quickMaskPostUnlockState = com.fastmask.quickmask.QuickMaskPostUnlockState.Idle,
                onQuickMaskPostUnlockStateConsumed = { true },
                onNavigateToQuickAccess = {},
                onRandomCreated = { _, _ -> },
                onMaskArchived = {},
                onMasksArchived = {},
            )
            val dialogsAndTutorial = rememberListDialogsAndTutorialState(
                uiState = uiState,
                session = session,
                tutorialCompleted = tutorialCompleted,
            )
            val processNonce = LocalAccountSessionProcessNonce.current
            val renderedBinding = RenderedAccountBinding(
                session = session,
                accountGeneration = accountGeneration,
                accountOwner = viewModel.currentAccountOwner(),
                processNonce = processNonce,
            )
            val callbacks = rememberAccountBoundListCallbacks(
                viewModel = viewModel,
                renderedBinding = renderedBinding,
                currentProcessNonceValue = processNonce,
                snackbarCoordinator = snackbarCoordinator,
                dialogsAndTutorial = dialogsAndTutorial,
                onNavigateToDetail = { id -> openedIds += id },
                inPane = false,
                onPresentMask = { binding -> presentedBindings += binding },
            )
            if (capturedCallbacksA == null && accountGeneration == 0L) {
                capturedCallbacksA = callbacks
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            capturedCallbacksA != null && viewModel.uiState.value.emails == listOf(aliceMask)
        }
        val staleCallbacks = requireNotNull(capturedCallbacksA)

        // Switch directly A -> B with the same/null accountOwner and wait for Compose state delegates to update to B.
        composeRule.runOnIdle {
            runBlocking {
                repo.emails = listOf(bobMask)
                sessionRepo.accountOwner = ownerB
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("gen=1;emails=${bobMask.email}").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(sessionRepo.accountGeneration, latestGenerationInCompose)
        assertEquals(listOf(bobMask), viewModel.uiState.value.emails)

        val initialTipIndex = sessionRepo.accountOnboarding.value.tipIndex
        val initialTipsDismissed = sessionRepo.accountOnboarding.value.tipsDismissed

        // Invoke every captured stale Account A callback AFTER Compose state has updated to Account B.
        composeRule.runOnIdle {
            staleCallbacks.rowActions.onOpen(aliceMask)
            staleCallbacks.rowActions.onCopy(aliceMask)
            staleCallbacks.rowActions.onPresent?.invoke(aliceMask)
            staleCallbacks.rowActions.onLongClick?.invoke(aliceMask)
            staleCallbacks.rowActions.onToggleSelection?.invoke(aliceMask)
            staleCallbacks.rowActions.onTogglePin?.invoke(aliceMask)
            staleCallbacks.rowActions.onToggleState?.invoke(aliceMask)
            staleCallbacks.rowActions.onRequestArchive?.invoke(aliceMask)
            staleCallbacks.selectionActions.onBulkPin?.invoke()
            staleCallbacks.selectionActions.onBulkDisable?.invoke()
            staleCallbacks.onBulkArchiveSelected()
            staleCallbacks.selectionActions.onBulkDisableMasks?.invoke(setOf(recycledId))
            staleCallbacks.selectionActions.onBulkArchiveMasks?.invoke(setOf(recycledId))
            staleCallbacks.selectionActions.onBulkDeleteMasks?.invoke(setOf(recycledId))
            staleCallbacks.onRandomMask()
            staleCallbacks.onOpenHygieneSheet()
            staleCallbacks.onOpenHygieneMask(aliceMask)
            staleCallbacks.onNextWorkflowTip()
            staleCallbacks.onDismissWorkflowTips()
        }
        composeRule.waitForIdle()

        assertTrue("Stale onOpen must not navigate", openedIds.isEmpty())
        assertTrue("Stale onPresent must not open presentation dialog", presentedBindings.isEmpty())
        assertEquals("Stale onToggleState must not update B's recycled mask", 0, repo.updateCalls)
        assertEquals("Stale onRequestArchive must not archive B's recycled mask", 0, repo.archiveCalls)
        assertEquals("Stale bulk callbacks must not mutate B's recycled mask", 0, repo.batchUpdateCalls)
        assertEquals("Stale bulk archive must not archive B's recycled mask", 0, repo.batchArchiveCalls)
        assertEquals("Stale onRandomMask must not create a mask in B", 0, repo.createCalls)
        assertTrue("Stale onTogglePin must not pin B's recycled mask", pinnedRepo.pinnedIds.value.isEmpty())
        assertFalse("Stale selection callbacks must not enter selection mode", viewModel.uiState.value.isSelectionMode)
        assertFalse("Stale hygiene callback must not open hygiene sheet", viewModel.uiState.value.hygieneSheetVisible)
        assertEquals(initialTipIndex, sessionRepo.accountOnboarding.value.tipIndex)
        assertEquals(initialTipsDismissed, sessionRepo.accountOnboarding.value.tipsDismissed)
    }
}
