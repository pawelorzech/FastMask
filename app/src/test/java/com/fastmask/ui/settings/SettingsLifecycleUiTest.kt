package com.fastmask.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fastmask.domain.crash.CrashReportingSetting
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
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
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsLifecycleUiTest {

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(effectContext = mainDispatcherRule.dispatcher),
    )

    @get:Rule(order = 2)
    val temp = TemporaryFolder()

    @Test
    fun settingsScreenReleasesWhileSubscribedCollectorsOnStopAndRestoresOnStart() {
        val accentSetting = TrackingAccentSetting(Accent.AMBER)
        val appLockSetting = TrackingAppLockSetting(enabled = false)
        val crashReportingSetting = TrackingCrashReportingSetting(initial = true)
        val viewModel = SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = accentSetting,
            themeModeSetting = FakeThemeModeSetting(),
            rowMetadataSetting = com.fastmask.testutil.FakeRowMetadataSetting(),
            appLockSetting = appLockSetting,
            proRepository = FakeProRepository(),
            maskedEmailRepository = FakeMaskedEmailRepository(),
            maskExporter = FakeMaskExporter { File(temp.root, "exports") },
            analytics = FakeMonetizationAnalytics(),
            crashReportingSetting = crashReportingSetting,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
            widgetSetting = FakeWidgetSetting(),
            swipeActionSetting = FakeSwipeActionSetting(),
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = com.fastmask.testutil.FakeSettingsBackupRepository(),
        )
        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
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
        }
        composeRule.waitForIdle()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(1, accentSetting.activeCollectors)
        assertEquals(1, appLockSetting.activeCollectors)
        assertEquals(1, crashReportingSetting.activeCollectors)

        // Stopping the lifecycle drops SettingsScreen's collectors; after the 5s WhileSubscribed
        // timeout, SettingsViewModel cancels all three upstream preference collectors.
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(5_001L)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(0, accentSetting.activeCollectors)
        assertEquals(0, appLockSetting.activeCollectors)
        assertEquals(0, crashReportingSetting.activeCollectors)

        // Starting the lifecycle again resubscribes SettingsScreen and restores all three upstream
        // collectors.
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(1, accentSetting.activeCollectors)
        assertEquals(1, appLockSetting.activeCollectors)
        assertEquals(1, crashReportingSetting.activeCollectors)
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }
        override val lifecycle: Lifecycle = registry
    }

    private class TrackingAccentSetting(initial: Accent) : AccentSetting {
        private val state = MutableStateFlow(initial)
        var activeCollectors = 0
            private set

        override val accent: Flow<Accent> = state
            .onStart { activeCollectors++ }
            .onCompletion { activeCollectors-- }

        override suspend fun setAccent(accent: Accent) {
            state.value = accent
        }
    }

    private class TrackingAppLockSetting(enabled: Boolean) : AppLockSetting {
        private val state = MutableStateFlow(enabled)
        private val timeoutState = MutableStateFlow(AppLockTimeout.DEFAULT)
        var activeCollectors = 0
            private set

        override val appLockEnabled: Flow<Boolean> = state
            .onStart { activeCollectors++ }
            .onCompletion { activeCollectors-- }

        override val appLockTimeout: Flow<AppLockTimeout> = timeoutState

        override suspend fun isAppLockEnabled(): Boolean = state.value

        override suspend fun lockAtLaunch(): Boolean = state.value

        override suspend fun setAppLockEnabled(enabled: Boolean) {
            state.value = enabled
        }

        override suspend fun setAppLockTimeout(timeout: AppLockTimeout) {
            timeoutState.value = timeout
        }
    }

    private class TrackingCrashReportingSetting(initial: Boolean) : CrashReportingSetting {
        private val state = MutableStateFlow(initial)
        var activeCollectors = 0
            private set

        override val enabled: Flow<Boolean> = state
            .onStart { activeCollectors++ }
            .onCompletion { activeCollectors-- }

        override suspend fun setEnabled(enabled: Boolean) {
            state.value = enabled
        }
    }
}
