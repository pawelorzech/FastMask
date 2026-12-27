package com.fastmask.ui.settings

import androidx.annotation.StringRes
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.SystemSearchIndexStatus
import com.fastmask.domain.model.ThemeMode
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.NotificationStatus
import java.io.File

enum class NotificationRationaleAction {
    REQUEST_PERMISSION,
    OPEN_SETTINGS,
}

enum class SettingsNotificationStatus {
    ALL_ON,
    QUICK_MASK_ONLY,
    WATCHED_ALERTS_ONLY,
    CHANNELS_OFF,
    APP_OFF,
}

internal fun NotificationStatus.toSettingsNotificationStatus(): SettingsNotificationStatus = when {
    !canPost -> SettingsNotificationStatus.APP_OFF
    quickMaskChannelEnabled && watchChannelEnabled -> SettingsNotificationStatus.ALL_ON
    quickMaskChannelEnabled -> SettingsNotificationStatus.QUICK_MASK_ONLY
    watchChannelEnabled -> SettingsNotificationStatus.WATCHED_ALERTS_ONLY
    else -> SettingsNotificationStatus.CHANNELS_OFF
}

data class BackupRestoreUiState(
    val showBackupPassphraseDialog: Boolean = false,
    val backupInFlight: Boolean = false,
    val restoreInFlight: Boolean = false,
    val restorePassphraseFileName: String? = null,
    @param:StringRes val restorePassphraseErrorRes: Int? = null,
    val restoreDecrypting: Boolean = false,
    val restorePreviewFileName: String? = null,
    val restorePreviewSummary: BackupSummary? = null,
    val restoreSelectedMode: RestoreMode = RestoreMode.MERGE,
    val restoreApplying: Boolean = false,
) {
    val showRestorePassphraseDialog: Boolean
        get() = restorePassphraseFileName != null

    val showRestorePreviewSheet: Boolean
        get() = restorePreviewSummary != null
}

data class SettingsUiState(
    val isDemo: Boolean = false,
    val isPro: Boolean = false,
    val accent: Accent = Accent.DEFAULT,
    val themeMode: ThemeMode = ThemeMode.DEFAULT,
    val appLockEnabled: Boolean? = null,
    val appLockTimeout: AppLockTimeout = AppLockTimeout.DEFAULT,
    val widgetShowAddresses: Boolean? = null,
    val systemSearchEnabled: Boolean? = null,
    val systemSearchStatus: SystemSearchIndexStatus = SystemSearchIndexStatus(),
    val rowTapAction: RowTapAction = RowTapAction.DEFAULT,
    val swipeStartToEnd: SwipeAction = SwipeAction.DEFAULT_START_TO_END,
    val swipeEndToStart: SwipeAction = SwipeAction.DEFAULT_END_TO_START,
    val watchInterval: WatchInterval = WatchInterval.DEFAULT,
    val watchedCount: Int = 0,
    val crashReportingEnabled: Boolean? = null,
    val notificationStatus: SettingsNotificationStatus = SettingsNotificationStatus.ALL_ON,
    val selectedLanguage: Language? = null,
    val showExportConfirmation: Boolean = false,
    val exportInFlight: Boolean = false,
    val pendingNotificationRationale: NotificationRationaleAction? = null,
    val backupRestore: BackupRestoreUiState = BackupRestoreUiState(),
) {
    val showNotificationRationale: Boolean
        get() = pendingNotificationRationale != null
}

internal data class QuickAccessPinningCapabilities(
    val canRequestAddTile: Boolean = true,
    val canPinShortcut: Boolean = true,
    val canPinWidget: Boolean = true,
)

