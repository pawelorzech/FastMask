package com.fastmask.ui.errorlogs

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.diagnostics.LocalErrorEntry
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.model.ProStatus
import com.fastmask.testutil.FakeAccentSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeCrashReportingSetting
import com.fastmask.testutil.FakeLanguageSetting
import com.fastmask.testutil.FakeLocalErrorLogRepository
import com.fastmask.testutil.FakeMaskExporter
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeMonetizationAnalytics
import com.fastmask.testutil.FakeNotificationPromptSetting
import com.fastmask.testutil.FakeNotificationStatusProvider
import com.fastmask.testutil.FakeProRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSettingsBackupRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.ui.settings.SettingsScreen
import com.fastmask.ui.settings.SettingsViewModel
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ErrorLogsScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun sampleEntries(): List<LocalErrorEntry> {
        val now = System.currentTimeMillis()
        return listOf(
            LocalErrorEntry(
                id = "err-1",
                timestampEpochMs = now - 60_000L,
                subsystem = LocalErrorSubsystem.SYNC,
                source = "JMAP Sync",
                category = "Server unavailable",
                httpStatus = 503,
                exceptionClass = "ServerErrorException",
                message = "Fastmail service temporarily unavailable while fetching masked emails.",
            ),
            LocalErrorEntry(
                id = "err-2",
                timestampEpochMs = now - 3_600_000L,
                subsystem = LocalErrorSubsystem.WATCH,
                source = "Watch Sync",
                category = "Rate limited",
                httpStatus = 429,
                exceptionClass = "RateLimitedException",
                message = "Rate limited by Fastmail API; retrying after backoff.",
                isWarning = true,
            ),
            LocalErrorEntry(
                id = "err-3",
                timestampEpochMs = now - 90_000_000L,
                subsystem = LocalErrorSubsystem.QUICK_MASK,
                source = "Quick Mask",
                category = "Timeout",
                httpStatus = null,
                exceptionClass = "SocketTimeoutException",
                message = "Timed out while creating a Quick Mask.",
            ),
        )
    }

    @Test
    fun filtersExpandsCopiesSendsAndClearsEntries() {
        val repo = FakeLocalErrorLogRepository(
            initialEnabled = true,
            initialEntries = sampleEntries(),
        )
        val viewModel = ErrorLogsViewModel(repo)
        viewModel.toggleExpanded("err-1")

        composeRule.setContent {
            FastMaskTheme {
                ErrorLogsScreen(
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Capture screenshot of the populated, expanded Error Logs screen for visual review.
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val screenshotFile = File("/tmp/error_logs_screen.png")
        FileOutputStream(screenshotFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }

        // All three entries are visible initially, with err-1 expanded.
        composeRule.onNodeWithText("Sync · Server unavailable (HTTP 503)").assertIsDisplayed()
        composeRule.onNodeWithText("Watch · Rate limited (HTTP 429)").assertIsDisplayed()
        composeRule.onNodeWithText("Quick Mask · Timeout").assertIsDisplayed()
        composeRule.onNodeWithText("Source: JMAP Sync", substring = true).assertIsDisplayed()

        // Filter by Watch shows only Watch entry.
        composeRule.onNodeWithText(string(R.string.error_logs_filter_watch)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Watch · Rate limited (HTTP 429)").assertIsDisplayed()
        composeRule.onNodeWithText("Sync · Server unavailable (HTTP 503)").assertDoesNotExist()

        // Back to All, copy diagnostics to clipboard.
        composeRule.onNodeWithText(string(R.string.error_logs_filter_all)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.error_logs_copy)).performClick()
        composeRule.waitForIdle()

        val clipboard = composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copied.contains("FastMask diagnostic log"))
        assertTrue(copied.contains("ServerErrorException (503)"))

        // Tap Send to support and verify mailto intent is launched (or copied if no handler).
        composeRule.onNodeWithText(string(R.string.error_logs_send_support)).performClick()
        composeRule.waitForIdle()
        val startedIntent = shadowOf(composeRule.activity).nextStartedActivity
        if (startedIntent != null) {
            assertEquals(Intent.ACTION_SENDTO, startedIntent.action)
            assertNotNull(startedIntent.data)
            assertTrue(startedIntent.data.toString().startsWith("mailto:"))
        }

        // Tap Clear and verify repository is cleared and empty state is displayed.
        composeRule.onNodeWithText(string(R.string.error_logs_clear)).performClick()
        composeRule.waitForIdle()
        assertEquals(1, repo.clearCalls)
        composeRule.onNodeWithText(string(R.string.error_logs_empty_title)).assertIsDisplayed()
    }

    @Test
    fun privacySectionShowsLocalErrorLogRowsForFreeUsersAndNavigates() {
        val localErrorRepo = FakeLocalErrorLogRepository(initialEnabled = false)
        var navigatedToErrorLogs = false
        val settingsViewModel = SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = FakeAccentSetting(),
            appLockSetting = FakeAppLockSetting(enabled = false),
            proRepository = FakeProRepository(ProStatus.FREE),
            maskedEmailRepository = FakeMaskedEmailRepository(),
            maskExporter = FakeMaskExporter { File(temp.root, "exports") },
            analytics = FakeMonetizationAnalytics(),
            crashReportingSetting = FakeCrashReportingSetting(initial = false),
            localErrorLogSetting = localErrorRepo,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
            widgetSetting = FakeWidgetSetting(),
            swipeActionSetting = FakeSwipeActionSetting(),
            watchSettings = FakeWatchSettings(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = FakeSettingsBackupRepository(),
        )

        composeRule.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    onNavigateToErrorLogs = { navigatedToErrorLogs = true },
                    viewModel = settingsViewModel,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_local_error_logs))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_view_error_logs))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertTrue(navigatedToErrorLogs)
    }

    @Test
    fun jmapSetErrorWithUnlabeledPrivateTextNeverAppearsInDiskClipboardOrSupportMail() {
        val secretPhrase = "my private recovery phrase"
        val logFile = File(temp.root, "local_error_logs.json")
        val dataStore = com.fastmask.testutil.FakePreferencesDataStore()
        val store = kotlinx.coroutines.runBlocking {
            val s = com.fastmask.data.diagnostics.LocalErrorLogStore(
                dataStore = dataStore,
                logFile = logFile,
                ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
                nowEpochMs = { 1_700_000_000_000L },
            )
            s.setEnabled(true)
            s.record(
                subsystem = LocalErrorSubsystem.SYNC,
                source = "Update masked email",
                throwable = com.fastmask.data.api.JmapException(
                    message = "Failed to update: invalidProperties - Notes must not contain $secretPhrase",
                    errorType = "invalidProperties",
                ),
            )
            s
        }

        // Disk file must not contain the unlabeled private text.
        assertTrue(logFile.exists())
        assertFalse(logFile.readText().contains(secretPhrase))

        val viewModel = ErrorLogsViewModel(store)
        composeRule.setContent {
            FastMaskTheme {
                ErrorLogsScreen(
                    onNavigateBack = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Clipboard export must not contain the unlabeled private text.
        composeRule.onNodeWithText(string(R.string.error_logs_copy)).performClick()
        composeRule.waitForIdle()
        val clipboard = composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copied.contains("Fastmail rejected the JMAP request (invalidProperties)"))
        assertFalse(copied.contains(secretPhrase))

        // Support email intent body must not contain the unlabeled private text.
        val emailIntent = buildSupportEmailIntent(
            supportEmail = string(R.string.support_email),
            subject = string(R.string.error_logs_support_subject),
            body = viewModel.formatDiagnostics("1.2.3"),
        )
        val emailBody = emailIntent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        assertTrue(emailBody.contains("Fastmail rejected the JMAP request (invalidProperties)"))
        assertFalse(emailBody.contains(secretPhrase))
    }
}
