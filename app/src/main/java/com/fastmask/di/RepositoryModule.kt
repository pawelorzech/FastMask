package com.fastmask.di

import com.fastmask.backup.AutoBackupEngine
import com.fastmask.backup.AutoBackupNotifier
import com.fastmask.backup.WorkManagerAutoBackupScheduler
import com.fastmask.data.backup.SettingsBackupRepositoryImpl
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.AutoBackupPassphraseStoreImpl
import com.fastmask.data.local.AutoBackupSettingsStore
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.LanguageSettings
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.local.SystemNotificationStatusProvider
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.repository.PinnedMasksRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupRunner
import com.fastmask.domain.repository.AutoBackupScheduler
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.QuickMaskNotificationCleaner
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.ThemeModeSetting
import com.fastmask.domain.repository.WatchSettings
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.domain.repository.WidgetPreviewStore
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.QuickMaskNotifier
import com.fastmask.watch.WatchedMaskNotifier
import com.fastmask.watch.WorkManagerWatchedMaskSyncScheduler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    abstract fun bindSessionRepository(impl: SessionRepositoryImpl): SessionRepository

    @Binds
    abstract fun bindAppLockSetting(impl: AppLockStore): AppLockSetting

    @Binds
    abstract fun bindAccentSetting(impl: SettingsDataStore): AccentSetting

    @Binds
    abstract fun bindThemeModeSetting(impl: SettingsDataStore): ThemeModeSetting

    @Binds
    abstract fun bindNotificationPromptSetting(impl: SettingsDataStore): NotificationPromptSetting

    @Binds
    abstract fun bindNotificationStatusProvider(impl: SystemNotificationStatusProvider): NotificationStatusProvider

    @Binds
    abstract fun bindMaskSortSetting(impl: SettingsDataStore): MaskSortSetting

    @Binds
    abstract fun bindWidgetSetting(impl: SettingsDataStore): WidgetSetting

    @Binds
    abstract fun bindWidgetPreviewStore(impl: SettingsDataStore): WidgetPreviewStore

    @Binds
    abstract fun bindSwipeActionSetting(impl: SettingsDataStore): SwipeActionSetting

    @Binds
    abstract fun bindWatchSettings(impl: SettingsDataStore): WatchSettings

    @Binds
    abstract fun bindLanguageSetting(impl: LanguageSettings): LanguageSetting

    @Binds
    abstract fun bindMaskExporter(impl: ExportCache): MaskExporter

    @Binds
    abstract fun bindMaskedEmailRepository(impl: MaskedEmailRepositoryDispatcher): MaskedEmailRepository

    @Binds
    abstract fun bindPinnedMasksRepository(impl: PinnedMasksRepositoryImpl): PinnedMasksRepository

    @Binds
    abstract fun bindWatchedMasksRepository(impl: WatchedMasksRepositoryImpl): WatchedMasksRepository

    @Binds
    abstract fun bindWatchedMaskSyncScheduler(impl: WorkManagerWatchedMaskSyncScheduler): WatchedMaskSyncScheduler

    @Binds
    abstract fun bindWatchedMaskAlertNotifier(impl: WatchedMaskNotifier): WatchedMaskAlertNotifier

    @Binds
    abstract fun bindQuickMaskNotificationCleaner(impl: QuickMaskNotifier): QuickMaskNotificationCleaner

    @Binds
    abstract fun bindSettingsBackupRepository(impl: SettingsBackupRepositoryImpl): SettingsBackupRepository

    @Binds
    abstract fun bindAutoBackupSettingsRepository(impl: AutoBackupSettingsStore): AutoBackupSettingsRepository

    @Binds
    abstract fun bindAutoBackupPassphraseStore(impl: AutoBackupPassphraseStoreImpl): AutoBackupPassphraseStore

    @Binds
    abstract fun bindAutoBackupScheduler(impl: WorkManagerAutoBackupScheduler): AutoBackupScheduler

    @Binds
    abstract fun bindAutoBackupAlertNotifier(impl: AutoBackupNotifier): AutoBackupAlertNotifier

    @Binds
    abstract fun bindAutoBackupRunner(impl: AutoBackupEngine): AutoBackupRunner
}
