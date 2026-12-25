package com.fastmask.ui.widget

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.fastmask.BuildConfig
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.WidgetPreviewStore
import java.util.Locale

internal fun widgetPreviewFingerprint(
    versionCode: Int,
    localeTags: String,
): String = "$versionCode|${localeTags.trim()}"

internal fun currentWidgetPreviewLocaleTags(context: Context): String {
    val locales = context.resources.configuration.locales
    if (!locales.isEmpty) {
        return locales.toLanguageTags()
    }
    return Locale.getDefault().toLanguageTag()
}

/**
 * Registers generated Glance widget previews on Android 15+ (API 35+).
 *
 * Below API 35, launchers fall back to `android:previewLayout` (API 31–34) and
 * `android:previewImage` (API 26–30) declared in `fastmask_widget_info.xml`, so
 * older versions return early without touching persistence or registration.
 *
 * On API 35+, registration is guarded by a persisted `(versionCode, localeTags)`
 * fingerprint so steady-state cold starts skip Glance composition and Binder IPC
 * until the app version or active locale changes. Non-cancellation cache read
 * failures are treated as misses so transient DataStore errors do not block OS
 * preview registration, registration failures (such as launcher rate-limiting or
 * rejection) are caught without saving the fingerprint so the next cold start
 * retries cleanly, and cache write failures after a successful registration are
 * isolated so they do not mask registration success.
 */
internal suspend fun registerFastMaskWidgetPreviews(
    context: Context,
    store: WidgetPreviewStore,
    sdkInt: Int = Build.VERSION.SDK_INT,
    versionCode: Int = BuildConfig.VERSION_CODE,
    localeTags: () -> String = { currentWidgetPreviewLocaleTags(context) },
    setWidgetPreviews: suspend () -> Boolean = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            GlanceAppWidgetManager(context).setWidgetPreviews(FastMaskWidgetReceiver::class) ==
                GlanceAppWidgetManager.SET_WIDGET_PREVIEWS_RESULT_SUCCESS
        } else {
            false
        }
    },
): Boolean {
    if (sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false

    val fingerprint = widgetPreviewFingerprint(
        versionCode = versionCode,
        localeTags = localeTags(),
    )
    val storedFingerprint = runSuspendCatching {
        store.widgetPreviewFingerprint()
    }.onFailure { error ->
        if (BuildConfig.DEBUG) {
            Log.w("FastMask", "Failed to read widget preview fingerprint", error)
        }
    }.getOrNull()

    if (storedFingerprint == fingerprint) {
        return false
    }

    val registered = runSuspendCatching {
        setWidgetPreviews()
    }.onFailure { error ->
        if (BuildConfig.DEBUG) {
            Log.w("FastMask", "Failed to register widget previews", error)
        }
    }.getOrDefault(false)

    if (registered) {
        runSuspendCatching {
            store.setWidgetPreviewFingerprint(fingerprint)
        }.onFailure { error ->
            if (BuildConfig.DEBUG) {
                Log.w("FastMask", "Failed to save widget preview fingerprint", error)
            }
        }
    }

    return registered
}
