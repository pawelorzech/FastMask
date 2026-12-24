package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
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

    private fun createViewModel(swipeSetting: FakeSwipeActionSetting): SettingsViewModel =
        SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = FakeAccentSetting(),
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
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = com.fastmask.testutil.FakeSettingsBackupRepository(),
        )

    @Test
    fun settingsDisplaysSwipeRowsAndPersistsPickerSelectionsImmediately() {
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

        // Defaults are displayed.
        composeRule.onNodeWithText(string(R.string.settings_swipe_actions_section))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_swipe_right))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.swipe_action_toggle_state))
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_swipe_left))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.swipe_action_archive))
            .assertIsDisplayed()

        // Remap Swipe right -> Pin / Unpin.
        composeRule.onNodeWithText(string(R.string.settings_swipe_right)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.swipe_action_pin_unpin))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SwipeAction.PIN_UNPIN, swipeSetting.startToEndState.value)
        assertEquals(listOf(SwipeAction.PIN_UNPIN), swipeSetting.setStartToEndCalls)
        composeRule.onNodeWithText(string(R.string.swipe_action_pin_unpin)).assertIsDisplayed()

        // Remap Swipe left -> Off.
        composeRule.onNodeWithText(string(R.string.settings_swipe_left)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.swipe_action_none))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SwipeAction.NONE, swipeSetting.endToStartState.value)
        assertEquals(listOf(SwipeAction.NONE), swipeSetting.setEndToStartCalls)
        composeRule.onNodeWithText(string(R.string.swipe_action_none)).assertIsDisplayed()
    }
}
