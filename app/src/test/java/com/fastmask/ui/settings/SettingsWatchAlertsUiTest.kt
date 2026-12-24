package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsWatchAlertsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsChannelMutedCopyWhileQuickMaskRemainsOnAndDispatchesWatchAlertsAction() {
        var watchClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        quickMaskNotificationsEnabled = true,
                        canPostWatchAlerts = false,
                        watchChannelMuted = true,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.WatchAlertsNotificationsClicked) watchClicks++
                    },
                )
            }
        }

        val quickMaskOn = composeRule.activity.getString(R.string.settings_quick_mask_notifications_on)
        val watchMuted = composeRule.activity.getString(R.string.settings_watch_alerts_channel_muted)

        composeRule.onNodeWithText(quickMaskOn).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(watchMuted).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, watchClicks)
    }

    @Test
    fun showsOffCopyWhenWatchAlertsNotificationsAreOffAndDispatchesAction() {
        var watchClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        quickMaskNotificationsEnabled = false,
                        canPostWatchAlerts = false,
                        watchChannelMuted = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.WatchAlertsNotificationsClicked) watchClicks++
                    },
                )
            }
        }

        val watchOff = composeRule.activity.getString(R.string.settings_watch_alerts_off)
        composeRule.onNodeWithText(watchOff).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, watchClicks)
    }

    @Test
    fun demoModeShowsAccountRequiredCopyOnDisabledWatchRowsAndIgnoresClicks() {
        var watchClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(isDemo = true),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.WatchAlertsNotificationsClicked) watchClicks++
                    },
                )
            }
        }

        val demoCopy = composeRule.activity.getString(R.string.settings_watch_alerts_demo)
        val intervalTitle = composeRule.activity.getString(R.string.settings_watch_interval_title)

        composeRule.onNodeWithText(intervalTitle).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText(demoCopy).assertCountEquals(2)
        composeRule.onAllNodesWithText(demoCopy)[0].performClick()
        assertEquals(0, watchClicks)
    }
}
