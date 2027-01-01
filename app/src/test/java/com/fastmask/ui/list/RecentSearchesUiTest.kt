package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class RecentSearchesUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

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
}
