package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.ThemeMode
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
import com.fastmask.ui.theme.LocalDarkTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsThemeModeUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(themeModeSetting: FakeThemeModeSetting): SettingsViewModel =
        SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = FakeAccentSetting(),
            themeModeSetting = themeModeSetting,
            rowMetadataSetting = com.fastmask.testutil.FakeRowMetadataSetting(),
            appLockSetting = FakeAppLockSetting(enabled = false),
            proRepository = FakeProRepository(),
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
    fun themeRowOpensDialogPersistsSelectionAndUpdatesLabel() {
        val themeModeSetting = FakeThemeModeSetting(ThemeMode.SYSTEM)
        val viewModel = createViewModel(themeModeSetting)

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

        composeRule.onNodeWithText(string(R.string.settings_theme))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.theme_mode_dark))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(ThemeMode.DARK, themeModeSetting.state.value)
        assertEquals(listOf(ThemeMode.DARK), themeModeSetting.setCalls)
        composeRule.onNodeWithText(string(R.string.theme_mode_dark)).assertIsDisplayed()

        // Re-open dialog and verify Dark is selected, then switch to Light.
        composeRule.onNodeWithText(string(R.string.settings_theme)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText(string(R.string.theme_mode_dark)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
        ).assertIsSelected()
        composeRule.onNodeWithText(string(R.string.theme_mode_light))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(ThemeMode.LIGHT, themeModeSetting.state.value)
        assertEquals(listOf(ThemeMode.DARK, ThemeMode.LIGHT), themeModeSetting.setCalls)
        composeRule.onNodeWithText(string(R.string.theme_mode_light)).assertIsDisplayed()
    }

    @Test
    fun themeRowRemainsVisibleWhenMonetizationIsDisabled() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(themeMode = ThemeMode.DARK),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    monetizationEnabled = false,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_accent)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.settings_theme))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.theme_mode_dark)).assertIsDisplayed()
    }

    @Test
    fun fastMaskThemeProvidesLocalDarkTheme() {
        var observedDark: Boolean? = null
        var observedLight: Boolean? = null

        composeRule.setContent {
            FastMaskTheme(darkTheme = true) {
                observedDark = LocalDarkTheme.current
            }
            FastMaskTheme(darkTheme = false) {
                observedLight = LocalDarkTheme.current
            }
        }

        composeRule.waitForIdle()
        assertTrue(observedDark == true)
        assertFalse(observedLight != false)
    }
}
