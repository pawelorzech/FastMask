package com.fastmask.di

import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.EncryptedJmapSessionStore
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.JmapSessionStore
import com.fastmask.data.local.LanguageSettings
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.domain.repository.AccentSetting
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.LanguageSetting
import com.fastmask.domain.repository.MaskExporter
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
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
    abstract fun bindLanguageSetting(impl: LanguageSettings): LanguageSetting

    @Binds
    abstract fun bindMaskExporter(impl: ExportCache): MaskExporter

    @Binds
    abstract fun bindMaskedEmailRepository(impl: MaskedEmailRepositoryDispatcher): MaskedEmailRepository

    @Binds
    abstract fun bindJmapSessionStore(impl: EncryptedJmapSessionStore): JmapSessionStore
}
