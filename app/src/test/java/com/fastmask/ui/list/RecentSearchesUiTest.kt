package com.fastmask.ui.list

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeRecentSearchesRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class RecentSearchesUiTest {

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(effectContext = mainDispatcherRule.dispatcher),
    )

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private class HoldableDispatcher : CoroutineDispatcher() {
        @Volatile
        var hold: Boolean = false
        private val pending = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (hold) {
                synchronized(pending) {
                    if (hold) {
                        pending.addLast(block)
                        return
                    }
                }
            }
            block.run()
        }

        fun releaseAll() {
            hold = false
            while (true) {
                val next = synchronized(pending) { pending.removeFirstOrNull() } ?: break
                next.run()
            }
        }
    }

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        sessionRepo: FakeSessionRepository,
        recentRepo: FakeRecentSearchesRepository,
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.dispatcher,
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = sessionRepo,
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = defaultDispatcher,
        recentSearchesRepository = recentRepo,
    )

    private fun advanceDebounce() {
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
    }

    @Test
    fun shelfAppearsWhenFocusedWithBlankQueryAndSupportsReplayRemoveAndClear() {
        val masks = listOf(
            mask("m1", forDomain = "amazon.com", description = "Amazon"),
            mask("m2", forDomain = "github.com", description = "GitHub"),
        )
        val queryFlow = MutableStateFlow("")
        val replayed = mutableListOf<String>()
        val removed = mutableListOf<String>()
        var cleared = false

        composeRule.setContent {
            FastMaskTheme {
                var recentSearches by remember {
                    mutableStateOf(listOf("amazon.com", "github", "newsletter"))
                }
                val state = remember(recentSearches) {
                    MaskedEmailListUiState(
                        emails = masks,
                        recentSearches = recentSearches,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    searchQueryFlow = queryFlow,
                    queryActions = ListQueryActions(
                        onSearchQueryChange = { queryFlow.value = it },
                        onSelectRecentSearch = { q ->
                            replayed += q
                            queryFlow.value = q
                        },
                        onRemoveRecentSearch = { q ->
                            removed += q
                            recentSearches = recentSearches.filterNot { it == q }
                        },
                        onClearRecentSearches = {
                            cleared = true
                            recentSearches = emptyList()
                        },
                    ),
                )
            }
        }

        // Hidden initially before the search field is focused.
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertDoesNotExist()

        // Focus search field with blank query -> shelf becomes visible.
        composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_recent_searches)).assertIsDisplayed()
        composeRule.onNodeWithText("amazon.com").assertIsDisplayed()
        composeRule.onNodeWithText("github").assertIsDisplayed()

        // Remove single chip -> chip disappears, others remain.
        composeRule.onNodeWithContentDescription(
            string(R.string.email_list_remove_recent_search, "github"),
        ).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("github"), removed)
        composeRule.onNodeWithText("github").assertDoesNotExist()
        composeRule.onNodeWithText("amazon.com").assertIsDisplayed()

        // Tap chip -> replays query and hides shelf because query is no longer blank.
        composeRule.onNodeWithText("amazon.com").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("amazon.com"), replayed)
        assertEquals("amazon.com", queryFlow.value)
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertDoesNotExist()

        // Clear query -> shelf reappears while search field is still focused.
        queryFlow.value = ""
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertIsDisplayed()

        // Tap Clear -> clears all history and hides shelf.
        composeRule.onNodeWithText(string(R.string.email_list_recent_searches_clear)).performClick()
        composeRule.waitForIdle()
        assertTrue(cleared)
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertDoesNotExist()
    }

    @Test
    fun exitingShelfControlsAreInertAndAbsentFromSemanticsAfterTypingNewQuery() {
        val masks = listOf(
            mask("m1", forDomain = "amazon.com", description = "Amazon"),
            mask("m2", forDomain = "github.com", description = "GitHub"),
        )
        val queryFlow = MutableStateFlow("")
        val replayed = mutableListOf<String>()
        val removed = mutableListOf<String>()
        var cleared = false
        var latestHistory = listOf("amazon.com", "github", "newsletter")

        composeRule.setContent {
            FastMaskTheme {
                var recentSearches by remember { mutableStateOf(latestHistory) }
                val state = remember(recentSearches) {
                    MaskedEmailListUiState(
                        emails = masks,
                        recentSearches = recentSearches,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    searchQueryFlow = queryFlow,
                    queryActions = ListQueryActions(
                        onSearchQueryChange = { queryFlow.value = it },
                        onSelectRecentSearch = { q ->
                            replayed += q
                            queryFlow.value = q
                        },
                        onRemoveRecentSearch = { q ->
                            removed += q
                            recentSearches = recentSearches.filterNot { it == q }
                            latestHistory = recentSearches
                        },
                        onClearRecentSearches = {
                            cleared = true
                            recentSearches = emptyList()
                            latestHistory = recentSearches
                        },
                    ),
                )
            }
        }

        val searchField = composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
        val clearLabel = string(R.string.email_list_recent_searches_clear)
        val removeGithubLabel = string(R.string.email_list_remove_recent_search, "github")

        // Focus search field with blank query -> shelf becomes visible.
        searchField.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertIsDisplayed()

        // Record the live coordinates of select, remove, and Clear before the shelf begins exiting.
        val selectCenter = composeRule.onNodeWithText("amazon.com").fetchSemanticsNode().boundsInRoot.center
        val removeCenter = composeRule.onNodeWithContentDescription(removeGithubLabel)
            .fetchSemanticsNode().boundsInRoot.center
        val clearCenter = composeRule.onNodeWithText(clearLabel).fetchSemanticsNode().boundsInRoot.center

        try {
            composeRule.mainClock.autoAdvance = false

            // Type a new query so the shelf begins its AnimatedVisibility exit while paused mid-flight.
            searchField.performTextInput("bank")
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            ShadowLooper.idleMainLooper()
            composeRule.mainClock.advanceTimeByFrame()

            assertEquals("bank", queryFlow.value)

            // Confirm the shelf is still composed mid-exit (animation paused) while its controls
            // have no click actions and are absent from merged interaction/accessibility semantics.
            composeRule.onNodeWithText("amazon.com", useUnmergedTree = true)
                .assertExists()
                .assert(hasClickAction().not())
            composeRule.onNodeWithText(clearLabel, useUnmergedTree = true)
                .assertExists()
                .assert(hasClickAction().not())

            composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertDoesNotExist()
            composeRule.onNodeWithText(clearLabel).assertDoesNotExist()
            composeRule.onNodeWithText("amazon.com").assertDoesNotExist()
            composeRule.onNodeWithContentDescription(removeGithubLabel).assertDoesNotExist()
            composeRule.onNodeWithContentDescription(removeGithubLabel, useUnmergedTree = true).assertDoesNotExist()

            // Attempt stale select, remove, and Clear via direct touch at the outgoing controls' coordinates.
            composeRule.onRoot().performTouchInput {
                click(selectCenter)
                click(removeCenter)
                click(clearCenter)
            }
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText("amazon.com", useUnmergedTree = true).assertDoesNotExist()
            assertTrue("Stale chip select must not fire while exiting", replayed.isEmpty())
            assertTrue("Stale chip remove must not fire while exiting", removed.isEmpty())
            assertFalse("Stale Clear must not fire while exiting", cleared)
            assertEquals("bank", queryFlow.value)
            assertEquals(listOf("amazon.com", "github", "newsletter"), latestHistory)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun exitingShelfControlsAreInertAndAbsentFromSemanticsAfterLosingFocus() {
        val masks = listOf(
            mask("m1", forDomain = "amazon.com", description = "Amazon"),
            mask("m2", forDomain = "github.com", description = "GitHub"),
        )
        val queryFlow = MutableStateFlow("")
        val replayed = mutableListOf<String>()
        val removed = mutableListOf<String>()
        var cleared = false
        var focusManager: androidx.compose.ui.focus.FocusManager? = null

        composeRule.setContent {
            FastMaskTheme {
                focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                val state = remember {
                    MaskedEmailListUiState(
                        emails = masks,
                        recentSearches = listOf("amazon.com", "github"),
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    searchQueryFlow = queryFlow,
                    queryActions = ListQueryActions(
                        onSearchQueryChange = { queryFlow.value = it },
                        onSelectRecentSearch = { q ->
                            replayed += q
                            queryFlow.value = q
                        },
                        onRemoveRecentSearch = { removed += it },
                        onClearRecentSearches = { cleared = true },
                    ),
                )
            }
        }

        val searchField = composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
        val clearLabel = string(R.string.email_list_recent_searches_clear)
        val removeGithubLabel = string(R.string.email_list_remove_recent_search, "github")

        searchField.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertIsDisplayed()

        val selectCenter = composeRule.onNodeWithText("amazon.com").fetchSemanticsNode().boundsInRoot.center
        val removeCenter = composeRule.onNodeWithContentDescription(removeGithubLabel)
            .fetchSemanticsNode().boundsInRoot.center
        val clearCenter = composeRule.onNodeWithText(clearLabel).fetchSemanticsNode().boundsInRoot.center

        try {
            composeRule.mainClock.autoAdvance = false

            composeRule.runOnUiThread { focusManager?.clearFocus() }
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithText("amazon.com", useUnmergedTree = true)
                .assertExists()
                .assert(hasClickAction().not())
            composeRule.onNodeWithText(clearLabel, useUnmergedTree = true)
                .assertExists()
                .assert(hasClickAction().not())

            composeRule.onNodeWithTag(RECENT_SEARCHES_SHELF_TAG).assertDoesNotExist()
            composeRule.onNodeWithText(clearLabel).assertDoesNotExist()
            composeRule.onNodeWithText("amazon.com").assertDoesNotExist()
            composeRule.onNodeWithContentDescription(removeGithubLabel).assertDoesNotExist()
            composeRule.onNodeWithContentDescription(removeGithubLabel, useUnmergedTree = true).assertDoesNotExist()

            composeRule.onRoot().performTouchInput {
                click(selectCenter)
                click(removeCenter)
                click(clearCenter)
            }
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText("amazon.com", useUnmergedTree = true).assertDoesNotExist()
            assertTrue("Stale chip select must not fire after losing focus", replayed.isEmpty())
            assertTrue("Stale chip remove must not fire after losing focus", removed.isEmpty())
            assertFalse("Stale Clear must not fire after losing focus", cleared)
            assertEquals("", queryFlow.value)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun heldDerivationRecordsAppliedQueryNotUnappliedInputOnOpenAndCopy() {
        val amazon = mask("m1", email = "shop@fastmail.com", forDomain = "amazon.com", description = "Amazon")
        val github = mask("m2", email = "code@fastmail.com", forDomain = "github.com", description = "GitHub")
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val recentRepo = FakeRecentSearchesRepository()
        val holdableDispatcher = HoldableDispatcher()
        val viewModel = createViewModel(
            repo = FakeMaskedEmailRepository(emails = listOf(amazon, github)),
            sessionRepo = sessionRepo,
            recentRepo = recentRepo,
            defaultDispatcher = holdableDispatcher,
        )
        val opened = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = { opened += it },
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }

        try {
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            composeRule.waitForIdle()
            assertEquals(2, viewModel.uiState.value.filteredEmails.size)
            assertEquals("", viewModel.uiState.value.appliedSearchQuery)

            // Case 1: Unfiltered list is visible, user types "github" while derivation is held
            // (even past the debounce window), then opens and copies the visible Amazon row ->
            // unapplied "github" must NOT be recorded.
            holdableDispatcher.hold = true
            composeRule.runOnIdle { viewModel.onSearchQueryChange("github") }
            advanceDebounce()
            assertEquals("github", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.appliedSearchQuery)

            composeRule.onNodeWithText(amazon.email).performClick()
            composeRule.onAllNodesWithContentDescription(string(R.string.list_copy_action))
                .onFirst()
                .performClick()
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            composeRule.waitForIdle()

            assertEquals(listOf(amazon.id), opened)
            assertTrue(
                "Tapping unfiltered rows while query derivation is held must not record unapplied query",
                recentRepo.recordCalls.isEmpty(),
            )

            // Release derivation and apply query A ("amazon").
            holdableDispatcher.releaseAll()
            composeRule.runOnIdle { viewModel.onSearchQueryChange("amazon") }
            advanceDebounce()
            assertEquals("amazon", viewModel.uiState.value.appliedSearchQuery)
            assertEquals(listOf(amazon.id), viewModel.uiState.value.filteredEmails.map { it.id })

            // Case 2: Results for "amazon" are visible, user types "github" while derivation is held
            // (even past the debounce window), then opens and copies the visible Amazon row ->
            // applied query "amazon" is recorded, NOT "github".
            holdableDispatcher.hold = true
            composeRule.runOnIdle { viewModel.onSearchQueryChange("github") }
            advanceDebounce()
            assertEquals("github", viewModel.searchQuery.value)
            assertEquals("amazon", viewModel.uiState.value.appliedSearchQuery)

            composeRule.onNodeWithText(amazon.email).performClick()
            composeRule.onNodeWithContentDescription(string(R.string.list_copy_action)).performClick()
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            composeRule.waitForIdle()

            assertEquals(listOf(amazon.id, amazon.id), opened)
            assertEquals(
                listOf(
                    "amazon" to sessionRepo.accountGeneration,
                    "amazon" to sessionRepo.accountGeneration,
                ),
                recentRepo.recordCalls,
            )
        } finally {
            holdableDispatcher.releaseAll()
        }
    }

    @Test
    fun failedClipboardCopyDoesNotRecordRecentSearchUntilCopySucceeds() {
        val amazon = mask("m1", email = "shop@fastmail.com", forDomain = "amazon.com", description = "Amazon")
        val github = mask("m2", email = "code@fastmail.com", forDomain = "github.com", description = "GitHub")
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val recentRepo = FakeRecentSearchesRepository()
        val viewModel = createViewModel(
            repo = FakeMaskedEmailRepository(emails = listOf(amazon, github)),
            sessionRepo = sessionRepo,
            recentRepo = recentRepo,
        )

        val flakyClipboard = mockk<ClipboardManager>()
        var attempts = 0
        var lastClip: ClipData? = null
        every { flakyClipboard.setPrimaryClip(any()) } answers {
            attempts++
            if (attempts == 1) {
                throw SecurityException("OEM clipboard denied")
            }
            lastClip = firstArg()
        }

        composeRule.setContent {
            val baseContext = LocalContext.current
            val failingContext = object : ContextWrapper(baseContext) {
                override fun getSystemService(name: String): Any? =
                    if (name == Context.CLIPBOARD_SERVICE) flakyClipboard else super.getSystemService(name)
            }
            CompositionLocalProvider(LocalContext provides failingContext) {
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
        }

        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
        assertEquals(2, viewModel.uiState.value.emails.size)

        composeRule.runOnIdle { viewModel.onSearchQueryChange("amazon") }
        advanceDebounce()
        assertEquals("amazon", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(listOf(amazon.id), viewModel.uiState.value.filteredEmails.map { it.id })

        // First copy attempt throws SecurityException -> clipboard copy fails, search must NOT be recorded.
        composeRule.onNodeWithContentDescription(string(R.string.list_copy_action)).performClick()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
        assertEquals(1, attempts)
        assertTrue(
            "Failed clipboard copy must not record recent search",
            recentRepo.recordCalls.isEmpty(),
        )

        // Second copy attempt succeeds -> applied query "amazon" is now recorded.
        composeRule.onNodeWithContentDescription(string(R.string.list_copy_action)).performClick()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
        assertEquals(2, attempts)
        assertNotNull(lastClip)
        assertEquals(amazon.email, lastClip!!.getItemAt(0).text.toString())
        assertEquals(
            listOf("amazon" to sessionRepo.accountGeneration),
            recentRepo.recordCalls,
        )
    }
}
