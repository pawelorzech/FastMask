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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsMoreAppsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun settingsHidesInlineMoreAppsAndOpensDialogFromAbout() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsViewState(versionName = "1.18.3"),
                    snackbarHostState = remember { SnackbarHostState() },
                    callbacks = SettingsCallbacks(),
                )
            }
        }

        // Promotional apps must not render inline on Settings.
        composeRule.onNodeWithText("Nib").assertDoesNotExist()
        composeRule.onNodeWithText("BibleMe").assertDoesNotExist()
        composeRule.onNodeWithText("Seam").assertDoesNotExist()

        val moreAppsTitle = composeRule.activity.getString(R.string.more_apps_title)
        val expectedSummary = composeRule.activity.getString(R.string.more_apps_summary, 13)
        val footer = composeRule.activity.getString(R.string.settings_footer, "1.18.3")

        composeRule.onNodeWithText(moreAppsTitle).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(expectedSummary).assertIsDisplayed()
        composeRule.onNodeWithText(footer).performScrollTo().assertIsDisplayed()

        // Tapping the single About entry opens the full 13-app dialog.
        composeRule.onNodeWithText(moreAppsTitle).performScrollTo().performClick()

        composeRule.onNodeWithText("Nib").assertIsDisplayed()
        composeRule.onNodeWithText("Seam").performScrollTo().assertIsDisplayed()

        // Closing dismisses the dialog.
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.action_close)).performClick()
        composeRule.onNodeWithText("Nib").assertDoesNotExist()
    }

    @Test
    fun moreAppsDialogInvokesOnOpenAppAndDismissesOnClose() {
        val apps = MoreApps.otherThan("com.fastmask")
        val clicked = mutableListOf<MoreApp>()
        var dismissed = 0

        composeRule.setContent {
            FastMaskTheme {
                MoreAppsDialog(
                    apps = apps,
                    onOpenApp = { clicked.add(it) },
                    onDismiss = { dismissed++ },
                )
            }
        }

        assertEquals(13, apps.size)
        composeRule.onNodeWithText(apps.first().name).assertIsDisplayed().performClick()
        composeRule
            .onNodeWithText(apps.last().name)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(apps.first(), apps.last()), clicked)

        composeRule.onNodeWithText(composeRule.activity.getString(R.string.action_close)).performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun tappingAppWithoutStoreOrBrowserShowsFallbackSnackbar() {
        Shadows.shadowOf(composeRule.activity.application).checkActivities(true)
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsViewState(versionName = "1.18.3"),
                    snackbarHostState = remember { SnackbarHostState() },
                    callbacks = SettingsCallbacks(),
                )
            }
        }

        val moreAppsTitle = composeRule.activity.getString(R.string.more_apps_title)
        composeRule.onNodeWithText(moreAppsTitle).performScrollTo().performClick()
        composeRule.onNodeWithText("Nib").performClick()

        val fallback = composeRule.activity.getString(R.string.error_no_app_for_link)
        composeRule.onNodeWithText(fallback).assertIsDisplayed()
    }
}
