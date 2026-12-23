package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
class SettingsWidgetToggleUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun widgetToggleIsDisabledWithAppLockNoticeWhenAppLockEnabled() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        appLockEnabled = true,
                        widgetShowAddresses = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.ToggleWidgetShowAddresses) {
                            choices += action.show
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_widget_addresses_title)
        val lockNote = string(R.string.settings_widget_addresses_app_lock)

        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        composeRule.onNodeWithText(lockNote).assertIsDisplayed()
        assertTrue(choices.isEmpty())
    }

    @Test
    fun widgetToggleIsDisabledWhileAppLockStateIsLoading() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        appLockEnabled = null,
                        widgetShowAddresses = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.ToggleWidgetShowAddresses) {
                            choices += action.show
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_widget_addresses_title)

        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertTrue(choices.isEmpty())
    }

    @Test
    fun widgetToggleIsEnabledAndInteractiveWhenAppLockIsOff() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        appLockEnabled = false,
                        widgetShowAddresses = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.ToggleWidgetShowAddresses) {
                            choices += action.show
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_widget_addresses_title)
        val description = string(R.string.settings_widget_addresses_description)

        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithText(description).assertIsDisplayed()
        assertEquals(listOf(true), choices)
    }
}
