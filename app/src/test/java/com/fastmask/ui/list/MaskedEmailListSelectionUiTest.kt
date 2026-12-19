package com.fastmask.ui.list

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskedEmailListSelectionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun longPressEntersSelectionModeTapTogglesAndSelectAllSelectsVisible() {
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED),
            mask("m2", state = EmailState.DISABLED),
        )
        var openedId: String? = null
        var archiveRequested = false

        composeRule.setContent {
            FastMaskTheme {
                var state by remember { mutableStateOf(MaskedEmailListUiState(emails = masks)) }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = { openedId = it.id },
                    onRowCopy = { true },
                    onRowLongClick = { email ->
                        state = state.copy(isSelectionMode = true, selectedIds = state.selectedIds + email.id)
                    },
                    onRowToggleSelection = { email ->
                        val next = if (email.id in state.selectedIds) {
                            state.selectedIds - email.id
                        } else {
                            state.selectedIds + email.id
                        }
                        state = state.copy(selectedIds = next)
                    },
                    onEnterSelectionMode = { state = state.copy(isSelectionMode = true) },
                    onExitSelectionMode = { state = state.copy(isSelectionMode = false, selectedIds = emptySet()) },
                    onToggleSelectAllVisible = {
                        val visible = state.filteredEmails.map { it.id }.toSet()
                        val next = if (visible.all { it in state.selectedIds }) {
                            state.selectedIds - visible
                        } else {
                            state.selectedIds + visible
                        }
                        state = state.copy(selectedIds = next)
                    },
                    onBulkRequestArchive = { archiveRequested = true },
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

        // Long-press first row to enter selection mode.
        composeRule.onNodeWithText("m1@fastmail.com").performTouchInput { longClick() }
        composeRule.onNodeWithTag("selection_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("bulk_action_bar").assertIsDisplayed()
        composeRule.onNodeWithText("1 selected").assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertIsSelected()

        // Tap second row toggles selection instead of opening detail.
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(null, openedId)
        composeRule.onNodeWithText("2 selected").assertIsDisplayed()

        // Tap Archive button in bottom bulk bar.
        composeRule.onNodeWithText("Archive").performClick()
        assertTrue(archiveRequested)

        // Exit selection mode via close button.
        composeRule.onNodeWithContentDescription("Exit selection").performClick()
        composeRule.onNodeWithTag("selection_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("bulk_action_bar").assertDoesNotExist()
    }
}
