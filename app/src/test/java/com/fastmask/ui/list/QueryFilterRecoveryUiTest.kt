package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class QueryFilterRecoveryUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        context.getString(id, *args)

    private fun plural(@PluralsRes id: Int, quantity: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, quantity, *args)

    private fun mask(
        id: String,
        email: String,
        state: EmailState,
        note: String? = null,
        domain: String? = null,
    ): MaskedEmail {
        val now = Instant.now()
        return MaskedEmail(
            id = id,
            email = email,
            state = state,
            forDomain = domain,
            description = note,
            createdBy = null,
            url = null,
            emailPrefix = null,
            createdAt = now,
            lastMessageAt = now,
        )
    }

    private fun MaskedEmailListUiState.withQueryOrFilter(
        searchQuery: String = this.searchQuery,
        selectedFilter: EmailFilter = this.selectedFilter,
    ): MaskedEmailListUiState = MaskedEmailListUiState(
        emails = emails,
        searchQuery = searchQuery,
        selectedFilter = selectedFilter,
    )

    private fun filterChipTexts(label: String): List<String> =
        composeRule.onNode(hasText(label) and hasClickAction())
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }

    @Test
    fun searchingArchivedMaskWhileActiveSelectedShowsQueryCountsAndSwitchesToAllKeepingQuery() {
        val activeMask = mask("1", "github.123@fastmail.com", EmailState.ENABLED, domain = "github.com")
        val archivedMask = mask("2", "bank.456@fastmail.com", EmailState.DELETED, note = "Old bank")
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(activeMask, archivedMask),
                searchQuery = "bank",
                selectedFilter = EmailFilter.ENABLED,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = { uiState = uiState.withQueryOrFilter(searchQuery = it) },
                    onFilterSelect = { uiState = uiState.withQueryOrFilter(selectedFilter = it) },
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val activeLabel = string(R.string.filter_enabled)
        val archivedLabel = string(R.string.filter_deleted)
        val allLabel = string(R.string.filter_all)

        assertTrue("Active chip should show 0: ${filterChipTexts(activeLabel)}", "0" in filterChipTexts(activeLabel))
        assertTrue("Archived chip should show 1: ${filterChipTexts(archivedLabel)}", "1" in filterChipTexts(archivedLabel))
        assertTrue("All chip should show 1: ${filterChipTexts(allLabel)}", "1" in filterChipTexts(allLabel))

        composeRule.onNodeWithText(
            string(R.string.email_list_result_count_other_statuses, 0, activeLabel, 1),
        ).assertIsDisplayed()

        composeRule.onNodeWithText(
            plural(R.plurals.email_list_no_matches_other_statuses, 1, activeLabel, 1),
        ).assertIsDisplayed()

        val showAllButton = composeRule.onNodeWithText(string(R.string.email_list_show_all_matches, 1))
        showAllButton.assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_clear_search)).assertIsDisplayed()

        showAllButton.performClick()
        composeRule.waitForIdle()

        assertEquals(EmailFilter.ALL, uiState.selectedFilter)
        assertEquals("bank", uiState.searchQuery)
        composeRule.onNodeWithText(archivedMask.email).assertIsDisplayed()
    }

    @Test
    fun zeroMatchesInAnyStatusExposesDualActionsAndClearSearchLeavesShowAllAvailable() {
        val archivedMask = mask("1", "bank.456@fastmail.com", EmailState.DELETED, note = "Old bank")
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(archivedMask),
                searchQuery = "zzzz",
                selectedFilter = EmailFilter.ENABLED,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = { uiState = uiState.withQueryOrFilter(searchQuery = it) },
                    onFilterSelect = { uiState = uiState.withQueryOrFilter(selectedFilter = it) },
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val activeLabel = string(R.string.filter_enabled)
        val allLabel = string(R.string.filter_all)
        assertTrue("Active chip should show 0", "0" in filterChipTexts(activeLabel))
        assertTrue("All chip should show 0", "0" in filterChipTexts(allLabel))

        composeRule.onNodeWithText(string(R.string.email_list_result_count_none)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_no_matches_query_any)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_clear_search)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed()

        // Tapping Clear search when Active bucket is empty still exposes Show all.
        composeRule.onNodeWithText(string(R.string.email_list_clear_search)).performClick()
        composeRule.waitForIdle()

        assertEquals("", uiState.searchQuery)
        assertEquals(EmailFilter.ENABLED, uiState.selectedFilter)
        composeRule.onNodeWithText(string(R.string.email_list_no_matches_filter, activeLabel)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(EmailFilter.ALL, uiState.selectedFilter)
        composeRule.onNodeWithText(archivedMask.email).assertIsDisplayed()
    }

    @Test
    fun directShowAllFromZeroMatchesDualActionStateResetsFilter() {
        val archivedMask = mask("1", "bank.456@fastmail.com", EmailState.DELETED, note = "Old bank")
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(archivedMask),
                searchQuery = "zzzz",
                selectedFilter = EmailFilter.ENABLED,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = { uiState = uiState.withQueryOrFilter(searchQuery = it) },
                    onFilterSelect = { uiState = uiState.withQueryOrFilter(selectedFilter = it) },
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(EmailFilter.ALL, uiState.selectedFilter)
        assertEquals("zzzz", uiState.searchQuery)
        composeRule.onNodeWithText(string(R.string.email_list_no_matches_query)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_clear_search)).assertIsDisplayed()
    }

    @Test
    fun filteredSearchResultCounterDistinguishesMatchesOnlyInFilterVsOtherStatuses() {
        val activeBank = mask("1", "bank.active@fastmail.com", EmailState.ENABLED, note = "Bank")
        val archivedBank = mask("2", "bank.old@fastmail.com", EmailState.DELETED, note = "Bank old")
        val activeShop = mask("3", "shop@fastmail.com", EmailState.ENABLED, note = "Shop")
        var uiState by mutableStateOf(
            MaskedEmailListUiState(
                emails = listOf(activeBank, archivedBank, activeShop),
                searchQuery = "bank",
                selectedFilter = EmailFilter.ENABLED,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = { uiState = uiState.withQueryOrFilter(searchQuery = it) },
                    onFilterSelect = { uiState = uiState.withQueryOrFilter(selectedFilter = it) },
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val activeLabel = string(R.string.filter_enabled)
        composeRule.onNodeWithText(
            string(R.string.email_list_result_count_other_statuses, 1, activeLabel, 2),
        ).assertIsDisplayed()

        uiState = uiState.withQueryOrFilter(searchQuery = "shop")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(
            string(R.string.email_list_result_count_in_filter, 1, activeLabel),
        ).assertIsDisplayed()
    }

    @Test
    fun whitespaceQueryWithEmptyFilterShowsFilterOnlyRecovery() {
        val activeMask = mask("1", "github.123@fastmail.com", EmailState.ENABLED)
        val uiState = MaskedEmailListUiState(
            emails = listOf(activeMask),
            searchQuery = "   ",
            selectedFilter = EmailFilter.DELETED,
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = {},
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val archivedLabel = string(R.string.filter_deleted)
        composeRule.onNodeWithText(string(R.string.email_list_no_matches_filter, archivedLabel)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_clear_search)).assertDoesNotExist()
    }

    @Test
    fun stateBlockScrollsVerticallyInCompactHeightAt200PercentFontScale() {
        var showAllClicks = 0
        var clearSearchClicks = 0

        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                FastMaskTheme {
                    Box(Modifier.size(width = 360.dp, height = 180.dp)) {
                        NoMatchesBlock(
                            hasQuery = true,
                            onClearSearch = { clearSearchClicks++ },
                            selectedFilter = EmailFilter.ENABLED,
                            allMatchesCount = 2,
                            onShowAll = { showAllClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(string(R.string.email_list_show_all_matches, 2))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.email_list_clear_search))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, showAllClicks)
        assertEquals(1, clearSearchClicks)
    }
}
