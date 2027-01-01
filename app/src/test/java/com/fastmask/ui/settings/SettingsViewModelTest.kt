package com.fastmask.ui.settings

import com.fastmask.R
import com.fastmask.data.local.AesGcmEnvelopeCipher
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.RecentSearchesRepositoryImpl
import com.fastmask.domain.analytics.MonetizationEvent
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.ProStatus
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.testutil.FakeAccentSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeConfirmDisableSetting
import com.fastmask.testutil.FakeCrashReportingSetting
import com.fastmask.testutil.FakeDefaultPrefixSetting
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
import com.fastmask.testutil.failureForStatus
import com.fastmask.testutil.mask
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val temp = TemporaryFolder()

    private val proRepository = FakeProRepository()
    private val analytics = FakeMonetizationAnalytics()
    private val maskRepository = FakeMaskedEmailRepository()
    private val accentSetting = FakeAccentSetting(Accent.AMBER)
    private val themeModeSetting = FakeThemeModeSetting(ThemeMode.SYSTEM)
    private val appLockSetting = FakeAppLockSetting(enabled = false)
    private val languageSetting = FakeLanguageSetting(null)
    private var crashReportingSetting = FakeCrashReportingSetting(initial = true)
    private var notificationPromptSetting = FakeNotificationPromptSetting()
    private var notificationStatusProvider = FakeNotificationStatusProvider()
    private val widgetSetting = FakeWidgetSetting()
    private val confirmDisableSetting = FakeConfirmDisableSetting()
    private val defaultPrefixSetting = FakeDefaultPrefixSetting()
    private val recentSearchesRepository = com.fastmask.testutil.FakeRecentSearchesRepository()

    private val maskExporter: FakeMaskExporter by lazy {
        val dir = File(temp.newFolder("cache"), "exports")
        FakeMaskExporter { dir }
    }

    private fun viewModel(
        sessionRepository: SessionRepository = FakeSessionRepository(),
        recentSearches: RecentSearchesRepository = recentSearchesRepository,
    ): SettingsViewModel =
        SettingsViewModel(
            languageSetting = languageSetting,
            sessionRepository = sessionRepository,
            accentSetting = accentSetting,
            themeModeSetting = themeModeSetting,
            appLockSetting = appLockSetting,
            proRepository = proRepository,
            maskedEmailRepository = maskRepository,
            maskExporter = maskExporter,
            analytics = analytics,
            crashReportingSetting = crashReportingSetting,
            notificationPromptSetting = notificationPromptSetting,
            notificationStatusProvider = notificationStatusProvider,
            widgetSetting = widgetSetting,
            swipeActionSetting = FakeSwipeActionSetting(),
            confirmDisableSetting = confirmDisableSetting,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            defaultPrefixSetting = defaultPrefixSetting,
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = com.fastmask.testutil.FakeSettingsBackupRepository(),
            recentSearchesRepository = recentSearches,
        )

    private fun TestScope.collectUiState(vm: SettingsViewModel) {
        backgroundScope.launch { vm.uiState.collect { } }
    }

    private fun SettingsViewModel.requestAndConfirmExport() {
        onAction(SettingsAction.RequestExport)
        onAction(SettingsAction.ConfirmExport)
    }

    private fun hasCsvFile(): Boolean =
        temp.root.walkTopDown().any { it.isFile && it.extension == "csv" }

    @Test
    fun `accent tap without pro routes to paywall and tracks the gate`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.UnlockColors)
        advanceUntilIdle()

        val event = vm.events.first()
        assertEquals(SettingsEvent.OpenPro("accent"), event)
        assertTrue(analytics.events().contains(MonetizationEvent.PREMIUM_FEATURE_TAPPED))
    }

    @Test
    fun `opening quick access pinning marks prompt shown only for signed-in account`() = runTest {
        val accountSession = FakeSessionRepository(initial = Session.ACCOUNT)
        val accountVm = viewModel(sessionRepository = accountSession)
        assertFalse(accountSession.accountOnboarding.value.quickAccessPromptShown)

        accountVm.onAction(SettingsAction.QuickAccessPinningOpened)
        advanceUntilIdle()
        assertTrue(accountSession.accountOnboarding.value.quickAccessPromptShown)

        val demoSession = FakeSessionRepository(initial = Session.DEMO)
        val demoVm = viewModel(sessionRepository = demoSession)
        demoVm.onAction(SettingsAction.QuickAccessPinningOpened)
        advanceUntilIdle()
        assertFalse(demoSession.accountOnboarding.value.quickAccessPromptShown)
    }

    @Test
    fun `selecting an accent with pro persists it`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        val vm = viewModel()
        vm.onAction(SettingsAction.SelectAccent(Accent.SAGE))
        advanceUntilIdle()

        assertEquals(listOf(Accent.SAGE), accentSetting.setCalls)
    }

    // Wallpaper colors are free for everyone (the picker shows it unlocked), so
    // choosing it must persist without Pro — e.g. after a lapsed Pro stored a seed.
    @Test
    fun `selecting the wallpaper accent without pro persists it`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.SelectAccent(Accent.DYNAMIC))
        advanceUntilIdle()

        assertEquals(listOf(Accent.DYNAMIC), accentSetting.setCalls)
    }

    @Test
    fun `selecting a seed accent without pro persists nothing`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.SelectAccent(Accent.SAGE))
        advanceUntilIdle()

        assertTrue(accentSetting.setCalls.isEmpty())
    }

    @Test
    fun `enabling app lock without pro routes to paywall and does not persist`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.ToggleAppLock(true))
        advanceUntilIdle()

        assertEquals(SettingsEvent.OpenPro("app_lock"), vm.events.first())
        assertTrue(appLockSetting.setCalls.isEmpty())
    }

    @Test
    fun `disabling app lock always works even without pro`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.ToggleAppLock(false))
        advanceUntilIdle()

        assertEquals(listOf(false), appLockSetting.setCalls)
    }

    @Test
    fun `app lock starts as null before storage emits and then reflects an armed lock`() = runTest {
        appLockSetting.enabled = true
        val vm = viewModel()

        assertNull(
            "the switch must not paint OFF before storage emits for an armed lock",
            vm.uiState.value.appLockEnabled,
        )

        val collector = launch { vm.uiState.collect { } }
        advanceUntilIdle()
        assertEquals(true, vm.uiState.value.appLockEnabled)

        appLockSetting.enabled = false
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.appLockEnabled)
        collector.cancel()
    }

    @Test
    fun `export without pro routes to paywall`() = runTest {
        val vm = viewModel()
        vm.onAction(SettingsAction.RequestExport)
        advanceUntilIdle()

        assertEquals(SettingsEvent.OpenPro("export"), vm.events.first())
        assertEquals(0, maskRepository.getCalls)
    }

    @Test
    fun `export with pro waits for explicit confirmation before reading or writing data`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.RequestExport)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.showExportConfirmation)
        assertEquals(0, maskRepository.getCalls)
        assertFalse(hasCsvFile())
    }

    @Test
    fun `dismissing export confirmation creates no plaintext file`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.RequestExport)
        vm.onAction(SettingsAction.DismissExportConfirmation)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.showExportConfirmation)
        assertEquals(0, maskRepository.getCalls)
        assertFalse(hasCsvFile())
    }

    @Test
    fun `losing pro while export confirmation is open rechecks the gate`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        val vm = viewModel()
        vm.onAction(SettingsAction.RequestExport)
        proRepository.statusFlow.value = ProStatus.FREE

        vm.onAction(SettingsAction.ConfirmExport)
        advanceUntilIdle()

        assertEquals(SettingsEvent.OpenPro("export"), vm.events.first())
        assertEquals(0, maskRepository.getCalls)
        assertFalse(hasCsvFile())
    }

    @Test
    fun `confirming export twice starts only one export`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.emails = listOf(mask("one"))
        val vm = viewModel()
        vm.onAction(SettingsAction.RequestExport)

        vm.onAction(SettingsAction.ConfirmExport)
        vm.onAction(SettingsAction.ConfirmExport)
        advanceUntilIdle()

        assertEquals(1, maskRepository.getCalls)
        assertTrue(vm.events.first() is SettingsEvent.ShareCsv)
    }

    @Test
    fun `export with pro shares a csv containing every mask`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.emails = listOf(mask("one"), mask("two"))
        val vm = viewModel()
        vm.requestAndConfirmExport()
        advanceUntilIdle()

        val event = vm.events.first()
        assertTrue(event is SettingsEvent.ShareCsv)
        assertEquals(1, maskRepository.getCalls)
        val csv = (event as SettingsEvent.ShareCsv).file.readText()
        assertTrue(csv.contains("one@fastmail.com"))
        assertTrue(csv.contains("two@fastmail.com"))
    }

    @Test
    fun `an export whose fetch outlived a sign-out is abandoned silently, not written and not an error`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.emails = listOf(mask("one"))
        maskRepository.beforeGet = { maskExporter.cancelInFlight() }
        val vm = viewModel()
        collectUiState(vm)

        vm.requestAndConfirmExport()
        advanceUntilIdle()

        // No share sheet and no error snackbar: the user signed out on purpose (ExportOutcome.Cancelled).
        assertNull(withTimeoutOrNull(1) { vm.events.first() })
        assertFalse(vm.uiState.value.exportInFlight)
    }

    @Test
    fun `failed export surfaces an error event with the generic reason`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.failure = RuntimeException("boom")
        val vm = viewModel()
        vm.requestAndConfirmExport()
        advanceUntilIdle()

        assertEquals(
            SettingsEvent.ExportFailed(R.string.settings_export_failed),
            vm.events.first(),
        )
    }

    @Test
    fun `export failure reports the network cause`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.failure = IOException("offline")
        val vm = viewModel()
        vm.requestAndConfirmExport()
        advanceUntilIdle()

        assertEquals(SettingsEvent.ExportFailed(R.string.error_network), vm.events.first())
    }

    @Test
    fun `export failure reports rate limiting`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.failure = failureForStatus(429)
        val vm = viewModel()
        vm.requestAndConfirmExport()
        advanceUntilIdle()

        assertEquals(SettingsEvent.ExportFailed(R.string.error_rate_limit), vm.events.first())
    }

    @Test
    fun `an export that dies mid-flight does not leave the row stuck on progress`() = runTest {
        proRepository.statusFlow.value = ProStatus.PRO
        maskRepository.beforeGet = { throw CancellationException("scope closed") }
        val vm = viewModel()
        collectUiState(vm)

        vm.requestAndConfirmExport()
        advanceUntilIdle()

        assertFalse("exportInFlight must be cleared on every exit path", vm.uiState.value.exportInFlight)
    }

    /** Counts sign-outs and holds each one open until [gate] completes. */
    private class SlowSignOutRepository : SessionRepository {
        val gate = CompletableDeferred<Unit>()
        var signOuts = 0
        private val state = MutableStateFlow(Session.ACCOUNT)
        override val session: StateFlow<Session> = state
        override val tutorialCompleted: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun current(): Session = state.value
        override suspend fun currentSnapshot(): SessionSnapshot = SessionSnapshot(state.value, 0L)
        override suspend fun runIfCurrentAccount(
            expectedGeneration: Long,
            action: suspend () -> Unit,
        ): Boolean = false
        override suspend fun signIn(token: String): Result<Unit> = Result.success(Unit)
        override suspend fun enterDemo() = Unit
        override suspend fun signOut() {
            signOuts++
            gate.await()
        }
        override suspend fun completeTutorial() = Unit
    }

    @Test
    fun `a double tap on logout signs out once`() = runTest {
        val sessions = SlowSignOutRepository()
        val vm = viewModel(sessions)

        vm.onAction(SettingsAction.SignOut)
        vm.onAction(SettingsAction.SignOut)
        vm.onAction(SettingsAction.ExitDemoMode)
        advanceUntilIdle()
        sessions.gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, sessions.signOuts)
        assertEquals(SettingsEvent.LoggedOut, vm.events.first())
    }

    @Test
    fun `logout can run again once the previous sign-out has finished`() = runTest {
        val sessions = SlowSignOutRepository().apply { gate.complete(Unit) }
        val vm = viewModel(sessions)

        vm.onAction(SettingsAction.SignOut)
        advanceUntilIdle()
        vm.onAction(SettingsAction.SignOut)
        advanceUntilIdle()

        assertEquals(2, sessions.signOuts)
    }

    @Test
    fun `exiting demo mode from settings navigates to sign-in without signing out`() = runTest {
        val sessions = FakeSessionRepository(initial = Session.DEMO)
        val vm = viewModel(sessions)

        vm.onAction(SettingsAction.ExitDemoMode)
        advanceUntilIdle()

        assertEquals(SettingsEvent.GoToSignIn, vm.events.first())
        assertEquals(0, sessions.signOutCalls)
        assertEquals(Session.DEMO, sessions.session.value)
    }

    // --- Crash reporting (opt-out) ---

    @Test
    fun `the crash reporting switch starts as null before storage emits and then shows a stored opt-out`() = runTest {
        crashReportingSetting = FakeCrashReportingSetting(initial = false)

        val vm = viewModel()

        assertNull(
            "the switch must never flash ON before storage emits for someone who opted out",
            vm.uiState.value.crashReportingEnabled,
        )

        val collector = launch { vm.uiState.collect { } }
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.crashReportingEnabled)
        collector.cancel()
    }

    @Test
    fun `the crash reporting switch follows the stored preference in both directions`() = runTest {
        val vm = viewModel()
        val collector = launch { vm.uiState.collect { } }
        advanceUntilIdle()

        assertEquals("an untouched install is opted in", true, vm.uiState.value.crashReportingEnabled)

        crashReportingSetting.state.value = false
        advanceUntilIdle()
        assertEquals("an opt-out must show as off", false, vm.uiState.value.crashReportingEnabled)

        crashReportingSetting.state.value = true
        advanceUntilIdle()
        assertEquals("opting back in must show as on", true, vm.uiState.value.crashReportingEnabled)

        collector.cancel()
    }

    @Test
    fun `opting out persists the choice`() = runTest {
        val vm = viewModel()

        vm.onAction(SettingsAction.ToggleCrashReporting(false))
        advanceUntilIdle()

        assertEquals(listOf(false), crashReportingSetting.setCalls)
        assertFalse(crashReportingSetting.state.value)
    }

    /** A full disk must not turn an opt-out into a crash. */
    @Test
    fun `a failed write does not crash`() = runTest {
        crashReportingSetting.writeFailure = IOException("No space left on device")
        val vm = viewModel()

        vm.onAction(SettingsAction.ToggleCrashReporting(false))
        advanceUntilIdle()

        assertEquals(listOf(false), crashReportingSetting.setCalls)
    }

    // --- App notifications recovery ---

    @Test
    fun `notifications status refreshes when permission state changes`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        assertEquals(SettingsNotificationStatus.APP_OFF, vm.uiState.value.notificationStatus)

        collectUiState(vm)
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
        )
        vm.onAction(SettingsAction.RefreshNotifications)
        advanceUntilIdle()

        assertEquals(SettingsNotificationStatus.ALL_ON, vm.uiState.value.notificationStatus)
    }

    @Test
    fun `app permission granted with Quick Mask channel blocked reports watched-only status and opens system settings`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            quickMaskChannelEnabled = false,
            watchChannelEnabled = true,
        )
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()

        assertEquals(SettingsNotificationStatus.WATCHED_ALERTS_ONLY, vm.uiState.value.notificationStatus)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `app permission granted with watched mask channel blocked reports Quick Mask-only status and opens system settings`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            quickMaskChannelEnabled = true,
            watchChannelEnabled = false,
        )
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()

        assertEquals(SettingsNotificationStatus.QUICK_MASK_ONLY, vm.uiState.value.notificationStatus)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `app permission granted with both channels blocked reports channels-off status, opens system settings, and refreshes`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            quickMaskChannelEnabled = false,
            watchChannelEnabled = false,
        )
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()

        assertEquals(SettingsNotificationStatus.CHANNELS_OFF, vm.uiState.value.notificationStatus)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())

        notificationStatusProvider.status = notificationStatusProvider.status.copy(
            quickMaskChannelEnabled = true,
            watchChannelEnabled = true,
        )
        vm.onAction(SettingsAction.RefreshNotifications)
        advanceUntilIdle()

        assertEquals(SettingsNotificationStatus.ALL_ON, vm.uiState.value.notificationStatus)
    }

    @Test
    fun `tapping notifications when off and unasked shows rationale before requesting permission`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = false)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertEquals(
            NotificationRationaleAction.REQUEST_PERMISSION,
            vm.uiState.value.pendingNotificationRationale,
        )
        assertNull(withTimeoutOrNull(1) { vm.events.first() })

        vm.onAction(SettingsAction.ConfirmNotificationRationale)
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertEquals(SettingsEvent.RequestNotificationPermission, vm.events.first())
    }

    @Test
    fun `dismissing notification rationale in settings does not spend prompt and allows tapping again`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = false)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()
        vm.onAction(SettingsAction.DismissNotificationRationale)
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertFalse(notificationPromptSetting.shown)
        assertNull(withTimeoutOrNull(1) { vm.events.first() })

        // User can tap again later and still get the rationale + OS prompt.
        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()
        assertEquals(
            NotificationRationaleAction.REQUEST_PERMISSION,
            vm.uiState.value.pendingNotificationRationale,
        )
    }

    @Test
    fun `launching notification permission from settings persists notification_prompt_shown`() = runTest {
        val vm = viewModel()

        vm.onAction(SettingsAction.NotificationPermissionLaunched)
        advanceUntilIdle()

        assertTrue(notificationPromptSetting.shown)
        assertEquals(listOf(true), notificationPromptSetting.shownWrites)
    }

    @Test
    fun `tapping notifications when previously denied with rationale allowed shows rationale then requests permission`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = true)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = true))
        advanceUntilIdle()
        assertEquals(
            NotificationRationaleAction.REQUEST_PERMISSION,
            vm.uiState.value.pendingNotificationRationale,
        )

        vm.onAction(SettingsAction.ConfirmNotificationRationale)
        advanceUntilIdle()

        assertEquals(SettingsEvent.RequestNotificationPermission, vm.events.first())
    }

    @Test
    fun `tapping notifications when permanently denied opens system settings`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = true)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertNull(vm.uiState.value.pendingNotificationRationale)
        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `tapping notifications when already on opens system settings`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `tapping notifications below Android 13 opens system settings`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = true,
            requiresRuntimePermission = false,
        )
        val vm = viewModel()

        vm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `pinning quick access offers Undo notification rationale when POST_NOTIFICATIONS is not granted on API 33+`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = false)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.QuickAccessPinned(shouldShowRationale = false))
        advanceUntilIdle()

        assertEquals(
            NotificationRationaleAction.REQUEST_PERMISSION,
            vm.uiState.value.pendingNotificationRationale,
        )

        vm.onAction(SettingsAction.ConfirmNotificationRationale)
        advanceUntilIdle()
        assertEquals(SettingsEvent.RequestNotificationPermission, vm.events.first())
    }

    @Test
    fun `pinning quick access offers rationale that opens notification settings when permanently denied`() = runTest {
        notificationPromptSetting = FakeNotificationPromptSetting(shown = true)
        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val vm = viewModel()
        collectUiState(vm)

        vm.onAction(SettingsAction.QuickAccessPinned(shouldShowRationale = false))
        advanceUntilIdle()

        assertEquals(
            NotificationRationaleAction.OPEN_SETTINGS,
            vm.uiState.value.pendingNotificationRationale,
        )

        vm.onAction(SettingsAction.ConfirmNotificationRationale)
        advanceUntilIdle()
        assertEquals(SettingsEvent.OpenNotificationSettings, vm.events.first())
    }

    @Test
    fun `pinning quick access does not offer rationale when notifications are already granted or in demo mode`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
        )
        val realVm = viewModel()
        collectUiState(realVm)
        realVm.onAction(SettingsAction.QuickAccessPinned(shouldShowRationale = false))
        advanceUntilIdle()
        assertNull(realVm.uiState.value.pendingNotificationRationale)

        notificationStatusProvider.status = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val demoSessions = FakeSessionRepository(initial = Session.DEMO)
        val demoVm = viewModel(demoSessions)
        collectUiState(demoVm)
        demoVm.onAction(SettingsAction.QuickAccessPinned(shouldShowRationale = false))
        demoVm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()
        assertNull(demoVm.uiState.value.pendingNotificationRationale)
        assertNull(withTimeoutOrNull(1) { demoVm.events.first() })
    }

    @Test
    fun `widget addresses toggle ignores writes before app lock state emits`() = runTest {
        appLockSetting.enabled = false
        val vm = viewModel()

        assertNull(vm.uiState.value.appLockEnabled)
        vm.onAction(SettingsAction.ToggleWidgetShowAddresses(true))
        advanceUntilIdle()

        assertTrue(widgetSetting.setCalls.isEmpty())
    }

    @Test
    fun `widget addresses toggle ignores writes while app lock is enabled`() = runTest {
        appLockSetting.enabled = true
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertEquals(true, vm.uiState.value.appLockEnabled)

        vm.onAction(SettingsAction.ToggleWidgetShowAddresses(true))
        advanceUntilIdle()

        assertTrue(widgetSetting.setCalls.isEmpty())
    }

    @Test
    fun `widget addresses toggle persists when app lock is disabled`() = runTest {
        appLockSetting.enabled = false
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.appLockEnabled)

        vm.onAction(SettingsAction.ToggleWidgetShowAddresses(true))
        advanceUntilIdle()

        assertEquals(listOf(true), widgetSetting.setCalls)
    }

    @Test
    fun `demo mode ignores NotificationsClicked when watch channel is muted`() = runTest {
        notificationStatusProvider.status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            watchChannelEnabled = false,
        )
        val demoVm = viewModel(FakeSessionRepository(initial = Session.DEMO))
        collectUiState(demoVm)
        advanceUntilIdle()

        demoVm.onAction(SettingsAction.NotificationsClicked(shouldShowRationale = false))
        advanceUntilIdle()

        assertNull(withTimeoutOrNull(1) { demoVm.events.first() })
    }

    @Test
    fun `selecting app lock timeout persists and updates ui state`() = runTest {
        appLockSetting.enabled = true
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertEquals(AppLockTimeout.IMMEDIATE, vm.uiState.value.appLockTimeout)

        vm.onAction(SettingsAction.SelectAppLockTimeout(AppLockTimeout.FIVE_MINUTES))
        advanceUntilIdle()

        assertEquals(listOf(AppLockTimeout.FIVE_MINUTES), appLockSetting.setTimeoutCalls)
        assertEquals(AppLockTimeout.FIVE_MINUTES, vm.uiState.value.appLockTimeout)
    }

    @Test
    fun `selecting theme mode persists and updates ui state`() = runTest {
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertEquals(ThemeMode.SYSTEM, vm.uiState.value.themeMode)

        vm.onAction(SettingsAction.SelectThemeMode(ThemeMode.DARK))
        advanceUntilIdle()

        assertEquals(listOf(ThemeMode.DARK), themeModeSetting.setCalls)
        assertEquals(ThemeMode.DARK, vm.uiState.value.themeMode)

        vm.onAction(SettingsAction.SelectThemeMode(ThemeMode.LIGHT))
        advanceUntilIdle()

        assertEquals(listOf(ThemeMode.DARK, ThemeMode.LIGHT), themeModeSetting.setCalls)
        assertEquals(ThemeMode.LIGHT, vm.uiState.value.themeMode)
    }

    @Test
    fun `setting and clearing default prefix persists and updates ui state`() = runTest {
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertEquals("", vm.uiState.value.defaultPrefix)

        vm.onAction(SettingsAction.SetDefaultPrefix("My_Prefix!"))
        advanceUntilIdle()

        assertEquals(listOf("my_prefix"), defaultPrefixSetting.writes)
        assertEquals("my_prefix", vm.uiState.value.defaultPrefix)

        vm.onAction(SettingsAction.SetDefaultPrefix(""))
        advanceUntilIdle()

        assertEquals(listOf("my_prefix", ""), defaultPrefixSetting.writes)
        assertEquals("", vm.uiState.value.defaultPrefix)
    }

    @Test
    fun `toggling confirm before disable persists and updates ui state`() = runTest {
        val vm = viewModel()
        assertNull(vm.uiState.value.confirmBeforeDisable)

        collectUiState(vm)
        advanceUntilIdle()
        assertEquals(false, vm.uiState.value.confirmBeforeDisable)

        vm.onAction(SettingsAction.ToggleConfirmBeforeDisable(true))
        advanceUntilIdle()

        assertEquals(listOf(true), confirmDisableSetting.setCalls)
        assertEquals(true, vm.uiState.value.confirmBeforeDisable)

        vm.onAction(SettingsAction.ToggleConfirmBeforeDisable(false))
        advanceUntilIdle()

        assertEquals(listOf(true, false), confirmDisableSetting.setCalls)
        assertEquals(false, vm.uiState.value.confirmBeforeDisable)
    }

    @Test
    fun `clearing search history clears repository, updates state, and emits snackbar`() = runTest {
        recentSearchesRepository.setQueries(listOf("amazon.com", "github"))
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasRecentSearches)

        val events = mutableListOf<SettingsEvent>()
        val job = backgroundScope.launch { vm.events.collect { events += it } }

        vm.onAction(SettingsAction.ClearSearchHistory)
        advanceUntilIdle()

        assertFalse(vm.uiState.value.hasRecentSearches)
        assertEquals(1, recentSearchesRepository.clearGenerations.size)
        assertEquals(
            listOf(SettingsEvent.ShowSnackbar(R.string.settings_clear_search_history_done)),
            events,
        )
        job.cancel()
    }

    @Test
    fun `stale-generation clear search history does not announce success`() = runTest {
        recentSearchesRepository.setQueries(listOf("amazon.com"))
        recentSearchesRepository.clearResult = ClearRecentSearchesResult.STALE
        val vm = viewModel()
        collectUiState(vm)
        advanceUntilIdle()

        vm.onAction(SettingsAction.ClearSearchHistory)
        advanceUntilIdle()

        assertNull(withTimeoutOrNull(1) { vm.events.first() })
        assertTrue(vm.uiState.value.hasRecentSearches)
    }

    @Test
    fun `filesystem deletion failure does not claim history cleared and allows retry once deletion succeeds`() = runTest {
        val dir = temp.newFolder("recent-searches-clear-failure")
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var allowDelete = false
        val store = RecentSearchesStore(
            filesDirProvider = { dir },
            crypto = AesGcmEnvelopeCipher(keyProvider = { key }),
            deleteFile = { file -> if (allowDelete) file.delete() else false },
        )
        val session = FakeSessionRepository(initial = Session.ACCOUNT)
        val tokenStorage = mockk<TokenStorage>(relaxed = true) {
            every { getToken() } returns "token-a"
        }
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = session,
            ioDispatcher = mainDispatcherRule.dispatcher,
        )
        repo.record("amazon.com", expectedGeneration = session.accountGeneration)
        val persistedFile = File(dir, RecentSearchesStore.FILE_NAME)
        assertTrue(persistedFile.exists())

        val vm = viewModel(sessionRepository = session, recentSearches = repo)
        collectUiState(vm)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasRecentSearches)

        vm.onAction(SettingsAction.ClearSearchHistory)
        advanceUntilIdle()

        assertTrue("Persisted history file must remain on disk after failed deletion", persistedFile.exists())
        assertTrue("Row must remain enabled for retry when durable clear fails", vm.uiState.value.hasRecentSearches)
        assertEquals(
            SettingsEvent.ShowSnackbar(
                messageRes = R.string.settings_clear_search_history_failed,
                retryAction = SettingsAction.ClearSearchHistory,
            ),
            vm.events.first(),
        )

        allowDelete = true
        vm.onAction(SettingsAction.ClearSearchHistory)
        advanceUntilIdle()

        assertFalse(persistedFile.exists())
        assertFalse(vm.uiState.value.hasRecentSearches)
        assertEquals(
            SettingsEvent.ShowSnackbar(R.string.settings_clear_search_history_done),
            vm.events.first(),
        )
    }
}
