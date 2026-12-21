package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class PinnedMasksUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun pinnedChipMatcher() =
        hasText(string(R.string.filter_pinned), substring = true) and isToggleable()

    private fun pinnedSectionHeaderMatcher() =
        hasText(string(R.string.list_section_pinned)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun pinnedFilterChipSelectsPinnedMasksAndShowsSectionHeaderWhenAllSelected() {
        val now = Instant.now()
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now),
            mask("m2", state = EmailState.DISABLED, createdAt = now.minusSeconds(60), lastMessageAt = now.minusSeconds(60)),
        )
        val pinnedIds = setOf("m2")

        composeRule.setContent {
            FastMaskTheme {
                var selectedFilter by remember { mutableStateOf(EmailFilter.ALL) }
                val state = remember(selectedFilter) {
                    MaskedEmailListUiState(
                        emails = masks,
                        pinnedIds = pinnedIds,
                        selectedFilter = selectedFilter,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = { selectedFilter = it },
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

        // Leading Pinned section header appears when All is selected and m2 is pinned.
        composeRule.onNode(pinnedSectionHeaderMatcher()).assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed()

        // Tap Pinned filter chip: shows only pinned mask, hides unpinned mask, and omits duplicate Pinned header.
        composeRule.onNode(pinnedChipMatcher()).performClick()
        composeRule.onNode(pinnedChipMatcher()).assertIsOn()
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertDoesNotExist()
        composeRule.onNode(pinnedSectionHeaderMatcher()).assertDoesNotExist()
    }

    @Test
    fun selectingPinnedWithZeroPinnedMasksShowsNoMatchesAndShowAllResetsFilter() {
        val now = Instant.now()
        val masks = listOf(mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now))
        var lastSelectedFilter = EmailFilter.ALL

        composeRule.setContent {
            FastMaskTheme {
                var selectedFilter by remember { mutableStateOf(EmailFilter.ALL) }
                val state = remember(selectedFilter) {
                    MaskedEmailListUiState(
                        emails = masks,
                        pinnedIds = emptySet(),
                        selectedFilter = selectedFilter,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = { filter ->
                        lastSelectedFilter = filter
                        selectedFilter = filter
                    },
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

        composeRule.onNode(pinnedChipMatcher()).performClick()
        composeRule.onNodeWithText(string(R.string.email_list_no_matches)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed().performClick()

        assertEquals(EmailFilter.ALL, lastSelectedFilter)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
    }
}
