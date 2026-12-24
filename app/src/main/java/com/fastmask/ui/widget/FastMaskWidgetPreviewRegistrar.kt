package com.fastmask.ui.widget

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import com.fastmask.BuildConfig
import com.fastmask.core.runSuspendCatching

/**
 * Registers generated Glance widget previews on Android 15+ (API 35+).
 *
 * Below API 35, launchers fall back to `android:previewLayout` (API 31–34) and
 * `android:previewImage` (API 26–30) declared in `fastmask_widget_info.xml`.
 * Failures (such as launcher rate-limiting or rejection) are caught and logged
 * in debug builds so startup is never disrupted.
 */
internal suspend fun registerFastMaskWidgetPreviews(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT,
    setWidgetPreviews: suspend () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            GlanceAppWidgetManager(context).setWidgetPreviews(FastMaskWidgetReceiver::class)
        }
    },
): Boolean {
    if (sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
    return runSuspendCatching {
        setWidgetPreviews()
    }.onFailure { error ->
        if (BuildConfig.DEBUG) {
            Log.w("FastMask", "Failed to register widget previews", error)
        }
    }.isSuccess
}
