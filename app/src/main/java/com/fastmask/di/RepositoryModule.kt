package com.fastmask.di

import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.LanguageSettings
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.local.SystemNotificationStatusProvider
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.repository.PinnedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatusProvider
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WidgetSetting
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
    abstract fun bindNotificationPromptSetting(impl: SettingsDataStore): NotificationPromptSetting

    @Binds
    abstract fun bindNotificationStatusProvider(impl: SystemNotificationStatusProvider): NotificationStatusProvider

    @Binds
    abstract fun bindMaskSortSetting(impl: SettingsDataStore): MaskSortSetting

    @Binds
    abstract fun bindWidgetSetting(impl: SettingsDataStore): WidgetSetting

    @Binds
    abstract fun bindSwipeActionSetting(impl: SettingsDataStore): SwipeActionSetting

    @Binds
    abstract fun bindLanguageSetting(impl: LanguageSettings): LanguageSetting

    @Binds
    abstract fun bindMaskExporter(impl: ExportCache): MaskExporter

    @Binds
    abstract fun bindMaskedEmailRepository(impl: MaskedEmailRepositoryDispatcher): MaskedEmailRepository

    @Binds
    abstract fun bindPinnedMasksRepository(impl: PinnedMasksRepositoryImpl): PinnedMasksRepository
}
