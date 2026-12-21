package com.fastmask.di

import android.content.Context
import android.util.Log
import com.fastmask.BuildConfig
import com.fastmask.data.crash.CompositeCrashReporter
import com.fastmask.data.crash.CrashReporting
import com.fastmask.data.crash.FirebaseCrashlyticsReporter
import com.fastmask.data.crash.GlitchtipReporter
import com.fastmask.data.crash.crashReportingDataStore
import com.fastmask.domain.crash.CrashReporter
import com.fastmask.domain.crash.CrashReportingSetting
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CrashReportingModule {

    @Provides
    @Singleton
    fun provideCrashReporter(@ApplicationContext context: Context): CrashReporter = CompositeCrashReporter(
        FirebaseCrashlyticsReporter(),
        GlitchtipReporter(context, BuildConfig.GLITCHTIP_DSN),
    )

    @Provides
    @Singleton
    fun provideCrashReporting(
        @ApplicationContext context: Context,
        reporter: CrashReporter,
    ): CrashReporting = CrashReporting(
        dataStore = context.crashReportingDataStore,
        reporter = reporter,
        isDebugBuild = BuildConfig.DEBUG,
        onFailure = { error ->
            if (BuildConfig.DEBUG) {
                Log.w("FastMask", "Failed to apply the crash reporting preference", error)
            }
        },
    )

    @Provides
    @Singleton
    fun provideCrashReportingSetting(impl: CrashReporting): CrashReportingSetting = impl
}
