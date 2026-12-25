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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SortMasksBottomSheetUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun mask(
        id: String,
        email: String,
        domain: String? = null,
        state: EmailState = EmailState.ENABLED,
        createdAt: Instant? = Instant.now().minusSeconds(60),
        lastMessageAt: Instant? = null,
    ) = MaskedEmail(
        id = id,
        email = email,
        state = state,
        forDomain = domain,
        description = null,
        createdBy = null,
        url = null,
        emailPrefix = null,
        createdAt = createdAt,
        lastMessageAt = lastMessageAt,
    )

    @Test
    fun sortSheetExposesRadioCriteriaAndAdaptsDirectionLabels() {
        composeRule.setContent {
            var sort by remember { mutableStateOf(MaskSort.DEFAULT) }
            FastMaskTheme {
                SortMasksSheetContent(
                    sort = sort,
                    onSelectField = { sort = sort.withField(it) },
                    onSelectDirection = { sort = sort.copy(direction = it) },
                )
            }
        }

        // Default date direction labels
        composeRule.onNodeWithText(string(R.string.list_sort_direction_newest)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_sort_direction_oldest)).assertIsDisplayed()

        // Criterion rows expose Role.RadioButton and Last activity is initially selected
        val radioRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.onNodeWithText(string(R.string.list_sort_last_activity))
            .assert(radioRole)
            .assertIsSelected()

        // Switching to Site domain adapts labels to A to Z / Z to A
        composeRule.onNodeWithText(string(R.string.list_sort_site_domain)).performClick()
        composeRule.onNodeWithText(string(R.string.list_sort_site_domain)).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.list_sort_direction_a_to_z)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_sort_direction_z_to_a)).assertIsDisplayed()

        // Switching to Status adapts labels to Active first / Archived first
        composeRule.onNodeWithText(string(R.string.list_sort_status)).performClick()
        composeRule.onNodeWithText(string(R.string.list_sort_status)).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.list_sort_direction_active_first)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_sort_direction_archived_first)).assertIsDisplayed()
    }

    @Test
    fun topBarSortButtonOpensSheetAndUpdatesSectionHeaders() {
        val now = Instant.now()
        val masks = listOf(
            mask(
                id = "1",
                email = "alpha@fastmail.com",
                domain = "alpha.com",
                state = EmailState.ENABLED,
                createdAt = now.minusSeconds(60),
                lastMessageAt = null,
            ),
            mask(
                id = "2",
                email = "zebra@fastmail.com",
                domain = "zebra.com",
                state = EmailState.DISABLED,
                createdAt = now.minusSeconds(90 * 86_400L),
                lastMessageAt = now.minusSeconds(90 * 86_400L),
            ),
        )

        composeRule.setContent {
            var sort by remember { mutableStateOf(MaskSort.DEFAULT) }
            val uiState = remember(sort) {
                MaskedEmailListUiState(emails = masks, sort = sort)
            }
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = uiState,
                    queryActions = ListQueryActions(
                        onSortFieldSelect = { sort = sort.withField(it) },
                        onSortDirectionSelect = { sort = sort.copy(direction = it) },
                    ),
                )
            }
        }

        // Initially shows time section header "Today"
        composeRule.onNodeWithText(string(R.string.list_section_today)).assertIsDisplayed()

        // Open Sort sheet via top bar Sort button whose content description announces active sort
        val initialDesc = string(
            R.string.list_sort_action_description,
            string(R.string.list_sort_last_activity),
            string(R.string.list_sort_direction_newest),
        )
        composeRule.onNodeWithContentDescription(initialDesc).assertIsDisplayed().performClick()

        // Sheet opens with title
        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertIsDisplayed()

        // Selecting Site domain removes time section headers
        composeRule.onNodeWithText(string(R.string.list_sort_site_domain)).performClick()
        composeRule.onNodeWithText(string(R.string.list_section_today)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.list_section_earlier)).assertDoesNotExist()

        // Selecting Last message shows "Never used" section for masks without messages
        composeRule.onNodeWithText(string(R.string.list_sort_last_message)).performClick()
        composeRule.onNodeWithText(string(R.string.list_section_never_used)).assertIsDisplayed()
    }

    @Test
    fun enteringSelectionModeSlidesOutSortSheetBeforeUnmounting() {
        val masks = listOf(
            mask(id = "1", email = "alpha@fastmail.com", domain = "alpha.com"),
        )
        var selectionMode by mutableStateOf(false)

        composeRule.setContent {
            val uiState = remember(selectionMode) {
                MaskedEmailListUiState(
                    emails = masks,
                    isSelectionMode = selectionMode,
                    selectedIds = if (selectionMode) setOf("1") else emptySet(),
                )
            }
            FastMaskTheme {
                MaskedEmailListContent(uiState = uiState)
            }
        }

        val initialDesc = string(
            R.string.list_sort_action_description,
            string(R.string.list_sort_last_activity),
            string(R.string.list_sort_direction_newest),
        )
        composeRule.onNodeWithContentDescription(initialDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.list_sort_title)).assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { selectionMode = true }
            composeRule.mainClock.advanceTimeByFrame()

            // Sort sheet stays mounted while sliding out rather than hard-unmounting.
            composeRule.onNodeWithText(string(R.string.list_sort_title)).assertExists()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            composeRule.onNodeWithText(string(R.string.list_sort_title)).assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
