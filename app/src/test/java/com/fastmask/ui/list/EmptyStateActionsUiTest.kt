package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.testutil.mask
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class EmptyStateActionsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun defaultSortActionDescription(): String = string(
        R.string.list_sort_action_description,
        string(R.string.list_sort_last_activity),
        string(R.string.list_sort_direction_newest),
    )

    private fun assertQueryControlsHidden() {
        composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
            .assertDoesNotExist()
        for (filter in listOf(EmailFilter.ALL, EmailFilter.ENABLED, EmailFilter.DISABLED, EmailFilter.DELETED)) {
            composeRule.onNode(hasText(string(filter.labelRes)) and hasClickAction())
                .assertDoesNotExist()
        }
        composeRule.onNodeWithContentDescription(defaultSortActionDescription())
            .assertDoesNotExist()
    }

    private fun assertQueryControlsDisplayed() {
        composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
            .assertIsDisplayed()
        for (filter in listOf(EmailFilter.ALL, EmailFilter.ENABLED, EmailFilter.DISABLED, EmailFilter.DELETED)) {
            composeRule.onNode(hasText(string(filter.labelRes)) and hasClickAction())
                .assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription(defaultSortActionDescription())
            .assertIsDisplayed()
    }

    @Test
    fun emptyBlockRendersPrimaryCreateAndSecondaryRandomButtons() {
        var createTaps = 0
        var randomTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                EmptyBlock(
                    onCreateMask = { createTaps++ },
                    onRandomMask = { randomTaps++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.create_email_button))
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, createTaps)

        composeRule.onNodeWithText(string(R.string.list_random_mask))
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, randomTaps)
    }

    @Test
    fun emptyBlockDisablesRandomMaskButtonWhileCreating() {
        var randomTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                EmptyBlock(
                    onCreateMask = {},
                    onRandomMask = { randomTaps++ },
                    isCreatingRandom = true,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.list_random_mask))
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertEquals(0, randomTaps)
    }

    @Test
    fun emptyListShowsInlineActionsAndHidesCreateFab() {
        var createTaps = 0
        var randomTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = emptyList(),
                        isLoading = false,
                        error = null,
                    ),
                    chromeActions = ListChromeActions(
                        onNavigateToCreate = { createTaps++ },
                        onRandomMask = { randomTaps++ },
                    ),
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.create_email_button))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, createTaps)

        composeRule.onNodeWithText(string(R.string.list_random_mask))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, randomTaps)

        composeRule.onNodeWithContentDescription(string(R.string.email_list_create_fab))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.email_list_create_description))
            .assertDoesNotExist()
    }

    @Test
    fun createFabReappearsOnceAccountHasAtLeastOneMask() {
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = emptyList(),
                isLoading = false,
                error = null,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(uiState = uiState)
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.email_list_create_fab))
            .assertDoesNotExist()

        uiState = MaskedEmailListUiState(
            emails = listOf(mask("m-1")),
            isLoading = false,
            error = null,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_list_create_fab))
            .assertIsDisplayed()
    }

    @Test
    fun noMatchesStatePreservesNoMatchesBlockAndShowsCreateFab() {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = listOf(mask("m-1", forDomain = "https://github.com")),
                        appliedSearchQuery = "nonexistent-site.example",
                        isLoading = false,
                    ),
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.email_list_no_matches)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_empty)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.email_list_create_fab))
            .assertIsDisplayed()
    }

    @Test
    fun contentModeMapsUiStatesAccurately() {
        assertEquals(
            ListContentMode.LOADING,
            MaskedEmailListUiState(isLoading = true, emails = emptyList()).contentMode(),
        )
        assertEquals(
            ListContentMode.ERROR,
            MaskedEmailListUiState(
                emails = emptyList(),
                error = UiError(R.string.error_load_emails, UiErrorAction.RETRY),
            ).contentMode(),
        )
        assertEquals(
            ListContentMode.EMPTY,
            MaskedEmailListUiState(emails = emptyList(), isLoading = false, error = null).contentMode(),
        )
        assertEquals(
            ListContentMode.NO_MATCHES,
            MaskedEmailListUiState(
                emails = listOf(mask("m-1", forDomain = "https://github.com")),
                appliedSearchQuery = "zzz",
            ).contentMode(),
        )
        assertEquals(
            ListContentMode.LIST,
            MaskedEmailListUiState(emails = listOf(mask("m-1"))).contentMode(),
        )
    }

    @Test
    fun showQueryControlsReflectsEmailsSearchAndFilterState() {
        assertFalse(MaskedEmailListUiState(emails = emptyList()).showQueryControls)
        assertFalse(
            MaskedEmailListUiState(
                emails = emptyList(),
                appliedSearchQuery = "   ",
                selectedFilter = EmailFilter.ALL,
            ).showQueryControls,
        )
        assertTrue(MaskedEmailListUiState(emails = listOf(mask("m-1"))).showQueryControls)
        assertTrue(
            MaskedEmailListUiState(
                emails = emptyList(),
                appliedSearchQuery = "github",
            ).showQueryControls,
        )
        assertTrue(
            MaskedEmailListUiState(
                emails = emptyList(),
                selectedFilter = EmailFilter.ENABLED,
            ).showQueryControls,
        )
    }

    @Test
    fun emptyListHidesQueryControlsWhileKeepingTopBarActionsAndOfflineBanner() {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = emptyList(),
                        isLoading = false,
                        error = null,
                        cachedAt = Instant.now().minusSeconds(120),
                    ),
                )
            }
        }

        assertQueryControlsHidden()
        composeRule.onNodeWithTag("random_mask_action").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.email_list_settings))
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_offline_cached, ""), substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun initialLoadingStateHidesQueryControls() {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = emptyList(),
                        isLoading = true,
                        error = null,
                    ),
                )
            }
        }

        assertQueryControlsHidden()
    }

    @Test
    fun fullScreenErrorStateHidesQueryControls() {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = emptyList(),
                        isLoading = false,
                        error = UiError(R.string.error_load_emails, UiErrorAction.RETRY),
                    ),
                )
            }
        }

        assertQueryControlsHidden()
    }

    @Test
    fun queryControlsAppearWhenMaskAddedOrSearchOrFilterActive() {
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = emptyList(),
                isLoading = false,
                error = null,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(uiState = uiState)
            }
        }

        assertQueryControlsHidden()

        uiState = MaskedEmailListUiState(emails = listOf(mask("m-1")))
        composeRule.waitForIdle()
        assertQueryControlsDisplayed()

        uiState = MaskedEmailListUiState(emails = emptyList(), appliedSearchQuery = "github")
        composeRule.waitForIdle()
        assertQueryControlsDisplayed()

        uiState = MaskedEmailListUiState(emails = emptyList(), selectedFilter = EmailFilter.ENABLED)
        composeRule.waitForIdle()
        assertQueryControlsDisplayed()
    }

    @Test
    fun openSortSheetDismissesWhenListBecomesEmpty() {
        var uiState by mutableStateOf(
            MaskedEmailListUiState(emails = listOf(mask("m-1"))),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(uiState = uiState)
            }
        }

        composeRule.onNodeWithContentDescription(defaultSortActionDescription())
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertIsDisplayed()

        uiState = MaskedEmailListUiState(emails = emptyList())
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertDoesNotExist()
        assertQueryControlsHidden()
    }

    @Test
    fun nonBlankRawQueryBeforeDebounceKeepsControlsMountedAndPreservesFocusWhenListEmpties() {
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(mask("m-1")),
                appliedSearchQuery = "",
            ),
        )
        val searchQueryFlow = MutableStateFlow("")

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    searchQueryFlow = searchQueryFlow,
                    queryActions = ListQueryActions(
                        onSearchQueryChange = { searchQueryFlow.value = it },
                    ),
                )
            }
        }

        val searchField = composeRule.onNodeWithContentDescription(
            string(R.string.email_list_search_placeholder),
        )
        searchField.performClick()
        searchField.performTextInput("a")
        composeRule.waitForIdle()

        assertEquals("a", searchQueryFlow.value)
        searchField.assertIsFocused()

        // Refresh removes the last mask before the search debounce updates appliedSearchQuery.
        uiState = MaskedEmailListUiState(
            emails = emptyList(),
            appliedSearchQuery = "",
        )
        composeRule.waitForIdle()

        assertQueryControlsDisplayed()
        searchField.assertIsFocused()
        searchField.assertTextContains("a")

        // Clearing the live query while the list is still empty hides controls again.
        searchQueryFlow.value = ""
        composeRule.waitForIdle()
        assertQueryControlsHidden()
    }

    @Test
    fun openSortSheetStaysOpenWhenListEmptiesWithLiveRawQueryAndDismissesWhenCleared() {
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(mask("m-1")),
                appliedSearchQuery = "",
            ),
        )
        val searchQueryFlow = MutableStateFlow("a")

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    searchQueryFlow = searchQueryFlow,
                )
            }
        }

        composeRule.onNodeWithContentDescription(defaultSortActionDescription())
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertIsDisplayed()

        uiState = MaskedEmailListUiState(
            emails = emptyList(),
            appliedSearchQuery = "",
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertIsDisplayed()
        assertQueryControlsDisplayed()

        searchQueryFlow.value = ""
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertDoesNotExist()
        assertQueryControlsHidden()
    }
}
