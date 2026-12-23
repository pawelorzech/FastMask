package com.fastmask.ui.widget

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class WidgetOptInSheetUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun sheetShowsNoticeAndConfirmInvokesCallback() {
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_widget_addresses_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_widget_addresses_description)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.widget_show_addresses_action))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, confirms)
        assertEquals(0, dismisses)
    }

    @Test
    fun cancelButtonDismissesWithoutConfirming() {
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.action_cancel))
            .assertIsDisplayed()
            .performClick()

        assertEquals(0, confirms)
        assertEquals(1, dismisses)
    }

    @Test
    fun saveErrorKeepsSheetOpenWithLocalizedErrorAndRetry() {
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    saveError = true,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.email_detail_error_save)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.error_retry))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, confirms)
        assertEquals(0, dismisses)
    }
}
