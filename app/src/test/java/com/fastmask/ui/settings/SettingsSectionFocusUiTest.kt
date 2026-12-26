package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import com.fastmask.R
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.theme.LocalReducedMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsSectionFocusUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun focusQuickAccessScrollsQuickAccessSectionIntoView() {
        composeRule.setContent {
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
        val quickAccessHeader = composeRule.activity.getString(R.string.settings_quick_access_section)
        val tileTitle = composeRule.activity.getString(R.string.settings_quick_access_tile_title)
        composeRule.onNodeWithText(quickAccessHeader).assertIsDisplayed()
        composeRule.onNodeWithText(tileTitle).assertIsDisplayed()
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
