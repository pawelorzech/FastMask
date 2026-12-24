package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.WatchInterval
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsDialogHostUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun watchIntervalPickerSelectsOptionAndDismissesInOrder() {
        val events = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.WATCH_INTERVAL,
                    state = SettingsUiState(watchInterval = WatchInterval.FIFTEEN_MINUTES),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { events.add("dismiss") },
                    onAction = { events.add("action:$it") },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_watch_interval_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(WatchInterval.FIFTEEN_MINUTES.labelRes))
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))

        composeRule.onNodeWithText(string(WatchInterval.ONE_HOUR.labelRes))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf(
                "action:${SettingsAction.SelectWatchInterval(WatchInterval.ONE_HOUR)}",
                "dismiss",
            ),
            events,
        )
    }

    @Test
    fun settingsInfoDialogDisplaysMessageAndDismissesOnOk() {
        var dismissCount = 0

        composeRule.setContent {
            FastMaskTheme {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.LOCK_UNAVAILABLE,
                    state = SettingsUiState(),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { dismissCount++ },
                    onAction = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_app_lock)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_app_lock_unavailable)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_ok))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }
}
