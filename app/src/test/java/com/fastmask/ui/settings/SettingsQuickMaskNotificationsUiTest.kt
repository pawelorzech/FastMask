package com.fastmask.ui.settings

import android.app.NotificationManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fastmask.R
import com.fastmask.quickmask.QuickMaskChannel
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.watch.WATCH_ACTIVITY_CHANNEL_ID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsQuickMaskNotificationsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsSingleNotificationsRowOffStatusForFreeUserAndTriggersCallbackOnTap() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.APP_OFF,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val section = composeRule.activity.getString(R.string.settings_notifications_section)
        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val offSummary = composeRule.activity.getString(R.string.settings_notifications_off)
        val checkInterval = composeRule.activity.getString(R.string.settings_watch_interval_title)

        composeRule.onNodeWithText(section).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText(title).assertCountEquals(1)
        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(offSummary).assertIsDisplayed()
        composeRule.onNodeWithText(checkInterval).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(title).performScrollTo().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsOnStatusWhenNotificationsAreEnabledWithNoWatchedMasks() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.ALL_ON,
                        watchedCount = 0,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val onSummary = composeRule.activity.getString(R.string.settings_notifications_on)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(onSummary).assertIsDisplayed()
    }

    @Test
    fun showsWatchedCountInNotificationsRowWhenMasksAreWatched() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.ALL_ON,
                        watchedCount = 3,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val watchedSummary = composeRule.activity.getString(R.string.settings_notifications_on_watched, 3)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(watchedSummary).assertIsDisplayed()
    }

    @Test
    fun showsPartialStatusWhenWatchedMaskChannelIsBlocked() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.QUICK_MASK_ONLY,
                        watchedCount = 2,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val partialSummary = composeRule.activity.getString(R.string.settings_notifications_quick_mask_only)

        composeRule.onAllNodesWithText(title).assertCountEquals(1)
        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(partialSummary).assertIsDisplayed()
        composeRule.onNodeWithText(title).performScrollTo().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsPartialStatusWhenQuickMaskChannelIsBlocked() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.WATCHED_ALERTS_ONLY,
                        watchedCount = 2,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val partialSummary = composeRule.activity.getString(
            R.string.settings_notifications_watched_only_count,
            2,
        )

        composeRule.onAllNodesWithText(title).assertCountEquals(1)
        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(partialSummary).assertIsDisplayed()
        composeRule.onNodeWithText(title).performScrollTo().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsChannelsOffStatusWhenBothChannelsAreBlocked() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        notificationStatus = SettingsNotificationStatus.CHANNELS_OFF,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.NotificationsClicked) clicks++
                    },
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_notifications_title)
        val channelsOffSummary = composeRule.activity.getString(R.string.settings_notifications_channels_off)

        composeRule.onAllNodesWithText(title).assertCountEquals(1)
        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(channelsOffSummary).assertIsDisplayed()
        composeRule.onNodeWithText(title).performScrollTo().performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun showsQuickAccessSectionWithAllEntryPointsAndTriggersPinCallbacks() {
        var tileClicks = 0
        var shortcutClicks = 0
        var widgetClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    pinningCapabilities = QuickAccessPinningCapabilities(
                        canRequestAddTile = true,
                        canPinShortcut = true,
                        canPinWidget = true,
                    ),
                    onAction = { action ->
                        when (action) {
                            is SettingsAction.AddQuickSettingsTile -> tileClicks++
                            is SettingsAction.PinShortcut -> shortcutClicks++
                            is SettingsAction.PinWidget -> widgetClicks++
                            else -> Unit
                        }
                    },
                )
            }
        }

        val section = composeRule.activity.getString(R.string.settings_quick_access_section)
        val tileTitle = composeRule.activity.getString(R.string.settings_quick_access_tile_title)
        val shortcutTitle = composeRule.activity.getString(R.string.settings_quick_access_shortcut_title)
        val widgetTitle = composeRule.activity.getString(R.string.settings_quick_access_widget_title)
        val shareTitle = composeRule.activity.getString(R.string.settings_quick_access_share_title)
        val notificationsTitle = composeRule.activity.getString(R.string.settings_notifications_title)

        composeRule.onNodeWithText(section).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(tileTitle).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(shortcutTitle).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(widgetTitle).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(shareTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(notificationsTitle).performScrollTo().assertIsDisplayed()

        assertEquals(1, tileClicks)
        assertEquals(1, shortcutClicks)
        assertEquals(1, widgetClicks)
    }

    @Test
    fun widgetAddressSwitchIsOffByDefaultAndReportsTheChoice() {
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
                        if (action is SettingsAction.ToggleWidgetShowAddresses) choices += action.show
                    },
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_widget_addresses_title)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed().assertIsOff().performClick()
        assertEquals(listOf(true), choices)
    }

    @Test
    fun showsManualInstructionsDialogsWhenTileOrShortcutPinningIsUnsupported() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    pinningCapabilities = QuickAccessPinningCapabilities(
                        canRequestAddTile = false,
                        canPinShortcut = false,
                        canPinWidget = false,
                    ),
                    onAction = {},
                )
            }
        }

        val tileTitle = composeRule.activity.getString(R.string.settings_quick_access_tile_title)
        val tileInstructions = composeRule.activity.getString(R.string.settings_quick_access_tile_manual_instructions)
        val shortcutTitle = composeRule.activity.getString(R.string.settings_quick_access_shortcut_title)
        val shortcutInstructions = composeRule.activity.getString(R.string.settings_quick_access_shortcut_manual_instructions)
        val widgetTitle = composeRule.activity.getString(R.string.settings_quick_access_widget_title)
        val widgetInstructions = composeRule.activity.getString(R.string.settings_quick_access_widget_manual_instructions)
        val ok = composeRule.activity.getString(R.string.action_ok)

        composeRule.onNodeWithText(tileTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(tileInstructions).assertIsDisplayed()
        composeRule.onNodeWithText(ok).performClick()

        composeRule.onNodeWithText(shortcutTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(shortcutInstructions).assertIsDisplayed()
        composeRule.onNodeWithText(ok).performClick()

        composeRule.onNodeWithText(widgetTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(widgetInstructions).assertIsDisplayed()
        composeRule.onNodeWithText(ok).performClick()
    }

    @Test
    fun showsUnifiedNotificationRationaleDialogAndInvokesConfirmAndDismiss() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        pendingNotificationRationale = NotificationRationaleAction.REQUEST_PERMISSION,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        when (action) {
                            SettingsAction.ConfirmNotificationRationale -> confirmed++
                            SettingsAction.DismissNotificationRationale -> dismissed++
                            else -> Unit
                        }
                    },
                )
            }
        }

        val rationaleTitle = composeRule.activity.getString(R.string.settings_notification_rationale_title)
        val rationaleMessage = composeRule.activity.getString(R.string.settings_notification_rationale_message)
        val confirm = composeRule.activity.getString(R.string.quick_mask_notification_rationale_confirm)
        val dismiss = composeRule.activity.getString(R.string.quick_mask_notification_rationale_dismiss)

        composeRule.onNodeWithText(rationaleTitle).assertIsDisplayed()
        composeRule.onNodeWithText(rationaleMessage).assertIsDisplayed()
        composeRule.onNodeWithText(confirm).performClick()
        composeRule.onNodeWithText(dismiss).performClick()

        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }

    @Test
    fun demoModeShowsQuickAccessNoteAndDisablesPinAndNotificationActions() {
        var tileClicks = 0
        var shortcutClicks = 0
        var widgetClicks = 0
        var notificationClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(isDemo = true),
                    snackbarHostState = remember { SnackbarHostState() },
                    pinningCapabilities = QuickAccessPinningCapabilities(
                        canRequestAddTile = true,
                        canPinShortcut = true,
                        canPinWidget = true,
                    ),
                    onAction = { action ->
                        when (action) {
                            is SettingsAction.AddQuickSettingsTile -> tileClicks++
                            is SettingsAction.PinShortcut -> shortcutClicks++
                            is SettingsAction.PinWidget -> widgetClicks++
                            is SettingsAction.NotificationsClicked -> notificationClicks++
                            else -> Unit
                        }
                    },
                )
            }
        }

        val demoNote = composeRule.activity.getString(R.string.settings_quick_access_demo_note)
        val tileTitle = composeRule.activity.getString(R.string.settings_quick_access_tile_title)
        val shortcutTitle = composeRule.activity.getString(R.string.settings_quick_access_shortcut_title)
        val widgetTitle = composeRule.activity.getString(R.string.settings_quick_access_widget_title)
        val notificationsTitle = composeRule.activity.getString(R.string.settings_notifications_title)

        composeRule.onNodeWithText(demoNote).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(tileTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(shortcutTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(widgetTitle).performScrollTo().performClick()
        composeRule.onNodeWithText(notificationsTitle).performScrollTo().performClick()

        assertEquals(0, tileClicks)
        assertEquals(0, shortcutClicks)
        assertEquals(0, widgetClicks)
        assertEquals(0, notificationClicks)
    }

    @Test
    fun openSettingsNotificationSettingsRegistersBothNotificationChannels() {
        val manager = composeRule.activity.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(QuickMaskChannel.id)
        manager.deleteNotificationChannel(WATCH_ACTIVITY_CHANNEL_ID)

        openSettingsNotificationSettings(composeRule.activity)

        assertNotNull(
            "Quick Mask channel must be registered before opening OS notification settings",
            manager.getNotificationChannel(QuickMaskChannel.id),
        )
        assertNotNull(
            "Watched mask channel must be registered before opening OS notification settings",
            manager.getNotificationChannel(WATCH_ACTIVITY_CHANNEL_ID),
        )
    }
}