sealed interface SettingsAction {
    data object NavigateBack : SettingsAction
    data object ExitDemoMode : SettingsAction
    data object SignOut : SettingsAction
    data object OpenPro : SettingsAction
    data class SelectAccent(val accent: Accent) : SettingsAction
    data class SelectThemeMode(val mode: ThemeMode) : SettingsAction
    data object UnlockColors : SettingsAction
    data class ToggleAppLock(val enabled: Boolean) : SettingsAction
    data class SelectAppLockTimeout(val timeout: AppLockTimeout) : SettingsAction
    data class ToggleCrashReporting(val enabled: Boolean) : SettingsAction
    data object RequestExport : SettingsAction
    data object ConfirmExport : SettingsAction
    data object DismissExportConfirmation : SettingsAction
    data class SelectLanguage(val language: Language?) : SettingsAction
    data class AddQuickSettingsTile(val onFallbackToManual: () -> Unit) : SettingsAction
    data class AddCustomMaskTile(val onFallbackToManual: () -> Unit) : SettingsAction
    data class PinShortcut(val onFallbackToManual: () -> Unit) : SettingsAction
    data class PinCustomMaskShortcut(val onFallbackToManual: () -> Unit) : SettingsAction
    data class PinWidget(val onFallbackToManual: () -> Unit) : SettingsAction
    data class ToggleWidgetShowAddresses(val show: Boolean) : SettingsAction
    data class ToggleSystemSearch(val enabled: Boolean) : SettingsAction
    data object ReindexSystemSearch : SettingsAction
    data class SelectRowTapAction(val action: RowTapAction) : SettingsAction
    data class SelectSwipeStartToEnd(val action: SwipeAction) : SettingsAction
    data class SelectSwipeEndToStart(val action: SwipeAction) : SettingsAction
    data class SelectWatchInterval(val interval: WatchInterval) : SettingsAction
    data class NotificationsClicked(val shouldShowRationale: Boolean = false) : SettingsAction
    data class QuickAccessPinned(val shouldShowRationale: Boolean = false) : SettingsAction
    data object ConfirmNotificationRationale : SettingsAction
    data object DismissNotificationRationale : SettingsAction
    data object RefreshNotifications : SettingsAction
    data object NotificationPermissionLaunched : SettingsAction
    data object NotificationPermissionResult : SettingsAction
    data object RequestBackup : SettingsAction
    data object DismissBackupPassphraseDialog : SettingsAction
    /** Not a data class so `toString()` never prints the passphrase. */
    class SubmitBackupPassphrase(val passphrase: CharArray) : SettingsAction
    data class BackupDestinationSelected(
        /** Removes the document the picker created, when no backup ended up in it. */
        val discard: suspend (onlyIfEmpty: Boolean) -> Unit = {},
        val writeBytes: suspend (ByteArray) -> Boolean,
    ) : SettingsAction
    data object BackupDestinationCancelled : SettingsAction
    data object RequestRestore : SettingsAction
    data class RestoreFileLoaded(val fileName: String, val bytes: ByteArray) : SettingsAction
    data object RestoreFileReadFailed : SettingsAction
    data object DismissRestorePassphraseDialog : SettingsAction
    /** Not a data class so `toString()` never prints the passphrase. */
    class SubmitRestorePassphrase(val passphrase: CharArray) : SettingsAction
    data class SelectRestoreMode(val mode: RestoreMode) : SettingsAction
    data object ConfirmRestore : SettingsAction
    data object DismissRestorePreview : SettingsAction
}

sealed class SettingsEvent {
    data object LoggedOut : SettingsEvent()
    data object GoToSignIn : SettingsEvent()
    data class OpenPro(val source: String) : SettingsEvent()
    data class ShareCsv(val file: File) : SettingsEvent()
    data class ExportFailed(@param:StringRes val messageRes: Int) : SettingsEvent()
    data object RequestNotificationPermission : SettingsEvent()
    data object OpenNotificationSettings : SettingsEvent()
    data class LaunchCreateBackupFile(val suggestedFileName: String) : SettingsEvent()
    data object LaunchOpenBackupFile : SettingsEvent()
    data class ShowSnackbar(@param:StringRes val messageRes: Int) : SettingsEvent()
}
