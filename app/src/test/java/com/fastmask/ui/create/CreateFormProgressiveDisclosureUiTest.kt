package com.fastmask.ui.create

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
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
class CreateFormProgressiveDisclosureUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun domainFirstWithInitialFocusAndAdvancedOptionsCollapsedByDefault() {
        var created = false

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = { created = true },
                    onReauthenticate = {},
                )
            }
        }

        val domainNode = composeRule.onNodeWithContentDescription(string(R.string.create_email_domain_label))
        val noteNode = composeRule.onNodeWithContentDescription(string(R.string.create_email_description_label))
        val moreOptionsNode = composeRule.onNodeWithTag("more_options_toggle")
        val createNode = composeRule.onNodeWithText(string(R.string.create_email_button))

        domainNode.assertIsDisplayed().assertIsFocused()
        noteNode.assertIsDisplayed()
        moreOptionsNode.assertIsDisplayed()
        createNode.assertIsDisplayed().assertIsEnabled()

        // Domain appears above Note, Note above More options, More options above Create.
        val domainTop = domainNode.fetchSemanticsNode().boundsInRoot.top
        val noteTop = noteNode.fetchSemanticsNode().boundsInRoot.top
        val moreTop = moreOptionsNode.fetchSemanticsNode().boundsInRoot.top
        val createTop = createNode.fetchSemanticsNode().boundsInRoot.top
        assertTrue("Domain ($domainTop) must appear above Note ($noteTop)", domainTop < noteTop)
        assertTrue("Note ($noteTop) must appear above More options ($moreTop)", noteTop < moreTop)
        assertTrue("More options ($moreTop) must appear above Create ($createTop)", moreTop < createTop)

        // Advanced options are collapsed by default.
        composeRule.onNodeWithText(string(R.string.create_email_preview_label)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_url_label)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.create_email_initial_state)).assertDoesNotExist()

        // Tapping More options reveals Preview, Prefix, URL, and Initial state.
        moreOptionsNode.performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.create_email_preview_label)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_url_label)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.create_email_initial_state)).performScrollTo().assertIsDisplayed()

        // Create still works.
        createNode.performScrollTo().performClick()
        assertTrue(created)
    }

    @Test
    fun prefixValidationErrorAutoExpandsMoreOptionsAndDisablesCreate() {
        var state by mutableStateOf(CreateMaskedEmailUiState())

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = state,
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                )
            }
        }

        // Initially collapsed.
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label)).assertDoesNotExist()

        // Introducing a prefix validation error auto-expands More options and disables Create.
        state = state.copy(
            emailPrefix = "bad!",
            prefixErrorRes = R.string.create_email_error_prefix_chars,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.create_email_error_prefix_chars))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.create_email_button))
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun defaultInitialStateIsEnabledWhenMoreOptionsStaysCollapsed() {
        val initialState = CreateMaskedEmailUiState()
        assertEquals(EmailState.ENABLED, initialState.initialState)
    }

    @Test
    fun expandCustomOpensWithPreviewAndPrefixExpandedAndFocused() {
        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                    expandCustom = true,
                )
            }
        }

        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.create_email_preview_label))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsFocused()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_url_label))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.create_email_initial_state))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun expandCustomChangingToTrueOnAlreadyComposedFormExpandsAndFocusesPrefix() {
        var expandCustom by mutableStateOf(false)
        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(
                        forDomain = "https://draft.example",
                        description = "My draft",
                    ),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                    expandCustom = expandCustom,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .assertDoesNotExist()

        composeRule.runOnIdle {
            expandCustom = true
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsFocused()
    }

    @Test
    fun repeatedExpandCustomRequestAfterManualCollapseReExpandsAndFocusesPrefix() {
        var expandRequestId by mutableIntStateOf(1)
        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(
                        forDomain = "https://draft.example",
                        description = "My draft",
                    ),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                    expandCustom = true,
                    expandCustomRequestId = expandRequestId,
                )
            }
        }

        composeRule.waitForIdle()
        val prefixLabel = string(R.string.create_email_prefix_label)
        composeRule.onNodeWithContentDescription(prefixLabel)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsFocused()

        composeRule.onNodeWithTag("more_options_toggle")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(prefixLabel).assertDoesNotExist()

        composeRule.runOnIdle {
            expandRequestId = 2
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(prefixLabel)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsFocused()
    }

    @Test
    fun prefilledPrefixAutoExpandsMoreOptionsOnceAndStaysCollapsedAfterManualCollapse() {
        var state by mutableStateOf(CreateMaskedEmailUiState())

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = state,
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                )
            }
        }

        val prefixLabel = string(R.string.create_email_prefix_label)
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(prefixLabel).assertDoesNotExist()

        // Loading a persisted default prefix auto-expands More options and shows the prefilled value.
        composeRule.runOnIdle {
            state = state.copy(emailPrefix = "mysite_", prefilledPrefix = "mysite_")
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(prefixLabel)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("mysite_")
            .performScrollTo()
            .assertIsDisplayed()

        // Manually collapsing More options keeps it collapsed on subsequent state updates.
        composeRule.onNodeWithTag("more_options_toggle")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(prefixLabel).assertDoesNotExist()

        composeRule.runOnIdle {
            state = state.copy(forDomain = "example.com")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(prefixLabel).assertDoesNotExist()
    }
}
