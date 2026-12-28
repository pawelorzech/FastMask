package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fastmask.R
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.theme.LocalReducedMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsSectionFocusUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun focusQuickAccessScrollsAndAutoOpensPinningSheetWithAllFiveOptions() {
        val actions = mutableListOf<SettingsAction>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                    focusSection = SettingsSectionFocus.QUICK_ACCESS,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_tile_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_custom_tile_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_shortcut_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_custom_shortcut_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_widget_title))
            .assertIsDisplayed()
        assertTrue(SettingsAction.QuickAccessPinningOpened in actions)
    }

    @Test
    fun dismissingAutoOpenedPinningSheetAndRotatingKeepsSheetClosed() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    focusSection = SettingsSectionFocus.QUICK_ACCESS,
                )
            }
        }

        composeRule.waitForIdle()
        val tileTitle = composeRule.activity.getString(R.string.settings_quick_access_tile_title)
        composeRule.onNodeWithText(tileTitle).assertIsDisplayed()

        // Dismiss the modal bottom sheet, then simulate a configuration change (rotation).
        composeRule.runOnUiThread {
            ShadowDialog.getLatestDialog()?.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(tileTitle).assertDoesNotExist()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(tileTitle).assertDoesNotExist()
    }

    @Test
    fun focusQuickAccessDoesNotAutoOpenPinningSheetInDemoMode() {
        val actions = mutableListOf<SettingsAction>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(isDemo = true, isSignedIn = false),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                    focusSection = SettingsSectionFocus.QUICK_ACCESS,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_demo_note))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_tile_title))
            .assertDoesNotExist()
        assertFalse(SettingsAction.QuickAccessPinningOpened in actions)
    }

    @Test
    fun settingsQuickAccessShareRowOpensShareGuidanceSheet() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    focusSection = null,
                )
            }
        }

        composeRule.waitForIdle()
        val shareRowTitle = composeRule.activity.getString(R.string.settings_quick_access_share_title)
        composeRule.onNodeWithText(shareRowTitle).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.share_guidance_title)).assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.share_guidance_browser_title))
            .assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.share_guidance_text_title))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("share_to_fastmask_done").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("share_to_fastmask_sheet").assertDoesNotExist()
    }

    @Test
    fun focusQuickAccessRespectsReducedMotionAndOpensPinningSheet() {
        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    SettingsContent(
                        state = SettingsUiState(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onAction = {},
                        focusSection = SettingsSectionFocus.QUICK_ACCESS,
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.settings_quick_access_tile_title))
            .assertIsDisplayed()
    }

    @Test
    fun focusWatchAlertsScrollsWatchAlertsSectionIntoView() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    focusSection = SettingsSectionFocus.WATCH_ALERTS,
                )
            }
        }

        composeRule.waitForIdle()
        val watchHeader = composeRule.activity.getString(R.string.settings_notifications_section)
        composeRule.onAllNodesWithText(watchHeader).onFirst().assertIsDisplayed()
    }

    @Test
    fun focusWatchAlertsJumpsImmediatelyUnderReducedMotion() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    SettingsContent(
                        state = SettingsUiState(),
                        snackbarHostState = remember { SnackbarHostState() },
                        onAction = {},
                        focusSection = SettingsSectionFocus.WATCH_ALERTS,
                    )
                }
            }
        }

        // First frame measures section offsets; second frame runs scrollState.scrollTo immediately
        // without needing multi-frame spring animation time.
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val watchHeader = composeRule.activity.getString(R.string.settings_notifications_section)
        composeRule.onAllNodesWithText(watchHeader).onFirst().assertIsDisplayed()
    }

    @Test
    fun navRoutesSettingsBuildsAndParsesOptionalSectionFocus() {
        assertEquals("settings", NavRoutes.settings())
        assertEquals("settings?section=quick_access", NavRoutes.settings(SettingsSectionFocus.QUICK_ACCESS))
        assertEquals(SettingsSectionFocus.QUICK_ACCESS, SettingsSectionFocus.fromRouteValue("quick_access"))
        assertEquals(SettingsSectionFocus.WATCH_ALERTS, SettingsSectionFocus.fromRouteValue("watch_alerts"))
        assertEquals(SettingsSectionFocus.APPEARANCE, SettingsSectionFocus.fromRouteValue("appearance"))
        assertNull(SettingsSectionFocus.fromRouteValue(""))
        assertNull(SettingsSectionFocus.fromRouteValue("unknown"))
    }
}
