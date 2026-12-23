package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.testutil.mask
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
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

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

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
}
