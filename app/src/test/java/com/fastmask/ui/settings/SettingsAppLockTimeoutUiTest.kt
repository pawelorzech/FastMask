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
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.ProStatus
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
import com.fastmask.testutil.FakeSettingsBackupRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeThemeModeSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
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
class SettingsAppLockTimeoutUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(
        appLockSetting: FakeAppLockSetting,
        proStatus: ProStatus = ProStatus.PRO,
    ): SettingsViewModel = SettingsViewModel(
        languageSetting = FakeLanguageSetting(null),
        sessionRepository = FakeSessionRepository(),
        accentSetting = FakeAccentSetting(),
        themeModeSetting = FakeThemeModeSetting(),
        rowMetadataSetting = com.fastmask.testutil.FakeRowMetadataSetting(),
        appLockSetting = appLockSetting,
        proRepository = FakeProRepository(proStatus),
        maskedEmailRepository = FakeMaskedEmailRepository(),
        maskExporter = FakeMaskExporter { File(temp.root, "exports") },
        analytics = FakeMonetizationAnalytics(),
        crashReportingSetting = FakeCrashReportingSetting(initial = true),
        notificationPromptSetting = FakeNotificationPromptSetting(),
        notificationStatusProvider = FakeNotificationStatusProvider(),
        widgetSetting = FakeWidgetSetting(),
        swipeActionSetting = FakeSwipeActionSetting(),
        confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
        watchSettings = FakeWatchSettings(),
        defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
        settingsBackupRepository = FakeSettingsBackupRepository(),
    )

    @Test
    fun timeoutRowHiddenWhenAppLockDisabled() {
        val viewModel = createViewModel(FakeAppLockSetting(enabled = false))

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

        composeRule.onNodeWithText(string(R.string.settings_app_lock))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_app_lock_timeout))
            .assertDoesNotExist()
    }

    @Test
    fun timeoutRowShownWhenAppLockEnabledAndPersistsSelection() {
        val appLockSetting = FakeAppLockSetting(enabled = true, timeout = AppLockTimeout.IMMEDIATE)
        val viewModel = createViewModel(appLockSetting)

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

        composeRule.onNodeWithText(string(R.string.settings_app_lock_timeout))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.app_lock_timeout_immediate))
            .assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.settings_app_lock_timeout)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.app_lock_timeout_5m))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(AppLockTimeout.FIVE_MINUTES, appLockSetting.timeout)
        assertEquals(listOf(AppLockTimeout.FIVE_MINUTES), appLockSetting.setTimeoutCalls)
        composeRule.onNodeWithText(string(R.string.app_lock_timeout_5m)).assertIsDisplayed()
    }

    @Test
    fun timeoutRowRemainsVisibleWhenProLapsedWhileAppLockIsArmed() {
        val appLockSetting = FakeAppLockSetting(enabled = true, timeout = AppLockTimeout.ONE_MINUTE)
        val viewModel = createViewModel(appLockSetting, proStatus = ProStatus.FREE)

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

        composeRule.onNodeWithText(string(R.string.settings_app_lock_timeout))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.app_lock_timeout_1m))
            .assertIsDisplayed()
    }
}
