package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fastmask.R
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsQuickMaskNotificationsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsOffStatusForFreeUserAndTriggersCallbackOnTap() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsViewState(
                        isPro = false,
                        quickMaskNotificationsEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    callbacks = SettingsCallbacks(
                        onQuickMaskNotificationsClick = { clicks++ },
                    ),
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_quick_mask_notifications)
        val offSummary = composeRule.activity.getString(R.string.settings_quick_mask_notifications_off)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(offSummary).assertIsDisplayed()

        composeRule.onNodeWithText(title).performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsOnStatusWhenNotificationsAreEnabled() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsViewState(
                        isPro = false,
                        quickMaskNotificationsEnabled = true,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    callbacks = SettingsCallbacks(),
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_quick_mask_notifications)
        val onSummary = composeRule.activity.getString(R.string.settings_quick_mask_notifications_on)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(onSummary).assertIsDisplayed()
    }
}
