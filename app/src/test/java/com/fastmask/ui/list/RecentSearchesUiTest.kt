package com.fastmask.ui.list

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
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
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class RecentSearchesUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private class HoldableDispatcher : CoroutineDispatcher() {
        @Volatile
        var held: Boolean = false
        private val pending = CopyOnWriteArrayList<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (held) {
                pending += block
            } else {
                block.run()
            }
        }

        fun releaseAll() {
            held = false
            while (pending.isNotEmpty()) {
                val batch = pending.toList()
                pending.clear()
                batch.forEach(Runnable::run)
            }
        }
    }

    private fun viewModel(
        recentRepo: FakeRecentSearchesRepository = FakeRecentSearchesRepository(
            listOf("amazon.com", "github", "newsletter"),
        ),
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ) = MaskedEmailListViewModel(
        maskedEmailRepository = FakeMaskedEmailRepository(
            emails = listOf(
                mask("1", email = "shop@fastmail.com", forDomain = "amazon.com", description = "Amazon"),
                mask("2", email = "dev@fastmail.com", forDomain = "github.com", description = "GitHub"),
            ),
        ),
        sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = FakeSwipeActionSetting(),
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = defaultDispatcher,
        recentSearchesRepository = recentRepo,
    )

    @Test
    fun `recent searches shelf shows on empty search focus, supports chip replay, single remove, and clear`() {
        val recentRepo = FakeRecentSearchesRepository(listOf("amazon.com", "github"))
        val vm = viewModel(recentRepo)

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        // Hidden before focusing the search bar.
        composeRule.onNodeWithTag("recent_searches_shelf").assertDoesNotExist()

        // Focus empty search field -> shelf appears.
        val searchLabel = string(R.string.email_list_search_placeholder)
        composeRule.onNodeWithContentDescription(searchLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recent_searches_shelf").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_recent_searches)).assertIsDisplayed()
        composeRule.onNodeWithText("amazon.com").assertIsDisplayed()
        composeRule.onNodeWithText("github").assertIsDisplayed()

        // Remove single chip -> chip disappears, other remains.
        composeRule.onNodeWithContentDescription(
            string(R.string.email_list_remove_recent_search, "github"),
        ).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("amazon.com"), recentRepo.current)
        composeRule.onNodeWithText("amazon.com").assertIsDisplayed()

        // Tap chip -> replays query and hides shelf.
        composeRule.onNodeWithText("amazon.com").performClick()
        composeRule.waitForIdle()

        assertEquals("amazon.com", vm.searchQuery.value)
        composeRule.onNodeWithTag("recent_searches_shelf").assertIsNotDisplayed()

        // Clear search text -> shelf reappears because search field is blank & focused.
        composeRule.onNodeWithContentDescription(string(R.string.email_list_clear_search)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recent_searches_shelf").assertIsDisplayed()

        // Tap Clear -> clears history and hides shelf.
        composeRule.onNodeWithText(string(R.string.email_list_clear_recent_searches)).performClick()
        composeRule.waitForIdle()

        assertEquals(emptyList<String>(), recentRepo.current)
        composeRule.onNodeWithTag("recent_searches_shelf").assertIsNotDisplayed()
    }

    @Test
    fun `IME search records trimmed query into recent searches`() {
        val recentRepo = FakeRecentSearchesRepository()
        val vm = viewModel(recentRepo)

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitForIdle()

        val searchLabel = string(R.string.email_list_search_placeholder)
        composeRule.onNodeWithContentDescription(searchLabel).performClick()
        composeRule.onNodeWithContentDescription(searchLabel).performTextInput("  github  ")
        composeRule.waitForIdle()

        // Keystrokes alone must not record into recent searches.
        assertEquals(emptyList<String>(), recentRepo.current)

        // IME search action submits and records the trimmed query.
        composeRule.onNodeWithContentDescription(searchLabel).performImeAction()
        composeRule.waitForIdle()

        assertEquals(listOf("github"), recentRepo.current)
    }

    @Test
    fun `pending unapplied query does not leak into recent searches on row open or copy`() {
        val recentRepo = FakeRecentSearchesRepository()
        val dispatcher = HoldableDispatcher()
        val vm = viewModel(recentRepo = recentRepo, defaultDispatcher = dispatcher)
        val openedIds = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = { openedIds += it },
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = vm,
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 3_000) {
            vm.uiState.value.filteredEmails.size == 2
        }
        composeRule.waitForIdle()

        // Case 1: Unfiltered snapshot ("") while user types a pending query ("github") before results refresh.
        dispatcher.held = true
        vm.onSearchQueryChange("github")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS + 50L))
        composeRule.waitForIdle()

        assertEquals("github", vm.searchQuery.value)
        assertEquals("", vm.uiState.value.appliedSearchQuery)

        // Opening and copying an old unfiltered row must NOT record the pending query "github".
        composeRule.onNodeWithText("Amazon", substring = true).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("1"), openedIds)
        assertEquals(emptyList<String>(), recentRepo.current)

        val copyLabel = string(R.string.list_copy_action)
        composeRule.onAllNodesWithContentDescription(copyLabel)[0].performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), recentRepo.current)

        // Case 2: Query A ("amazon") is applied, then user types pending Query B ("github") before refresh.
        dispatcher.releaseAll()
        vm.onSearchQueryChange("amazon")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS + 50L))
        composeRule.waitForIdle()
        assertEquals("amazon", vm.uiState.value.appliedSearchQuery)

        dispatcher.held = true
        vm.onSearchQueryChange("github")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS + 50L))
        composeRule.waitForIdle()

        assertEquals("github", vm.searchQuery.value)
        assertEquals("amazon", vm.uiState.value.appliedSearchQuery)

        // Opening the Amazon row must record the applied query "amazon", not the pending query "github".
        composeRule.onNodeWithText("Amazon", substring = true).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("amazon"), recentRepo.current)

        // Copying the Amazon row must also record "amazon", not "github".
        runBlocking { recentRepo.remove("amazon") }
        composeRule.onAllNodesWithContentDescription(copyLabel)[0].performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("amazon"), recentRepo.current)

        dispatcher.releaseAll()
    }
}
