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
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.ProFeature
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.ProRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.QuickMaskPolicy
import com.fastmask.ui.common.UiErrors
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
) : ViewModel() {

    private data class SettingsLocalState(
        val showExportConfirmation: Boolean = false,
        val exportInFlight: Boolean = false,
        val pendingNotificationRationale: NotificationRationaleAction? = null,
        val quickMaskNotificationsEnabled: Boolean = true,
    )

    private data class PreferencesSnapshot(
        val accent: Accent,
        val appLockEnabled: Boolean?,
        val widgetShowAddresses: Boolean?,
        val crashReportingEnabled: Boolean?,
        val selectedLanguage: Language?,
    )

    private val _localState = MutableStateFlow(
        SettingsLocalState(
            quickMaskNotificationsEnabled = notificationStatusProvider.currentStatus().canPost,
        ),
    )

    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events: Flow<SettingsEvent> = _events.receiveAsFlow()

    /**
     * Null initial values for [SettingsUiState.appLockEnabled], [SettingsUiState.widgetShowAddresses],
     * and [SettingsUiState.crashReportingEnabled] ensure switches never flash the wrong state
     * before DataStore emits.
     */
    private val preferencesFlow: Flow<PreferencesSnapshot> = combine(
        accentSetting.accent.onStart { emit(Accent.DEFAULT) },
        appLockSetting.appLockEnabled.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        widgetSetting.showAddresses.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        crashReportingSetting.enabled.map<Boolean, Boolean?> { it }.onStart { emit(null) },
        languageSetting.language.onStart { emit(null) },
    ) { accent, appLockEnabled, widgetShowAddresses, crashReportingEnabled, selectedLanguage ->
        PreferencesSnapshot(
            accent = accent,
            appLockEnabled = appLockEnabled,
            widgetShowAddresses = widgetShowAddresses,
            crashReportingEnabled = crashReportingEnabled,
            selectedLanguage = selectedLanguage,
        )
    }

    private val swipeFlow: Flow<Pair<SwipeAction, SwipeAction>> = combine(
        swipeActionSetting.swipeStartToEnd.onStart { emit(SwipeAction.DEFAULT_START_TO_END) },
        swipeActionSetting.swipeEndToStart.onStart { emit(SwipeAction.DEFAULT_END_TO_START) },
    ) { startToEnd, endToStart -> startToEnd to endToStart }

    val uiState: StateFlow<SettingsUiState> = combine(
        sessionRepository.session,
        proRepository.proStatus,
        preferencesFlow,
        swipeFlow,
        _localState,
    ) { session, proStatus, prefs, (swipeStartToEnd, swipeEndToStart), local ->
        SettingsUiState(
            isDemo = session.isDemo,
            isPro = proStatus.isPro,
            accent = prefs.accent.shownFor(proStatus),
            appLockEnabled = prefs.appLockEnabled,
            widgetShowAddresses = prefs.widgetShowAddresses,
            swipeStartToEnd = swipeStartToEnd,
            swipeEndToStart = swipeEndToStart,
            crashReportingEnabled = prefs.crashReportingEnabled,
            quickMaskNotificationsEnabled = local.quickMaskNotificationsEnabled,
            selectedLanguage = prefs.selectedLanguage,
            showExportConfirmation = local.showExportConfirmation,
            exportInFlight = local.exportInFlight,
            pendingNotificationRationale = local.pendingNotificationRationale,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            isDemo = sessionRepository.session.value.isDemo,
            isPro = proRepository.proStatus.value.isPro,
            quickMaskNotificationsEnabled = notificationStatusProvider.currentStatus().canPost,
        ),
    )

    fun onAction(action: SettingsAction) {
        when (action) {
            SettingsAction.ExitDemoMode -> signOut(SettingsEvent.GoToSignIn)
            SettingsAction.SignOut -> signOut(SettingsEvent.LoggedOut)
            SettingsAction.OpenPro -> onProRowClick()
            is SettingsAction.SelectAccent -> onAccentSelected(action.accent)
            SettingsAction.UnlockColors -> hasPro(ProFeature.ACCENT)
            is SettingsAction.ToggleAppLock -> onAppLockToggled(action.enabled)
            is SettingsAction.ToggleCrashReporting -> onCrashReportingToggled(action.enabled)
            SettingsAction.RequestExport -> onExportClick()
            SettingsAction.ConfirmExport -> onExportConfirmed()
            SettingsAction.DismissExportConfirmation -> onExportConfirmationDismissed()
            is SettingsAction.SelectLanguage -> onLanguageSelected(action.language)
            is SettingsAction.ToggleWidgetShowAddresses -> onWidgetShowAddressesToggled(action.show)
            is SettingsAction.SelectSwipeStartToEnd -> onSwipeStartToEndSelected(action.action)
            is SettingsAction.SelectSwipeEndToStart -> onSwipeEndToStartSelected(action.action)
            is SettingsAction.QuickMaskNotificationsClicked ->
                onQuickMaskNotificationsClick(action.shouldShowRationale)
            is SettingsAction.QuickAccessPinned -> onQuickAccessPinned(action.shouldShowRationale)
            SettingsAction.ConfirmNotificationRationale -> onNotificationRationaleConfirmed()
            SettingsAction.DismissNotificationRationale -> onNotificationRationaleDismissed()
            SettingsAction.RefreshQuickMaskNotifications -> refreshQuickMaskNotifications()
            SettingsAction.NotificationPermissionLaunched -> onNotificationPermissionLaunched()
            SettingsAction.NotificationPermissionResult -> refreshQuickMaskNotifications()
            SettingsAction.NavigateBack,
            is SettingsAction.AddQuickSettingsTile,
            is SettingsAction.AddCustomMaskTile,
            is SettingsAction.PinShortcut,
            is SettingsAction.PinCustomMaskShortcut,
            is SettingsAction.PinWidget,
            -> Unit
        }
    }

    private fun onWidgetShowAddressesToggled(show: Boolean) {
        if (uiState.value.appLockEnabled != false) return
        viewModelScope.launch(QuietWriteFailure) { widgetSetting.setShowAddresses(show) }
    }

    private fun onSwipeStartToEndSelected(action: SwipeAction) {
        viewModelScope.launch(QuietWriteFailure) { swipeActionSetting.setSwipeStartToEnd(action) }
    }

    private fun onSwipeEndToStartSelected(action: SwipeAction) {
        viewModelScope.launch(QuietWriteFailure) { swipeActionSetting.setSwipeEndToStart(action) }
    }

    private fun refreshQuickMaskNotifications() {
        _localState.update {
            it.copy(quickMaskNotificationsEnabled = notificationStatusProvider.currentStatus().canPost)
        }
    }

    private fun onQuickMaskNotificationsClick(shouldShowRationale: Boolean) {
        if (sessionRepository.session.value.isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _localState.update { it.copy(quickMaskNotificationsEnabled = status.canPost) }
            val alreadyAsked = runSuspendCatching { notificationPromptSetting.notificationPromptShown() }
                .getOrDefault(true)
            val sdkInt = if (status.requiresRuntimePermission) {
                QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
            } else {
                QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK - 1
            }
            when (
                QuickMaskPolicy.resolveSettingsNotificationAction(
                    sdkInt = sdkInt,
                    canPost = status.canPost,
                    postPermissionGranted = status.postPermissionGranted,
                    alreadyAsked = alreadyAsked,
                    shouldShowRationale = shouldShowRationale,
                )
            ) {
                QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION -> {
                    _localState.update {
                        it.copy(pendingNotificationRationale = NotificationRationaleAction.REQUEST_PERMISSION)
                    }
                }
                QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS -> {
                    _events.send(SettingsEvent.OpenNotificationSettings)
                }
            }
        }
    }

    private fun onQuickAccessPinned(shouldShowRationale: Boolean) {
        val isDemo = sessionRepository.session.value.isDemo
        if (isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _localState.update { it.copy(quickMaskNotificationsEnabled = status.canPost) }
            val sdkInt = if (status.requiresRuntimePermission) {
                QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
            } else {
                QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK - 1
            }
            if (
                !QuickMaskPolicy.shouldOfferPostPinNotificationRationale(
                    sdkInt = sdkInt,
                    canPost = status.canPost,
                    postPermissionGranted = status.postPermissionGranted,
                    demoMode = isDemo,
                )
            ) {
                return@launch
            }
            val alreadyAsked = runSuspendCatching { notificationPromptSetting.notificationPromptShown() }
                .getOrDefault(true)
            val action = when (
                QuickMaskPolicy.resolveSettingsNotificationAction(
                    sdkInt = sdkInt,
                    canPost = status.canPost,
                    postPermissionGranted = status.postPermissionGranted,
                    alreadyAsked = alreadyAsked,
                    shouldShowRationale = shouldShowRationale,
                )
            ) {
                QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION ->
                    NotificationRationaleAction.REQUEST_PERMISSION
                QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS ->
                    NotificationRationaleAction.OPEN_SETTINGS
            }
            _localState.update { it.copy(pendingNotificationRationale = action) }
        }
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

    private fun onNotificationRationaleDismissed() {
        _localState.update { it.copy(pendingNotificationRationale = null) }
    }

    private fun onNotificationPermissionLaunched() {
        viewModelScope.launch(QuietWriteFailure) {
            notificationPromptSetting.setNotificationPromptShown(true)
        }
    }

    private fun onCrashReportingToggled(enabled: Boolean) {
        viewModelScope.launch(QuietWriteFailure) {
            crashReportingSetting.setEnabled(enabled)
        }
    }

    private fun onLanguageSelected(language: Language?) {
        viewModelScope.launch(QuietWriteFailure) {
            languageSetting.set(language)
        }
    }

    /** Logout and demo exit share one sign-out: a double tap must not run two. Main thread only. */
    private var signOutInFlight = false

    private fun signOut(done: SettingsEvent) {
        if (signOutInFlight) return
        signOutInFlight = true
        viewModelScope.launch(QuietWriteFailure) {
            try {
                sessionRepository.signOut()
                _events.send(done)
            } finally {
                signOutInFlight = false
            }
        }
    }

    private fun onProRowClick() {
        viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = PRO_SOURCE_SETTINGS)) }
    }

    private fun hasPro(feature: ProFeature): Boolean {
        if (proRepository.proStatus.value.isPro) return true
        analytics.track(MonetizationEvent.PREMIUM_FEATURE_TAPPED, source = feature.source)
        viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = feature.source)) }
        return false
    }

    private fun onAccentSelected(accent: Accent) {
        // The picker locks Pro seeds, so a tap on one never reaches here without Pro.
        if (accent.isLockedFor(proRepository.proStatus.value.isPro)) return
        viewModelScope.launch(QuietWriteFailure) { accentSetting.setAccent(accent) }
    }

    private fun onAppLockToggled(enabled: Boolean) {
        if (enabled && !hasPro(ProFeature.APP_LOCK)) return
        viewModelScope.launch(QuietWriteFailure) { appLockSetting.setAppLockEnabled(enabled) }
    }

    private fun onExportClick() {
        if (!hasPro(ProFeature.EXPORT)) return
        if (_localState.value.exportInFlight) return
        _localState.update { it.copy(showExportConfirmation = true) }
    }

    private fun onExportConfirmationDismissed() {
        _localState.update { it.copy(showExportConfirmation = false) }
    }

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
                    ExportOutcome.WriteFailed -> _events.send(
                        SettingsEvent.ExportFailed(R.string.settings_export_failed_write),
                    )
                    ExportOutcome.Cancelled -> Unit // signed out meanwhile: no share sheet, no error
                    is ExportOutcome.FetchFailed -> _events.send(
                        SettingsEvent.ExportFailed(
                            UiErrors.messageRes(outcome.error, R.string.settings_export_failed),
                        ),
                    )
                }
            } finally {
                _localState.update { it.copy(exportInFlight = false) }
            }
        }
    }
}
