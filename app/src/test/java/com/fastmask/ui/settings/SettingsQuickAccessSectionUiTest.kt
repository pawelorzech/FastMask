package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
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
class SettingsQuickAccessSectionUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun manualFallbackPinningRowOpensDialogOnlyAfterSheetFinishesHiding() {
        val openedDialogs = mutableListOf<SettingsDialog>()
        var activeDialog by mutableStateOf<SettingsDialog?>(null)

        composeRule.setContent {
            FastMaskTheme {
                SettingsQuickAccessSection(
                    isDemo = false,
                    pinningCapabilities = QuickAccessPinningCapabilities(
                        canRequestAddTile = false,
                        canPinShortcut = false,
                        canPinWidget = false,
                    ),
                    appLockEnabled = false,
                    widgetShowAddresses = false,
                    onAction = {},
                    onOpenDialog = { dialog ->
                        openedDialogs += dialog
                        activeDialog = dialog
                    },
                )
                SettingsDialogHost(
                    activeDialog = activeDialog,
                    state = SettingsUiState(),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { activeDialog = null },
                    onAction = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Open the pinning bottom sheet.
        composeRule.onNodeWithText(string(R.string.settings_quick_access_pin_title)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_title)).assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            // Tap a manual-fallback pinning row and immediately tap again to verify double-tap guard.
            composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_title)).performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_title)).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide: sheet is still mounted and the manual instruction dialog has NOT opened yet.
            composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_title)).assertExists()
            composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_manual_instructions)).assertDoesNotExist()
            assertEquals(emptyList<SettingsDialog>(), openedDialogs)

            // Let the hide animation finish.
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            // Sheet is gone and the manual dialog opened exactly once.
            composeRule.onNodeWithText(string(R.string.settings_quick_access_widget_title)).assertDoesNotExist()
            composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_manual_instructions)).assertIsDisplayed()
            assertEquals(listOf(SettingsDialog.TILE_MANUAL), openedDialogs)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun widgetManualFallbackRowOpensDialogAfterSheetHides() {
        val openedDialogs = mutableListOf<SettingsDialog>()

        composeRule.setContent {
            FastMaskTheme {
                SettingsQuickAccessSection(
                    isDemo = false,
                    pinningCapabilities = QuickAccessPinningCapabilities(
                        canRequestAddTile = false,
                        canPinShortcut = false,
                        canPinWidget = false,
                    ),
                    appLockEnabled = false,
                    widgetShowAddresses = false,
                    onAction = {},
                    onOpenDialog = { openedDialogs += it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_quick_access_pin_title)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.settings_quick_access_widget_title)).assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithText(string(R.string.settings_quick_access_widget_title)).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            assertEquals(emptyList<SettingsDialog>(), openedDialogs)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            assertEquals(listOf(SettingsDialog.WIDGET_MANUAL), openedDialogs)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun defaultPrefixRowOpensDialogWithPreviewAndDispatchesSaveAndClear() {
        val actions = mutableListOf<SettingsAction>()
        var activeDialog by mutableStateOf<SettingsDialog?>(null)
        var currentPrefix by mutableStateOf("mysite_")

        composeRule.setContent {
            FastMaskTheme {
                SettingsQuickAccessSection(
                    isDemo = false,
                    defaultPrefix = currentPrefix,
                    pinningCapabilities = QuickAccessPinningCapabilities(),
                    appLockEnabled = false,
                    widgetShowAddresses = false,
                    onAction = { actions += it },
                    onOpenDialog = { activeDialog = it },
                )
                SettingsDialogHost(
                    activeDialog = activeDialog,
                    state = SettingsUiState(defaultPrefix = currentPrefix),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { activeDialog = null },
                    onAction = { action ->
                        actions += action
                        if (action is SettingsAction.SetDefaultPrefix) {
                            currentPrefix = action.prefix
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_default_prefix_title)).assertIsDisplayed()
        composeRule.onNodeWithText("mysite_").assertIsDisplayed()

        // Open dialog and verify preview + sanitized input + save.
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_title)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("mysite_.xyzw@fastmail.com").assertIsDisplayed()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performTextReplacement("Shop-2026!")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("shop2026.xyzw@fastmail.com").assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.settings_default_prefix_save)).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(SettingsAction.SetDefaultPrefix("shop2026")), actions)
        assertEquals("shop2026", currentPrefix)

        // Reopen dialog and clear saved prefix.
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_title)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            listOf(
                SettingsAction.SetDefaultPrefix("shop2026"),
                SettingsAction.SetDefaultPrefix(""),
            ),
            actions,
        )
        assertEquals("", currentPrefix)
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_empty)).assertIsDisplayed()
    }
}
