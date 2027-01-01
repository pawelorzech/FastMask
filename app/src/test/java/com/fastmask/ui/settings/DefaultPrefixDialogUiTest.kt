package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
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
class DefaultPrefixDialogUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun previewUsesSentenceCaseLabelAndMergesDescendantsForTalkBack() {
        composeRule.setContent {
            FastMaskTheme {
                DefaultPrefixDialog(
                    currentPrefix = "",
                    onSave = {},
                    onDismiss = {},
                )
            }
        }

        val previewLabel = string(R.string.create_email_preview_label)
        val expectedAddress =
            string(R.string.create_email_preview_random) + string(R.string.create_email_preview_suffix)

        composeRule.onNodeWithText(previewLabel.uppercase()).assertDoesNotExist()
        val previewNode = composeRule.onNodeWithText(previewLabel)
            .assertIsDisplayed()
            .fetchSemanticsNode()

        val mergedTexts = previewNode.config[SemanticsProperties.Text].map { it.text }
        assertEquals(listOf(previewLabel, expectedAddress), mergedTexts)
    }

    @Test
    fun unsavedDraftKeepsFooterClearDisabledAndInlineClearResetsInPlace() {
        val savedValues = mutableListOf<String>()
        var dismissCount = 0

        composeRule.setContent {
            FastMaskTheme {
                DefaultPrefixDialog(
                    currentPrefix = "",
                    onSave = { savedValues += it },
                    onDismiss = { dismissCount++ },
                )
            }
        }

        val clearButton = composeRule.onNodeWithText(string(R.string.settings_default_prefix_clear))
        clearButton.assertIsDisplayed().assertIsNotEnabled()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performTextInput("shop")
        composeRule.waitForIdle()

        composeRule.onNodeWithText("shop" + string(R.string.create_email_preview_suffix))
            .assertIsDisplayed()
        clearButton.assertIsNotEnabled()

        composeRule.onNodeWithContentDescription(string(R.string.settings_default_prefix_clear_cd))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        val emptyPreview =
            string(R.string.create_email_preview_random) + string(R.string.create_email_preview_suffix)
        composeRule.onNodeWithText(emptyPreview).assertIsDisplayed()
        assertTrue(savedValues.isEmpty())
        assertEquals(0, dismissCount)
    }

    @Test
    fun savedPrefixEnablesFooterClearAndSavesEmptyWhenClicked() {
        val savedValues = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                DefaultPrefixDialog(
                    currentPrefix = "mysite_",
                    onSave = { savedValues += it },
                    onDismiss = {},
                )
            }
        }

        val clearButton = composeRule.onNodeWithText(string(R.string.settings_default_prefix_clear))
        clearButton.assertIsDisplayed().assertIsEnabled()

        // Even after clearing the draft inline, footer Clear remains enabled because a saved prefix exists.
        composeRule.onNodeWithContentDescription(string(R.string.settings_default_prefix_clear_cd))
            .performClick()
        composeRule.waitForIdle()
        clearButton.assertIsEnabled()

        clearButton.performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(""), savedValues)
    }
}
