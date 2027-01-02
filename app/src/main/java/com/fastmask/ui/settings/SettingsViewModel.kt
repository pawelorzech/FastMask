package com.fastmask.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.QuietWriteFailure
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.analytics.MonetizationAnalytics
import com.fastmask.domain.analytics.MonetizationEvent
import com.fastmask.domain.crash.CrashReportingSetting
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.ProFeature
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.domain.repository.ConfirmDisableSetting
import com.fastmask.domain.repository.DefaultPrefixSetting
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NoOpRecentSearchesRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.ProRepository
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.ThemeModeSetting
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.QuickMaskPolicy
import com.fastmask.ui.common.UiErrors
import com.fastmask.ui.common.policySdkInt
import com.fastmask.ui.common.resolveNotificationPermissionAction
import com.fastmask.ui.pro.PRO_SOURCE_SETTINGS
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val languageSetting: LanguageSetting,
    private val sessionRepository: SessionRepository,
    private val accentSetting: AccentSetting,
    private val themeModeSetting: ThemeModeSetting,
    private val appLockSetting: AppLockSetting,
    private val proRepository: ProRepository,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val maskExporter: MaskExporter,
    private val analytics: MonetizationAnalytics,
    private val crashReportingSetting: CrashReportingSetting,
    private val notificationPromptSetting: NotificationPromptSetting,
    private val notificationStatusProvider: NotificationStatusProvider,
    private val widgetSetting: WidgetSetting,
    private val swipeActionSetting: SwipeActionSetting,
    private val confirmDisableSetting: ConfirmDisableSetting,
    private val watchSettings: WatchSettings,
    private val defaultPrefixSetting: DefaultPrefixSetting,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
    settingsBackupRepository: SettingsBackupRepository,
    private val recentSearchesRepository: RecentSearchesRepository = NoOpRecentSearchesRepository,
) : ViewModel() {

    private data class SettingsLocalState(
        val showExportConfirmation: Boolean = false,
        val exportInFlight: Boolean = false,
        val pendingNotificationRationale: NotificationRationaleAction? = null,
        val notificationStatus: SettingsNotificationStatus = SettingsNotificationStatus.ALL_ON,
    )

    private data class PreferencesSnapshot(
        val appearance: Pair<Accent, ThemeMode>,
        val appLockEnabled: Boolean?,
        val widgetShowAddresses: Boolean?,
        val crashReportingEnabled: Boolean?,
        val selectedLanguage: Language?,
    )

    private val initialNotificationStatus = notificationStatusProvider.currentStatus().toSettingsNotificationStatus()
    private val _localState = MutableStateFlow(SettingsLocalState(notificationStatus = initialNotificationStatus))
    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events: Flow<SettingsEvent> = _events.receiveAsFlow()

    private val backupCoordinator = SettingsBackupCoordinator(
        backupRepository = settingsBackupRepository,
        sessionRepository = sessionRepository,
        scope = viewModelScope,
        sendEvent = { _events.send(it) },
    )

    override fun onCleared() = backupCoordinator.clear()

    /** Null initial values for boolean toggle prefs ensure switches never flash before DataStore emits. */
    private val preferencesFlow: Flow<PreferencesSnapshot> = combine(
        combine(accentSetting.accent.onStart { emit(Accent.DEFAULT) }, themeModeSetting.themeMode.onStart { emit(ThemeMode.DEFAULT) }, ::Pair),
        appLockSetting.appLockEnabled.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        widgetSetting.showAddresses.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        crashReportingSetting.enabled.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        languageSetting.language.onStart { emit(null) },
        ::PreferencesSnapshot,
    )

    private data class InteractionsSnapshot(
        val appLockTimeout: AppLockTimeout,
        val rowActions: Triple<RowTapAction, SwipeAction, SwipeAction>,
        val confirmBeforeDisable: Boolean?,
        val watchState: Pair<WatchInterval, Int>,
        val defaultPrefix: String,
    )

    private val rowActionsFlow = combine(
        swipeActionSetting.rowTapAction.onStart { emit(RowTapAction.DEFAULT) },
        swipeActionSetting.swipeStartToEnd.onStart { emit(SwipeAction.DEFAULT_START_TO_END) },
        swipeActionSetting.swipeEndToStart.onStart { emit(SwipeAction.DEFAULT_END_TO_START) },
        ::Triple,
    )

    private val interactionsFlow: Flow<InteractionsSnapshot> = combine(
        appLockSetting.appLockTimeout.onStart { emit(AppLockTimeout.DEFAULT) },
        rowActionsFlow,
        confirmDisableSetting.confirmBeforeDisable.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        combine(watchSettings.checkInterval.onStart { emit(WatchInterval.DEFAULT) }, watchedMasksRepository.watchedIds.map { it.size }.onStart { emit(0) }, ::Pair),
        defaultPrefixSetting.defaultPrefix.onStart { emit("") },
        ::InteractionsSnapshot,
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        sessionRepository.session,
        proRepository.proStatus,
        preferencesFlow,
        interactionsFlow,
        combine(_localState, backupCoordinator.state) { local, backup -> local to backup },
    ) { session, proStatus, prefs, interactions, (local, backup) ->
        SettingsUiState(
            isDemo = session.isDemo,
            isSignedIn = session == Session.ACCOUNT,
            isPro = proStatus.isPro,
            accent = prefs.appearance.first.shownFor(proStatus),
            themeMode = prefs.appearance.second,
            appLockEnabled = prefs.appLockEnabled,
            appLockTimeout = interactions.appLockTimeout,
            defaultPrefix = interactions.defaultPrefix,
            widgetShowAddresses = prefs.widgetShowAddresses,
            rowTapAction = interactions.rowActions.first,
            swipeStartToEnd = interactions.rowActions.second,
            swipeEndToStart = interactions.rowActions.third,
            confirmBeforeDisable = interactions.confirmBeforeDisable,
            watchInterval = interactions.watchState.first,
            watchedCount = interactions.watchState.second,
            crashReportingEnabled = prefs.crashReportingEnabled,
            notificationStatus = local.notificationStatus,
            selectedLanguage = prefs.selectedLanguage,
            showExportConfirmation = local.showExportConfirmation,
            exportInFlight = local.exportInFlight,
            pendingNotificationRationale = local.pendingNotificationRationale,
            backupRestore = backup,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            isDemo = sessionRepository.session.value.isDemo,
            isSignedIn = sessionRepository.session.value == Session.ACCOUNT,
            isPro = proRepository.proStatus.value.isPro,
            notificationStatus = initialNotificationStatus,
        ),
    )

    fun onAction(action: SettingsAction) {
        if (backupCoordinator.handleAction(action)) return
        when (action) {
            SettingsAction.ExitDemoMode -> openSignInFromDemo()
            SettingsAction.SignOut -> signOut()
            SettingsAction.OpenPro -> onProRowClick()
            is SettingsAction.SelectAccent -> onAccentSelected(action.accent)
            is SettingsAction.SelectThemeMode -> writeSetting { themeModeSetting.setThemeMode(action.mode) }
            SettingsAction.UnlockColors -> hasPro(ProFeature.ACCENT)
            is SettingsAction.ToggleAppLock -> onAppLockToggled(action.enabled)
            is SettingsAction.SelectAppLockTimeout -> writeSetting { appLockSetting.setAppLockTimeout(action.timeout) }
            is SettingsAction.ToggleCrashReporting -> writeSetting { crashReportingSetting.setEnabled(action.enabled) }
            SettingsAction.ClearSearchHistory -> onClearSearchHistory()
            SettingsAction.RequestExport -> onExportClick()
            SettingsAction.ConfirmExport -> onExportConfirmed()
            SettingsAction.DismissExportConfirmation -> onExportConfirmationDismissed()
            is SettingsAction.SelectLanguage -> writeSetting { languageSetting.set(action.language) }
            is SettingsAction.SetDefaultPrefix -> writeSetting { defaultPrefixSetting.setDefaultPrefix(action.prefix) }
            is SettingsAction.ToggleWidgetShowAddresses -> onWidgetShowAddressesToggled(action.show)
            is SettingsAction.SelectRowTapAction -> writeSetting { swipeActionSetting.setRowTapAction(action.action) }
            is SettingsAction.SelectSwipeStartToEnd -> writeSetting { swipeActionSetting.setSwipeStartToEnd(action.action) }
            is SettingsAction.SelectSwipeEndToStart -> writeSetting { swipeActionSetting.setSwipeEndToStart(action.action) }
            is SettingsAction.ToggleConfirmBeforeDisable -> writeSetting { confirmDisableSetting.setConfirmBeforeDisable(action.confirm) }
            is SettingsAction.SelectWatchInterval -> onWatchIntervalSelected(action.interval)
            is SettingsAction.NotificationsClicked -> onNotificationsClick(action.shouldShowRationale)
            is SettingsAction.QuickAccessPinned -> onQuickAccessPinned(action.shouldShowRationale)
            SettingsAction.QuickAccessPinningOpened -> onQuickAccessPinningOpened()
            SettingsAction.ConfirmNotificationRationale -> onNotificationRationaleConfirmed()
            SettingsAction.DismissNotificationRationale -> onNotificationRationaleDismissed()
            SettingsAction.RefreshNotifications -> refreshNotifications()
            SettingsAction.NotificationPermissionLaunched -> writeSetting { notificationPromptSetting.setNotificationPromptShown(true) }
            SettingsAction.NotificationPermissionResult -> refreshNotifications()
            else -> Unit // handled by backupCoordinator or SettingsScreen
        }
    }

    private fun onQuickAccessPinningOpened() {
        val gen = sessionRepository.accountGeneration
        if (sessionRepository.session.value == Session.ACCOUNT && !sessionRepository.accountOnboarding.value.quickAccessPromptShown) {
            writeSetting { sessionRepository.markQuickAccessPromptShown(expectedGeneration = gen) }
        }
    }

    private fun writeSetting(block: suspend () -> Unit) { viewModelScope.launch(QuietWriteFailure) { block() } }

    private fun onClearSearchHistory() {
        val generation = sessionRepository.accountGeneration
        viewModelScope.launch {
            when (runSuspendCatching { recentSearchesRepository.clear(generation) }.getOrElse { ClearRecentSearchesResult.FAILED }) {
                ClearRecentSearchesResult.CLEARED -> _events.send(SettingsEvent.ShowSnackbar(R.string.settings_search_history_cleared))
                ClearRecentSearchesResult.STALE -> Unit
                ClearRecentSearchesResult.FAILED -> _events.send(
                    SettingsEvent.ShowSnackbar(R.string.settings_search_history_clear_failed, R.string.error_retry, SettingsAction.ClearSearchHistory),
                )
            }
        }
    }

    private fun onWidgetShowAddressesToggled(show: Boolean) { if (uiState.value.appLockEnabled == false) writeSetting { widgetSetting.setShowAddresses(show) } }

    private fun onWatchIntervalSelected(interval: WatchInterval) = writeSetting {
        watchSettings.setCheckInterval(interval)
        if (sessionRepository.session.value == Session.ACCOUNT && watchedMasksRepository.currentWatermarks().isNotEmpty()) {
            watchedMaskSyncScheduler.schedule(interval)
        }
    }

    private fun refreshNotifications() = _localState.update { it.copy(notificationStatus = notificationStatusProvider.currentStatus().toSettingsNotificationStatus()) }

    private fun onNotificationsClick(shouldShowRationale: Boolean) {
        if (sessionRepository.session.value.isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _localState.update { it.copy(notificationStatus = status.toSettingsNotificationStatus()) }
            when (
                resolveNotificationPermissionAction(
                    status = status,
                    notificationPromptSetting = notificationPromptSetting,
                    shouldShowRationale = shouldShowRationale,
                )
            ) {
                QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION -> _localState.update {
                    it.copy(pendingNotificationRationale = NotificationRationaleAction.REQUEST_PERMISSION)
                }
                QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS ->
                    _events.send(SettingsEvent.OpenNotificationSettings)
            }
        }
    }

    private fun onQuickAccessPinned(shouldShowRationale: Boolean) {
        val isDemo = sessionRepository.session.value.isDemo
        if (isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _localState.update { it.copy(notificationStatus = status.toSettingsNotificationStatus()) }
            if (
                !QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                    sdkInt = status.policySdkInt(),
                    canPost = status.canPost,
                    postPermissionGranted = status.postPermissionGranted,
                    demoMode = isDemo,
                )
            ) {
                return@launch
            }
            val action = when (
                resolveNotificationPermissionAction(
                    status = status,
                    notificationPromptSetting = notificationPromptSetting,
                    shouldShowRationale = shouldShowRationale,
                )
            ) {
                QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION ->
                    NotificationRationaleAction.REQUEST_PERMISSION
                QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS ->
                    NotificationRationaleAction.OPEN_SETTINGS
            }
            _localState.update {
                it.copy(pendingNotificationRationale = action)
            }
        }
    }

    private fun NotificationStatus.toSettingsNotificationStatus(): SettingsNotificationStatus = when {
        !canPost -> SettingsNotificationStatus.APP_OFF
        quickMaskChannelEnabled && watchChannelEnabled -> SettingsNotificationStatus.ALL_ON
        quickMaskChannelEnabled -> SettingsNotificationStatus.QUICK_MASK_ONLY
        watchChannelEnabled -> SettingsNotificationStatus.WATCHED_ALERTS_ONLY
        else -> SettingsNotificationStatus.CHANNELS_OFF
    }

    private fun onNotificationRationaleConfirmed() {
        val action = _localState.value.pendingNotificationRationale ?: return
        _localState.update { it.copy(pendingNotificationRationale = null) }
        viewModelScope.launch {
            when (action) {
                NotificationRationaleAction.REQUEST_PERMISSION ->
                    _events.send(SettingsEvent.RequestNotificationPermission)
                NotificationRationaleAction.OPEN_SETTINGS ->
                    _events.send(SettingsEvent.OpenNotificationSettings)
            }
        }
    }

    private fun onNotificationRationaleDismissed() = _localState.update { it.copy(pendingNotificationRationale = null) }

    private fun openSignInFromDemo() { if (sessionRepository.session.value.isDemo) viewModelScope.launch { _events.send(SettingsEvent.GoToSignIn) } }

    /** A double tap on logout must not run two sign-outs. Main thread only. */
    private var signOutInFlight = false

    private fun signOut() {
        if (signOutInFlight) return
        signOutInFlight = true
        viewModelScope.launch(QuietWriteFailure) {
            try {
                sessionRepository.signOut()
                _events.send(SettingsEvent.LoggedOut)
            } finally {
                signOutInFlight = false
            }
        }
    }

    private fun onProRowClick() { viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = PRO_SOURCE_SETTINGS)) } }

    private fun hasPro(feature: ProFeature): Boolean {
        if (proRepository.proStatus.value.isPro) return true
        analytics.track(MonetizationEvent.PREMIUM_FEATURE_TAPPED, source = feature.source)
        viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = feature.source)) }
        return false
    }

    private fun onAccentSelected(accent: Accent) { if (!accent.isLockedFor(proRepository.proStatus.value.isPro)) writeSetting { accentSetting.setAccent(accent) } }
    private fun onAppLockToggled(enabled: Boolean) { if (!enabled || hasPro(ProFeature.APP_LOCK)) writeSetting { appLockSetting.setAppLockEnabled(enabled) } }
    private fun onExportClick() { if (hasPro(ProFeature.EXPORT) && !_localState.value.exportInFlight) _localState.update { it.copy(showExportConfirmation = true) } }

    private fun onExportConfirmationDismissed() = _localState.update { it.copy(showExportConfirmation = false) }

    private fun onExportConfirmed() {
        if (!_localState.value.showExportConfirmation) return
        _localState.update { it.copy(showExportConfirmation = false) }

        // Entitlement can change while the confirmation dialog is open. Do not
        // let a stale Pro snapshot bypass the same gate as the original tap.
        if (!hasPro(ProFeature.EXPORT)) return

        if (_localState.value.exportInFlight) return
        _localState.update { it.copy(exportInFlight = true) }
        viewModelScope.launch {
            // finally: a throw or cancellation inside export must not leave the row spinning for good.
            try {
                val outcome = maskExporter.export { maskedEmailRepository.getMaskedEmails() }
                when (outcome) {
                    is ExportOutcome.Written -> _events.send(SettingsEvent.ShareCsv(outcome.file))
                    ExportOutcome.WriteFailed -> _events.send(SettingsEvent.ExportFailed(R.string.settings_export_failed_write))
                    ExportOutcome.Cancelled -> Unit // signed out meanwhile: no share sheet, no error
                    is ExportOutcome.FetchFailed -> _events.send(
                        SettingsEvent.ExportFailed(UiErrors.messageRes(outcome.error, R.string.settings_export_failed)),
                    )
                }
            } finally {
                _localState.update { it.copy(exportInFlight = false) }
            }
        }
    }
}
