package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.domain.analytics.MonetizationAnalytics
import com.fastmask.domain.analytics.MonetizationEvent
import com.fastmask.domain.crash.CrashReportingSetting
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.ProFeature
import com.fastmask.ui.pro.PRO_SOURCE_SETTINGS
import com.fastmask.domain.model.ProStatus
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.ProRepository
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.core.QuietWriteFailure
import com.fastmask.core.runSuspendCatching
import com.fastmask.quickmask.QuickMaskPolicy
import com.fastmask.ui.common.UiErrors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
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
    private val watchSettings: WatchSettings,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val watchedMaskSyncScheduler: WatchedMaskSyncScheduler,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _events = Channel<SettingsEvent>(Channel.BUFFERED)
    val events: Flow<SettingsEvent> = _events.receiveAsFlow()

    val session: StateFlow<Session> = sessionRepository.session

    val proStatus: StateFlow<ProStatus> = proRepository.proStatus

    val accent: StateFlow<Accent> = accentSetting.accent.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = Accent.DEFAULT,
    )

    /** Null until DataStore emits, so an armed lock never flashes OFF on the first frame. */
    val appLockEnabled: StateFlow<Boolean?> = appLockSetting.appLockEnabled.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )

    /** Null until DataStore emits, so the switch never flashes the wrong position. */
    val widgetShowAddresses: StateFlow<Boolean?> = widgetSetting.showAddresses.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null,
    )

    fun onWidgetShowAddressesToggled(show: Boolean) {
        viewModelScope.launch(QuietWriteFailure) { widgetSetting.setShowAddresses(show) }
    }

    val swipeStartToEnd: StateFlow<SwipeAction> = swipeActionSetting.swipeStartToEnd.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SwipeAction.DEFAULT_START_TO_END,
    )

    val swipeEndToStart: StateFlow<SwipeAction> = swipeActionSetting.swipeEndToStart.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SwipeAction.DEFAULT_END_TO_START,
    )

    fun onSwipeStartToEndSelected(action: SwipeAction) {
        viewModelScope.launch(QuietWriteFailure) { swipeActionSetting.setSwipeStartToEnd(action) }
    }

    fun onSwipeEndToStartSelected(action: SwipeAction) {
        viewModelScope.launch(QuietWriteFailure) { swipeActionSetting.setSwipeEndToStart(action) }
    }

    val watchInterval: StateFlow<WatchInterval> = watchSettings.checkInterval.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = WatchInterval.DEFAULT,
    )

    val watchedCount: StateFlow<Int> = watchedMasksRepository.watchedIds
        .map { it.size }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0,
        )

    fun onWatchIntervalSelected(interval: WatchInterval) {
        viewModelScope.launch(QuietWriteFailure) {
            watchSettings.setCheckInterval(interval)
            if (session.value == Session.ACCOUNT && watchedMasksRepository.currentWatermarks().isNotEmpty()) {
                watchedMaskSyncScheduler.schedule(interval)
            }
        }
    }

    /** Null until DataStore emits, so an opted-out user never sees the switch ON on the first frame. */
    val crashReportingEnabled: StateFlow<Boolean?> =
        crashReportingSetting.enabled.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    private val _quickMaskNotificationsEnabled =
        MutableStateFlow(notificationStatusProvider.currentStatus().canPost)
    val quickMaskNotificationsEnabled: StateFlow<Boolean> =
        _quickMaskNotificationsEnabled.asStateFlow()

    fun refreshQuickMaskNotifications() {
        _quickMaskNotificationsEnabled.value = notificationStatusProvider.currentStatus().canPost
    }

    fun onQuickMaskNotificationsClick(shouldShowRationale: Boolean) {
        if (session.value.isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _quickMaskNotificationsEnabled.value = status.canPost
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
                    _uiState.update {
                        it.copy(pendingNotificationRationale = NotificationRationaleAction.REQUEST_PERMISSION)
                    }
                }
                QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS -> {
                    _events.send(SettingsEvent.OpenNotificationSettings)
                }
            }
        }
    }

    fun onQuickAccessPinned(shouldShowRationale: Boolean) {
        if (session.value.isDemo) return
        viewModelScope.launch {
            val status = notificationStatusProvider.currentStatus()
            _quickMaskNotificationsEnabled.value = status.canPost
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
                    demoMode = session.value.isDemo,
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
            _uiState.update { it.copy(pendingNotificationRationale = action) }
        }
    }

    fun onNotificationRationaleConfirmed() {
        val action = _uiState.value.pendingNotificationRationale ?: return
        _uiState.update { it.copy(pendingNotificationRationale = null) }
        viewModelScope.launch {
            when (action) {
                NotificationRationaleAction.REQUEST_PERMISSION ->
                    _events.send(SettingsEvent.RequestNotificationPermission)
                NotificationRationaleAction.OPEN_SETTINGS ->
                    _events.send(SettingsEvent.OpenNotificationSettings)
            }
        }
    }

    fun onNotificationRationaleDismissed() {
        _uiState.update { it.copy(pendingNotificationRationale = null) }
    }

    fun onNotificationPermissionLaunched() {
        viewModelScope.launch(QuietWriteFailure) {
            notificationPromptSetting.setNotificationPromptShown(true)
        }
    }

    fun onNotificationPermissionResult() {
        refreshQuickMaskNotifications()
    }

    fun onCrashReportingToggled(enabled: Boolean) {
        viewModelScope.launch(QuietWriteFailure) {
            crashReportingSetting.setEnabled(enabled)
        }
    }

    init {
        loadCurrentLanguage()
    }

    private fun loadCurrentLanguage() {
        viewModelScope.launch {
            languageSetting.language.collect { language ->
                _uiState.update { it.copy(selectedLanguage = language) }
            }
        }
    }

    fun onLanguageSelected(language: Language?) {
        viewModelScope.launch(QuietWriteFailure) {
            languageSetting.set(language)
            _uiState.update { it.copy(selectedLanguage = language) }
        }
    }

    /** Logout and demo exit share one sign-out: a double tap must not run two. Main thread only. */
    private var signOutInFlight = false

    fun logout() = signOut(SettingsEvent.LoggedOut)

    fun exitDemoMode() = signOut(SettingsEvent.GoToSignIn)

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

    fun onProRowClick() {
        viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = PRO_SOURCE_SETTINGS)) }
    }

    private fun hasPro(feature: ProFeature): Boolean {
        if (proStatus.value.isPro) return true
        analytics.track(MonetizationEvent.PREMIUM_FEATURE_TAPPED, source = feature.source)
        viewModelScope.launch { _events.send(SettingsEvent.OpenPro(source = feature.source)) }
        return false
    }

    fun onAccentClick() {
        hasPro(ProFeature.ACCENT)
    }

    fun onAccentSelected(accent: Accent) {
        // The picker locks Pro seeds, so a tap on one never reaches here without Pro.
        if (accent.isLockedFor(proStatus.value.isPro)) return
        viewModelScope.launch(QuietWriteFailure) { accentSetting.setAccent(accent) }
    }

    fun onAppLockToggled(enabled: Boolean) {
        if (enabled && !hasPro(ProFeature.APP_LOCK)) return
        viewModelScope.launch(QuietWriteFailure) { appLockSetting.setAppLockEnabled(enabled) }
    }

    fun onExportClick() {
        if (!hasPro(ProFeature.EXPORT)) return
        if (_uiState.value.exportInFlight) return
        _uiState.update { it.copy(showExportConfirmation = true) }
    }

    fun onExportConfirmationDismissed() {
        _uiState.update { it.copy(showExportConfirmation = false) }
    }

    fun onExportConfirmed() {
        if (!_uiState.value.showExportConfirmation) return
        _uiState.update { it.copy(showExportConfirmation = false) }

        // Entitlement can change while the confirmation dialog is open. Do not
        // let a stale Pro snapshot bypass the same gate as the original tap.
        if (!hasPro(ProFeature.EXPORT)) return

        if (_uiState.value.exportInFlight) return
        _uiState.update { it.copy(exportInFlight = true) }
        viewModelScope.launch {
            // finally: a throw or cancellation inside export must not leave the row spinning for good.
            try {
                val outcome = maskExporter.export { maskedEmailRepository.getMaskedEmails() }
                when (outcome) {
                    is ExportOutcome.Written -> _events.send(SettingsEvent.ShareCsv(outcome.file))
                    ExportOutcome.WriteFailed -> _events.send(
                        SettingsEvent.ExportFailed(R.string.settings_export_failed_write)
                    )
                    ExportOutcome.Cancelled -> Unit // signed out meanwhile: no share sheet, no error
                    is ExportOutcome.FetchFailed -> _events.send(
                        SettingsEvent.ExportFailed(
                            UiErrors.messageRes(outcome.error, R.string.settings_export_failed)
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(exportInFlight = false) }
            }
        }
    }
}

enum class NotificationRationaleAction {
    REQUEST_PERMISSION,
    OPEN_SETTINGS,
}

data class SettingsUiState(
    val selectedLanguage: Language? = null,
    val showExportConfirmation: Boolean = false,
    val exportInFlight: Boolean = false,
    val pendingNotificationRationale: NotificationRationaleAction? = null,
)

sealed class SettingsEvent {
    data object LoggedOut : SettingsEvent()
    data object GoToSignIn : SettingsEvent()
    data class OpenPro(val source: String) : SettingsEvent()
    data class ShareCsv(val file: File) : SettingsEvent()

    data class ExportFailed(@StringRes val messageRes: Int) : SettingsEvent()
    data object RequestNotificationPermission : SettingsEvent()
    data object OpenNotificationSettings : SettingsEvent()
}
