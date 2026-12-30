package com.fastmask.ui.list

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.quickmask.QuickMaskPostUnlockState
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.ui.theme.FastMaskTheme
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickMaskSnackbarAccountBindingUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private class RecordingHapticFeedback : HapticFeedback {
        val events = mutableListOf<HapticFeedbackType>()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            events += hapticFeedbackType
        }
    }

    private fun createViewModel(
        sessionRepository: SessionRepository,
        repo: FakeMaskedEmailRepository = FakeMaskedEmailRepository(),
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = sessionRepository,
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun postUnlockCreatedAlreadyCopiedByRunnerDoesNotDuplicateClipboardWrite() {
        val emailA = "already.copied.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val viewModel = createViewModel(sessionRepo)
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-a1",
                email = emailA,
                deliveryId = 1L,
                accountGeneration = sessionRepo.accountGeneration,
                copied = true,
            ),
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val expectedMessage = appContext.getString(R.string.create_email_created_and_copied, emailA)
        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertEquals(listOf(HapticFeedbackType.Confirm), haptics.events)
    }

    @Test
    fun accountSwitchWhileSnackbarVisibleDismissesAccountASnackbarAndCopyAction() {
        val emailA = "visible.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val viewModel = createViewModel(sessionRepo)
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-a2",
                email = emailA,
                deliveryId = 2L,
                accountGeneration = sessionRepo.accountGeneration,
                copied = false,
            ),
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val createdMessage = appContext.getString(R.string.create_email_created, emailA)
        val copyAction = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(createdMessage).assertIsDisplayed()
        composeRule.onNodeWithText(copyAction).assertIsDisplayed()

        // Switch Account A -> Account B while session remains Session.ACCOUNT and NavHost stays on list.
        composeRule.runOnIdle {
            runBlocking {
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(createdMessage).assertDoesNotExist()
        composeRule.onNodeWithText(copyAction).assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
    }

    @Test
    fun accountSwitchWhileSnackbarQueuedPreventsAccountASnackbarFromAppearing() {
        val emailA = "queued.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val viewModel = createViewModel(sessionRepo)
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(QuickMaskPostUnlockState.Idle)
        var pendingResult by mutableStateOf<ListResult?>(
            ListResult.Archived(id = "prior-mask", previousState = com.fastmask.domain.model.EmailState.ENABLED),
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = { pendingResult = null },
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        // First snackbar ("Mask archived") is occupying SnackbarHostState so the next snackbar queues.
        composeRule.onNodeWithText(appContext.getString(R.string.list_archived_snackbar)).assertIsDisplayed()

        // Legally consume Account A's post-unlock Created state while the archive snackbar is up.
        composeRule.runOnIdle {
            postUnlockState = QuickMaskPostUnlockState.Created(
                id = "m-a3",
                email = emailA,
                deliveryId = 3L,
                accountGeneration = sessionRepo.accountGeneration,
                copied = false,
            )
        }
        composeRule.waitForIdle()
        assertEquals(QuickMaskPostUnlockState.Idle, postUnlockState)

        // Switch Account A -> Account B while Account A's snackbar is queued behind the archive snackbar.
        composeRule.runOnIdle {
            runBlocking {
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitForIdle()

        val createdMessage = appContext.getString(R.string.create_email_created, emailA)
        val copyAction = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(createdMessage).assertDoesNotExist()
        composeRule.onNodeWithText(copyAction).assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
    }

    @Test
    fun raceBetweenConsumptionCheckAndExecutionDropsSnackbarClipboardAndSelection() {
        val emailA = "race.consume.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val viewModel = createViewModel(sessionRepo)
        val randomCreatedCallbacks = mutableListOf<Pair<String, String>>()
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-race",
                email = emailA,
                deliveryId = 4L,
                accountGeneration = sessionRepo.accountGeneration,
                copied = true,
            ),
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            // Legal consumption succeeds for A, then A -> B races immediately before execution.
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            runBlocking {
                                sessionRepo.accountOwner = "account:b"
                                sessionRepo.signIn("token-b")
                            }
                            true
                        },
                        onRandomCreated = { id, email -> randomCreatedCallbacks += id to email },
                        viewModel = viewModel,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, emailA))
            .assertDoesNotExist()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created, emailA))
            .assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertTrue(randomCreatedCallbacks.isEmpty())
    }

    @Test
    fun raceBetweenCopyActionTapAndAccountSwitchBlocksClipboardWrite() {
        val emailA = "race.copy.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val delegate = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        var switchOnNextGuard = false
        val racingSessionRepo = object : SessionRepository by delegate {
            override suspend fun runIfCurrentAccount(
                expectedGeneration: Long,
                action: suspend () -> Unit,
            ): Boolean {
                if (switchOnNextGuard) {
                    switchOnNextGuard = false
                    delegate.accountOwner = "account:b"
                    delegate.signIn("token-b")
                }
                return delegate.runIfCurrentAccount(expectedGeneration, action)
            }
        }
        val viewModel = createViewModel(racingSessionRepo)
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-copy-race",
                email = emailA,
                deliveryId = 5L,
                accountGeneration = delegate.accountGeneration,
                copied = false,
            ),
        )

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val copyAction = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(copyAction).assertIsDisplayed()

        // Simulate A -> B winning the mutex race right as the user taps Copy.
        switchOnNextGuard = true
        composeRule.onNodeWithText(copyAction).performClick()
        composeRule.waitForIdle()

        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
    }

    @Test
    fun recreationAfterAccountSwitchDoesNotRestoreAccountASnackbar() {
        val emailA = "recreate.switch.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val viewModel = createViewModel(sessionRepo)
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-recreate",
                email = emailA,
                deliveryId = 6L,
                accountGeneration = sessionRepo.accountGeneration,
                copied = false,
            ),
        )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }

        val createdMessage = appContext.getString(R.string.create_email_created, emailA)
        val copyAction = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(createdMessage).assertIsDisplayed()

        // Switch to Account B and simulate Activity recreation.
        composeRule.runOnIdle {
            runBlocking {
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(createdMessage).assertDoesNotExist()
        composeRule.onNodeWithText(copyAction).assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
    }

    @Test
    fun processDeathRecreationWithResetGenerationZeroDropsAccountASnackbar() {
        val emailA = "process.death.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val process1SessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val process1ViewModel = createViewModel(process1SessionRepo)
        var currentViewModel by mutableStateOf(process1ViewModel)
        var currentProcessNonce by mutableStateOf("process-nonce-1")
        var postUnlockState by mutableStateOf<QuickMaskPostUnlockState>(
            QuickMaskPostUnlockState.Created(
                id = "m-proc-death",
                email = emailA,
                deliveryId = 7L,
                accountGeneration = process1SessionRepo.accountGeneration,
                copied = false,
            ),
        )
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
                LocalAccountSessionProcessNonce provides currentProcessNonce,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        quickMaskPostUnlockState = postUnlockState,
                        onQuickMaskPostUnlockStateConsumed = {
                            postUnlockState = QuickMaskPostUnlockState.Idle
                            true
                        },
                        viewModel = currentViewModel,
                    )
                }
            }
        }

        val createdMessage = appContext.getString(R.string.create_email_created, emailA)
        val copyAction = appContext.getString(R.string.create_email_copy_action)
        composeRule.onNodeWithText(createdMessage).assertIsDisplayed()
        composeRule.onNodeWithText(copyAction).assertIsDisplayed()

        // Simulate OS process death into Account B where accountGeneration resets to 0L
        // (same numeric generation as Account A in Process 1) and processNonce is fresh.
        val process2SessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        assertEquals(0L, process1SessionRepo.accountGeneration)
        assertEquals(0L, process2SessionRepo.accountGeneration)
        currentViewModel = createViewModel(process2SessionRepo)
        currentProcessNonce = "process-nonce-2"

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(createdMessage).assertDoesNotExist()
        composeRule.onNodeWithText(copyAction).assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
    }

    @Test
    fun pausedCollectorRandomCreatedBeforeAccountSwitchNeverReachesClipboardSnackbarOrCallback() {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val viewModel = createViewModel(sessionRepo, repo)
        val randomCreatedCallbacks = mutableListOf<Pair<String, String>>()

        // Collector is NOT attached yet (simulating a paused UI collector).
        // Account A creates a random mask; RandomCreated is buffered in viewModel.events.
        viewModel.createRandomMask()
        assertEquals(1, repo.createCalls)
        assertEquals(0L, repo.lastCreateExpectedGeneration)
        val emailA = repo.emails.single { it.id == "created" }.email

        // Switch Account A -> Account B while the collector is still paused.
        runBlocking {
            sessionRepo.accountOwner = "account:b"
            sessionRepo.signIn("token-b")
        }

        // Now resume collection by composing MaskedEmailListScreen under Account B.
        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        onRandomCreated = { id, email -> randomCreatedCallbacks += id to email },
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, emailA))
            .assertDoesNotExist()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created, emailA))
            .assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertTrue(randomCreatedCallbacks.isEmpty())
    }

    @Test
    fun staleListResultCreatedAfterAccountSwitchIsDiscardedWithoutClipboardOrSnackbar() {
        val emailA = "stale.nav.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val staleResult = ListResult.Created(
            email = emailA,
            session = Session.ACCOUNT,
            accountGeneration = sessionRepo.accountGeneration,
            accountOwner = sessionRepo.accountOwner,
            processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
        )

        // Switch Account A -> Account B before the navigation result is consumed.
        runBlocking {
            sessionRepo.accountOwner = "account:b"
            sessionRepo.signIn("token-b")
        }
        val viewModel = createViewModel(sessionRepo)
        var pendingResult by mutableStateOf<ListResult?>(staleResult)
        val consumed = mutableListOf<ListResult>()

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = {
                            consumed += it
                            pendingResult = null
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, emailA))
            .assertDoesNotExist()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created, emailA))
            .assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertEquals(listOf(staleResult), consumed)
    }

    @Test
    fun staleListResultCreatedAfterProcessDeathWithResetGenerationZeroIsDiscarded() {
        val emailA = "process.death.nav.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val process2SessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val viewModel = createViewModel(process2SessionRepo)
        val staleProcess1Result = ListResult.Created(
            email = emailA,
            session = Session.ACCOUNT,
            accountGeneration = 0L,
            accountOwner = null,
            processNonce = "process-nonce-1",
        )
        var pendingResult by mutableStateOf<ListResult?>(staleProcess1Result)
        val consumed = mutableListOf<ListResult>()

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
                LocalAccountSessionProcessNonce provides "process-nonce-2",
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = {
                            consumed += it
                            pendingResult = null
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, emailA))
            .assertDoesNotExist()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created, emailA))
            .assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertEquals(listOf(staleProcess1Result), consumed)
    }

    @Test
    fun unboundLegacyListResultCreatedFailsClosedAndIsDiscarded() {
        val emailA = "legacy.unbound.a@fastmail.com"
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val viewModel = createViewModel(sessionRepo)
        val legacyResult = ListResult.Created(email = emailA)
        var pendingResult by mutableStateOf<ListResult?>(legacyResult)
        val consumed = mutableListOf<ListResult>()

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        pendingResult = pendingResult,
                        onResultConsumed = {
                            consumed += it
                            pendingResult = null
                        },
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created_and_copied, emailA))
            .assertDoesNotExist()
        composeRule.onNodeWithText(appContext.getString(R.string.create_email_created, emailA))
            .assertDoesNotExist()
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertEquals(listOf(legacyResult), consumed)
    }

    @Test
    fun pausedCollectorCreateScreenDropsAccountACreatedEventAfterSwitchToB() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val createVm = com.fastmask.ui.create.CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val delivered = mutableListOf<com.fastmask.ui.create.CreateMaskedEmailEvent.Created>()

        // Collector is NOT attached yet: Account A creates a mask and buffers Created.
        createVm.create()
        assertEquals(1, repo.createCalls)
        assertEquals(0L, repo.lastCreateExpectedGeneration)

        // Switch Account A -> Account B before CreateMaskedEmailScreen collects the event.
        runBlocking {
            sessionRepo.accountOwner = "account:b"
            sessionRepo.signIn("token-b")
        }

        composeRule.setContent {
            FastMaskTheme {
                com.fastmask.ui.create.CreateMaskedEmailScreen(
                    onNavigateBack = {},
                    onCreated = { delivered += it },
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    showDemoBanner = false,
                    viewModel = createVm,
                )
            }
        }
        composeRule.waitForIdle()

        assertTrue(delivered.isEmpty())
    }

    @Test
    fun blockedCurrentSnapshotDuringCreateSubmitAcrossAccountSwitchPerformsNoWriteClipboardOrNavigation() {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionDelegate = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val snapshotEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseSnapshot = kotlinx.coroutines.CompletableDeferred<Unit>()
        val blockingSession = object : SessionRepository by sessionDelegate {
            override suspend fun currentSnapshot(): com.fastmask.domain.repository.SessionSnapshot {
                snapshotEntered.complete(Unit)
                releaseSnapshot.await()
                return sessionDelegate.currentSnapshot()
            }
        }
        val repo = FakeMaskedEmailRepository()
        val createVm = com.fastmask.ui.create.CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = blockingSession,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val navigatedCreated = mutableListOf<com.fastmask.ui.create.CreateMaskedEmailEvent.Created>()

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    com.fastmask.ui.create.CreateMaskedEmailScreen(
                        onNavigateBack = {},
                        onCreated = { navigatedCreated += it },
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        showDemoBanner = false,
                        viewModel = createVm,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            createVm.onDomainChange("alice.example")
            createVm.onDescriptionChange("Account A secret")
            createVm.onUrlChange("https://alice.example")
            createVm.onPrefixChange("alice")
            createVm.create()
        }
        runBlocking { snapshotEntered.await() }
        assertTrue(createVm.uiState.value.isLoading)

        // Switch Account A -> Account B while currentSnapshot() is blocked.
        composeRule.runOnIdle {
            runBlocking {
                sessionDelegate.accountOwner = "account:b"
                sessionDelegate.signIn("token-b")
            }
            releaseSnapshot.complete(Unit)
        }
        composeRule.waitForIdle()

        assertEquals(0, repo.createCalls)
        assertTrue(navigatedCreated.isEmpty())
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertEquals(false, createVm.uiState.value.isLoading)
    }

    @Test
    fun blockedCurrentSnapshotDuringRandomCreateAcrossAccountSwitchPerformsNoWriteClipboardOrSnackbar() {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val haptics = RecordingHapticFeedback()
        val sessionDelegate = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val snapshotEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val releaseSnapshot = kotlinx.coroutines.CompletableDeferred<Unit>()
        val blockingSession = object : SessionRepository by sessionDelegate {
            override suspend fun currentSnapshot(): com.fastmask.domain.repository.SessionSnapshot {
                snapshotEntered.complete(Unit)
                releaseSnapshot.await()
                return sessionDelegate.currentSnapshot()
            }
        }
        val repo = FakeMaskedEmailRepository()
        val viewModel = createViewModel(blockingSession, repo)
        val randomCreatedCallbacks = mutableListOf<Pair<String, String>>()

        composeRule.setContent {
            val baseContext = LocalContext.current
            val wrappedContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) clipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(
                LocalContext provides wrappedContext,
                LocalHapticFeedback provides haptics,
            ) {
                FastMaskTheme {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        onRandomCreated = { id, email -> randomCreatedCallbacks += id to email },
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.createRandomMask()
        }
        runBlocking { snapshotEntered.await() }
        assertTrue(viewModel.uiState.value.isCreatingRandom)

        // Switch Account A -> Account B while currentSnapshot() is blocked.
        composeRule.runOnIdle {
            runBlocking {
                sessionDelegate.accountOwner = "account:b"
                sessionDelegate.signIn("token-b")
            }
            releaseSnapshot.complete(Unit)
        }
        composeRule.waitForIdle()

        assertEquals(0, repo.createCalls)
        assertTrue(randomCreatedCallbacks.isEmpty())
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        assertTrue(haptics.events.isEmpty())
        assertEquals(false, viewModel.uiState.value.isCreatingRandom)
    }

    @Test
    fun liveCreateScreenClearsDraftAndDisablesSubmitAfterAccountSwitchToB() {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val createVm = com.fastmask.ui.create.CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        composeRule.setContent {
            FastMaskTheme {
                com.fastmask.ui.create.CreateMaskedEmailScreen(
                    onNavigateBack = {},
                    onCreated = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    showDemoBanner = false,
                    viewModel = createVm,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            createVm.onDomainChange("alice.example")
            createVm.onDescriptionChange("Account A secret")
        }
        composeRule.waitForIdle()

        val createButtonLabel = composeRule.activity.getString(R.string.create_email_button)
        composeRule.onNodeWithText(createButtonLabel).assertIsEnabled()

        composeRule.runOnIdle {
            runBlocking {
                sessionRepo.accountOwner = "account:b"
                sessionRepo.signIn("token-b")
            }
        }
        composeRule.waitForIdle()

        assertTrue(createVm.uiState.value.isAccountStale)
        assertEquals("", createVm.uiState.value.forDomain)
        assertEquals("", createVm.uiState.value.description)
        composeRule.onNodeWithText(createButtonLabel).assertIsNotEnabled()
        assertEquals(0, repo.createCalls)
    }
}
