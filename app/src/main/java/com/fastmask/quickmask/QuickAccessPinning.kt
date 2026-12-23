package com.fastmask.quickmask

import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.fastmask.R

internal enum class TileAddResult {
    ADDED,
    ALREADY_ADDED,
    CANCELLED,
    UNSUPPORTED,
    FAILED,
}

internal enum class ShortcutPinResult {
    REQUESTED,
    UNSUPPORTED,
}

internal enum class WidgetPinResult {
    REQUESTED,
    UNSUPPORTED,
}

/**
 * Platform entry points for pinning FastMask's Quick Settings tile and
 * `quick_mask` launcher shortcut from Settings.
 *
 * Keeps [QuickMaskActivity] unexported (`android:exported="false"`): pinned
 * shortcuts on API 26+ are launched by the system via `LauncherApps#startShortcut`
 * as the publishing package, never by arbitrary third-party apps.
 */
internal object QuickAccessPinning {

    const val QUICK_MASK_SHORTCUT_ID: String = "quick_mask"
    const val CUSTOM_MASK_SHORTCUT_ID: String = "custom_mask"

    fun canRequestAddTile(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU

    fun requestAddQuickSettingsTile(
        context: Context,
        onResult: (TileAddResult) -> Unit,
    ) = requestAddTile(
        context = context,
        serviceClass = QuickMaskTileService::class.java,
        labelRes = R.string.quick_mask_tile_label,
        iconRes = R.drawable.ic_quick_mask,
        onResult = onResult,
    )

    fun requestAddCustomMaskTile(
        context: Context,
        onResult: (TileAddResult) -> Unit,
    ) = requestAddTile(
        context = context,
        serviceClass = CustomMaskTileService::class.java,
        labelRes = R.string.custom_mask_tile_label,
        iconRes = R.drawable.ic_custom_mask,
        onResult = onResult,
    )

    private fun requestAddTile(
        context: Context,
        serviceClass: Class<*>,
        labelRes: Int,
        iconRes: Int,
        onResult: (TileAddResult) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult(TileAddResult.UNSUPPORTED)
            return
        }
        val statusBarManager = context.getSystemService(StatusBarManager::class.java)
        if (statusBarManager == null) {
            onResult(TileAddResult.UNSUPPORTED)
            return
        }
        val launched = runCatching {
            statusBarManager.requestAddTileService(
                ComponentName(context, serviceClass),
                context.getString(labelRes),
                Icon.createWithResource(context, iconRes),
                ContextCompat.getMainExecutor(context),
            ) { resultCode ->
                val result = when (resultCode) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> TileAddResult.ADDED
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> TileAddResult.ALREADY_ADDED
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> TileAddResult.CANCELLED
                    else -> TileAddResult.FAILED
                }
                onResult(result)
            }
        }.isSuccess
        if (!launched) {
            onResult(TileAddResult.FAILED)
        }
    }

    fun isPinShortcutSupported(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
            .getOrDefault(false)

    fun buildQuickMaskShortcut(context: Context): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, QUICK_MASK_SHORTCUT_ID)
            .setShortLabel(context.getString(R.string.shortcut_quick_mask_short))
            .setLongLabel(context.getString(R.string.shortcut_quick_mask_long))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_quick_mask))
            .setIntent(
                Intent(ACTION_QUICK_MASK).setClass(context, QuickMaskActivity::class.java),
            )
            .build()

    fun buildCustomMaskShortcut(context: Context): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(context, CUSTOM_MASK_SHORTCUT_ID)
            .setShortLabel(context.getString(R.string.shortcut_custom_mask_short))
            .setLongLabel(context.getString(R.string.shortcut_custom_mask_long))
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_shortcut_custom_mask))
            .setIntent(
                Intent(ACTION_CUSTOM_MASK).setClass(context, QuickMaskActivity::class.java),
            )
            .build()

    fun requestPinQuickMaskShortcut(context: Context): ShortcutPinResult =
        requestPinShortcut(context, buildQuickMaskShortcut(context))

    fun requestPinCustomMaskShortcut(context: Context): ShortcutPinResult =
        requestPinShortcut(context, buildCustomMaskShortcut(context))

    private fun requestPinShortcut(
        context: Context,
        shortcut: ShortcutInfoCompat,
    ): ShortcutPinResult {
        if (!isPinShortcutSupported(context)) return ShortcutPinResult.UNSUPPORTED
        val requested = runCatching {
            ShortcutManagerCompat.requestPinShortcut(
                context,
                shortcut,
                null,
            )
        }.getOrDefault(false)
        return if (requested) ShortcutPinResult.REQUESTED else ShortcutPinResult.UNSUPPORTED
    }

    fun isPinWidgetSupported(context: Context): Boolean =
        runCatching {
            AppWidgetManager.getInstance(context)?.isRequestPinAppWidgetSupported == true
        }.getOrDefault(false)

    fun requestPinWidget(context: Context, provider: ComponentName): WidgetPinResult {
        if (!isPinWidgetSupported(context)) return WidgetPinResult.UNSUPPORTED
        val requested = runCatching {
            AppWidgetManager.getInstance(context)?.requestPinAppWidget(provider, null, null) == true
        }.getOrDefault(false)
        return if (requested) WidgetPinResult.REQUESTED else WidgetPinResult.UNSUPPORTED
    }
}
