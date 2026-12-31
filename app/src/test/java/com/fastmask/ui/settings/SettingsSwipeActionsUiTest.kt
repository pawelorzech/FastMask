package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.testutil.FakeAccentSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeCrashReportingSetting
import com.fastmask.testutil.FakeLanguageSetting
import com.fastmask.testutil.FakeMaskExporter
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeMonetizationAnalytics
import com.fastmask.testutil.FakeNotificationPromptSetting
import com.fastmask.testutil.FakeNotificationStatusProvider
import com.fastmask.testutil.FakeProRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeThemeModeSetting
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.ui.theme.FastMaskTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsSwipeActionsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(
        swipeSetting: FakeSwipeActionSetting = FakeSwipeActionSetting(),
        confirmDisableSetting: com.fastmask.testutil.FakeConfirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
    ): SettingsViewModel =
        SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = FakeAccentSetting(),
            themeModeSetting = FakeThemeModeSetting(),
            appLockSetting = FakeAppLockSetting(enabled = false),
            proRepository = FakeProRepository(),
            maskedEmailRepository = FakeMaskedEmailRepository(),
            maskExporter = FakeMaskExporter { File(temp.root, "exports") },
            analytics = FakeMonetizationAnalytics(),
            crashReportingSetting = FakeCrashReportingSetting(initial = true),
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
            widgetSetting = FakeWidgetSetting(),
            swipeActionSetting = swipeSetting,
            confirmDisableSetting = confirmDisableSetting,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = com.fastmask.testutil.FakeSettingsBackupRepository(),
        )

    @Test
    fun settingsDisplaysRowActionsInBottomSheetAndPersistsPickerSelectionsImmediately() {
        val swipeSetting = FakeSwipeActionSetting()
        val viewModel = createViewModel(swipeSetting)

        composeRule.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Collapsed state: single Row actions entry under Appearance, no standalone rows on main scroll.
        val defaultSummary = listOf(
            string(R.string.row_action_open_details),
            string(R.string.swipe_action_toggle_state),
            string(R.string.swipe_action_archive),
        ).joinToString(" · ")
        composeRule.onNodeWithText(string(R.string.settings_row_actions_section))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(defaultSummary).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_tap_mask)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.settings_swipe_right)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.settings_swipe_left)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.settings_confirm_disable)).assertDoesNotExist()

        // Open RowActionsBottomSheet.
        composeRule.onNodeWithText(string(R.string.settings_row_actions_section)).performClick()
        composeRule.waitForIdle()

        // Defaults are displayed inside RowActionsBottomSheet.
        composeRule.onNodeWithText(string(R.string.settings_tap_mask)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.row_action_open_details)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_swipe_right)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.swipe_action_toggle_state)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_swipe_left)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.swipe_action_archive)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_confirm_disable)).assertIsDisplayed()

        // Opt in Tap a mask -> Copy address.
        composeRule.onNodeWithText(string(R.string.settings_tap_mask)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.row_action_copy_address))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(RowTapAction.COPY_EMAIL, swipeSetting.rowTapActionState.value)
        assertEquals(listOf(RowTapAction.COPY_EMAIL), swipeSetting.setRowTapActionCalls)
        composeRule.onNodeWithText(string(R.string.row_action_copy_address)).assertIsDisplayed()

        // Remap Swipe right -> Copy address.
        composeRule.onNodeWithText(string(R.string.settings_swipe_right)).performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(string(R.string.row_action_copy_address))[1]
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SwipeAction.COPY, swipeSetting.startToEndState.value)
        assertEquals(listOf(SwipeAction.COPY), swipeSetting.setStartToEndCalls)
        composeRule.onAllNodesWithText(string(R.string.row_action_copy_address)).assertCountEquals(2)

        // Remap Swipe left -> Off.
        composeRule.onNodeWithText(string(R.string.settings_swipe_left)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.swipe_action_none))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SwipeAction.NONE, swipeSetting.endToStartState.value)
        assertEquals(listOf(SwipeAction.NONE), swipeSetting.setEndToStartCalls)
        composeRule.onNodeWithText(string(R.string.swipe_action_none)).assertIsDisplayed()
    }

    @Test
    fun confirmBeforeDisableToggleInsideRowActionsSheetPersistsWithoutProGate() {
        val confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = false)
        val viewModel = createViewModel(confirmDisableSetting = confirmDisableSetting)

        composeRule.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_row_actions_section))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_confirm_disable))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(true, confirmDisableSetting.state.value)
        assertEquals(listOf(true), confirmDisableSetting.setCalls)

        // Sheet remains open after toggling.
        composeRule.onNodeWithText(string(R.string.settings_confirm_disable))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(false, confirmDisableSetting.state.value)
        assertEquals(listOf(true, false), confirmDisableSetting.setCalls)
    }

    @Test
    fun rowActionsBottomSheetMirrorsSwipeDirectionsInRtl() {
        val swipeSetting = FakeSwipeActionSetting()
        val viewModel = createViewModel(swipeSetting)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SettingsScreen(
                        onNavigateBack = {},
                        onLogout = {},
                        onSignInFromDemo = {},
                        onNavigateToPro = {},
                        viewModel = viewModel,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_row_actions_section))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        // In RTL, start-to-end is Swipe left.
        composeRule.onNodeWithText(string(R.string.settings_swipe_left)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.swipe_action_none)).performClick()
        composeRule.waitForIdle()

        assertEquals(SwipeAction.NONE, swipeSetting.startToEndState.value)
        assertEquals(listOf(SwipeAction.NONE), swipeSetting.setStartToEndCalls)
    }

    @Test
    fun rowActionsBottomSheetSurvivesConfigurationChange() {
        val viewModel = createViewModel()
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.settings_row_actions_section))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.settings_tap_mask)).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.settings_tap_mask)).assertIsDisplayed()
    }
}
