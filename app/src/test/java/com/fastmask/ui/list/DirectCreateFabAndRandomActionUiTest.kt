package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class DirectCreateFabAndRandomActionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun tappingNewMaskFabNavigatesDirectlyInOneTap() {
        var createTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(emails = listOf(mask("m-1"))),
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    highlightEmail = null,
                    onSearchQueryChange = {},
                    onFilterSelect = {},
                    onRowOpen = {},
                    onRowCopy = { true },
                    onReauthenticate = {},
                    onRefresh = {},
                    onNavigateToCreate = { createTaps++ },
                    onRandomMask = {},
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        val fabLabel = string(R.string.email_list_create_fab)
        composeRule.onNodeWithContentDescription(fabLabel)
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, createTaps)
    }

    @Test
    fun extendedCreateFabAccessibleNameMatchesVisibleLabel() {
        composeRule.setContent {
            FastMaskTheme {
                CreateFab(
                    extended = true,
                    onNewMask = {},
                )
            }
        }

        val names = composeRule.onAllNodes(hasClickAction()).fetchSemanticsNodes().flatMap { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }
        assertTrue(
            "accessible names $names must include the visible label",
            string(R.string.email_list_create_fab) in names,
        )
    }

    @Test
    fun randomMaskHeaderActionTriggersInOneTapAndDisablesWhileCreating() {
        var randomTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = listOf(mask("m-1")),
                        isCreatingRandom = false,
                    ),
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
                    onRandomMask = { randomTaps++ },
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        composeRule.onNodeWithTag("random_mask_action")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()

        assertEquals(1, randomTaps)
    }

    @Test
    fun randomMaskHeaderActionIsDisabledWhileCreatingRandom() {
        var randomTaps = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = listOf(mask("m-1")),
                        isCreatingRandom = true,
                    ),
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
                    onRandomMask = { randomTaps++ },
                    onNavigateToSettings = {},
                    onTutorialBounds = { _, _ -> },
                    demoBanner = {},
                )
            }
        }

        composeRule.onNodeWithTag("random_mask_action")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()

        assertEquals(0, randomTaps)
    }
}
