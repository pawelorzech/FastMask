package com.fastmask.ui.widget

import android.content.Context
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.quickmask.QuickMaskRunner
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface FastMaskWidgetEntryPoint {
    fun appLockSetting(): AppLockSetting
    fun sessionRepository(): SessionRepository
    fun maskedEmailRepository(): MaskedEmailRepository
    fun widgetSetting(): WidgetSetting
    fun quickMaskRunner(): QuickMaskRunner
    fun widgetStateLoader(): FastMaskWidgetStateLoader
    fun widgetUpdater(): FastMaskWidgetUpdater
}

internal fun widgetEntryPoint(context: Context): FastMaskWidgetEntryPoint =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        FastMaskWidgetEntryPoint::class.java,
    )
