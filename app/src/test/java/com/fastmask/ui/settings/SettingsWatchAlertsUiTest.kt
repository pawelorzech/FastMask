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
class SettingsWatchAlertsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsQuickMaskOnlyCopyWhenWatchChannelMutedAndDispatchesNotificationsAction() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        notificationStatus = SettingsNotificationStatus.QUICK_MASK_ONLY,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val quickMaskOnly = composeRule.activity.getString(R.string.settings_notifications_quick_mask_only)

        composeRule.onNodeWithText(quickMaskOnly).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsOffCopyWhenNotificationsAreOffAndDispatchesAction() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        notificationStatus = SettingsNotificationStatus.APP_OFF,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val offCopy = composeRule.activity.getString(R.string.settings_notifications_off)
        composeRule.onNodeWithText(offCopy).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun demoModeShowsAccountRequiredCopyOnDisabledNotificationRowsAndIgnoresClicks() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(isDemo = true),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val demoCopy = composeRule.activity.getString(R.string.settings_watch_alerts_demo)
        val intervalTitle = composeRule.activity.getString(R.string.settings_watch_interval_title)
        val emptyHint = composeRule.activity.getString(R.string.settings_watch_empty_hint)

        composeRule.onNodeWithText(intervalTitle).assertDoesNotExist()
        composeRule.onNodeWithText(emptyHint).assertDoesNotExist()
        composeRule.onAllNodesWithText(demoCopy).assertCountEquals(1)
        composeRule.onAllNodesWithText(demoCopy)[0].performScrollTo().assertIsDisplayed().performClick()
        assertEquals(0, clicks)
    }

    @Test
    fun hidesWatchIntervalRowAndShowsWatchGuidanceAtDefaultZeroWatchedState() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        watchedCount = 0,
                        watchInterval = WatchInterval.DEFAULT,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val intervalTitle = composeRule.activity.getString(R.string.settings_watch_interval_title)
        val emptyHint = composeRule.activity.getString(R.string.settings_watch_empty_hint)

        composeRule.onNodeWithText(intervalTitle).assertDoesNotExist()
        composeRule.onNodeWithText(emptyHint).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun showsWatchIntervalRowAndHidesWatchGuidanceWhenMasksAreWatched() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        watchedCount = 1,
                        watchInterval = WatchInterval.DEFAULT,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val intervalTitle = composeRule.activity.getString(R.string.settings_watch_interval_title)
        val intervalLabel = composeRule.activity.getString(WatchInterval.DEFAULT.labelRes)
        val emptyHint = composeRule.activity.getString(R.string.settings_watch_empty_hint)

        composeRule.onNodeWithText(intervalTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(intervalLabel).assertIsDisplayed()
        composeRule.onNodeWithText(emptyHint).assertDoesNotExist()
    }

    @Test
    fun showsWatchIntervalRowWhenIntervalIsCustomEvenWithZeroWatchedMasks() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        watchedCount = 0,
                        watchInterval = WatchInterval.ONE_HOUR,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val intervalTitle = composeRule.activity.getString(R.string.settings_watch_interval_title)
        val intervalLabel = composeRule.activity.getString(WatchInterval.ONE_HOUR.labelRes)

        composeRule.onNodeWithText(intervalTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(intervalLabel).assertIsDisplayed()
    }
}
