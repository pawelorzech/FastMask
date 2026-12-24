package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsQuickMaskNotificationsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun showsOffStatusForFreeUserAndTriggersCallbackOnTap() {
        var clicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isPro = false,
                        quickMaskNotificationsEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.QuickMaskNotificationsClicked) clicks++
                    },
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
                    state = SettingsUiState(
                        isPro = false,
                        quickMaskNotificationsEnabled = true,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        val title = composeRule.activity.getString(R.string.settings_quick_mask_notifications)
        val onSummary = composeRule.activity.getString(R.string.settings_quick_mask_notifications_on)

        composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(onSummary).assertIsDisplayed()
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
        val notificationsTitle = composeRule.activity.getString(R.string.settings_quick_mask_notifications)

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
    fun showsUndoNotificationRationaleDialogAndInvokesConfirmAndDismiss() {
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

        val rationaleTitle = composeRule.activity.getString(R.string.quick_mask_notification_rationale_title)
        val rationaleMessage = composeRule.activity.getString(R.string.quick_mask_notification_rationale_message)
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
                            is SettingsAction.QuickMaskNotificationsClicked -> notificationClicks++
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
        val notificationsTitle = composeRule.activity.getString(R.string.settings_quick_mask_notifications)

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
    fun watchAlertsRowReflectsWatchAlertsEnabledAndDispatchesWatchAlertsClicked() {
        var watchClicks = 0
        var quickMaskClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        quickMaskNotificationsEnabled = true,
                        watchAlertsEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        when (action) {
                            is SettingsAction.WatchAlertsClicked -> watchClicks++
                            is SettingsAction.QuickMaskNotificationsClicked -> quickMaskClicks++
                            else -> Unit
                        }
                    },
                )
            }
        }

        val watchOffSummary = composeRule.activity.getString(R.string.settings_watch_alerts_off)
        composeRule.onNodeWithText(watchOffSummary).performScrollTo().assertIsDisplayed().performClick()

        assertEquals(1, watchClicks)
        assertEquals(0, quickMaskClicks)
    }

    @Test
    fun showsWatchNotificationRationaleCopyWhenSourceIsWatchAlerts() {
        var confirmed = 0
        var dismissed = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        pendingNotificationRationale = NotificationRationaleAction.REQUEST_PERMISSION,
                        pendingNotificationRationaleSource = NotificationRationaleSource.WATCH_ALERTS,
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

        val watchTitle = composeRule.activity.getString(R.string.watch_notification_rationale_title)
        val watchMessage = composeRule.activity.getString(R.string.watch_notification_rationale_message)
        val confirm = composeRule.activity.getString(R.string.quick_mask_notification_rationale_confirm)
        val dismiss = composeRule.activity.getString(R.string.quick_mask_notification_rationale_dismiss)

        composeRule.onNodeWithText(watchTitle).assertIsDisplayed()
        composeRule.onNodeWithText(watchMessage).assertIsDisplayed()
        composeRule.onNodeWithText(confirm).performClick()
        composeRule.onNodeWithText(dismiss).performClick()

        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
    }
}
