package com.fastmask

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.fastmask.core.runSuspendCatching
import com.fastmask.data.crash.CrashReporting
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.LanguageSettings
import com.fastmask.domain.repository.WidgetPreviewStore
import com.fastmask.search.SystemSearchIndexUpdater
import com.fastmask.ui.widget.FastMaskWidgetUpdater
import com.fastmask.ui.widget.registerFastMaskWidgetPreviews
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class FastMaskApplication : Application(), Configuration.Provider {

    /**
     * A SupervisorJob alone does not stop an uncaught exception from reaching
     * the thread's default handler, which kills the process — during
     * `onCreate`, so before the app draws anything. The handler is what
     * actually makes these startup jobs non-fatal.
     */
    private val startupErrorHandler = CoroutineExceptionHandler { _, error ->
        if (BuildConfig.DEBUG) {
            Log.w("FastMask", "Startup task failed", error)
        }
    }

    private val startupScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + startupErrorHandler)

    @Inject
    lateinit var crashReporting: CrashReporting

    @Inject
    lateinit var exportCache: ExportCache

    @Inject
    lateinit var languageSettings: LanguageSettings

    @Inject
    lateinit var widgetUpdater: FastMaskWidgetUpdater

    @Inject
    lateinit var systemSearchIndexUpdater: SystemSearchIndexUpdater

    @Inject
    lateinit var widgetPreviewStore: WidgetPreviewStore

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        applyCrashReportingPreference()
        restoreSavedLanguage()
        pruneExpiredExports()
        widgetUpdater.startObserving()
        systemSearchIndexUpdater.startObserving()
        registerWidgetPreviews()
    }

    /**
     * The CSV export is the only unencrypted copy of the user's full mask list on
     * disk and must age out after an hour; a cold start is an independent trigger
     * that costs one directory listing.
     */
    private fun pruneExpiredExports() {
        startupScope.launch {
            exportCache.pruneExpired()
        }
    }

    private fun applyCrashReportingPreference() {
        startupScope.launch {
            crashReporting.applyAtStartup()
        }
    }

    private fun restoreSavedLanguage() {
        startupScope.launch {
            runSuspendCatching { languageSettings.restore() }.onFailure { e ->
                if (BuildConfig.DEBUG) {
                    Log.w("FastMask", "Failed to restore saved language", e)
                }
            }
        }
    }

    private fun registerWidgetPreviews() {
        startupScope.launch {
            registerFastMaskWidgetPreviews(
                context = this@FastMaskApplication,
                store = widgetPreviewStore,
            )
        }
    }
}
