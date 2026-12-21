package com.fastmask.ui.widget

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.glance.GlanceTheme
import androidx.glance.material3.ColorProviders
import com.fastmask.ui.theme.AmberDark
import com.fastmask.ui.theme.AmberLight

private val AmberWidgetColors = ColorProviders(
    light = AmberLight,
    dark = AmberDark,
)

/**
 * Uses Material You dynamic colors on Android 12+ and FastMask's warm amber
 * fallback tokens on Android 8–11.
 */
@Composable
internal fun FastMaskWidgetTheme(
    sdkInt: Int = Build.VERSION.SDK_INT,
    content: @Composable () -> Unit,
) {
    if (sdkInt >= Build.VERSION_CODES.S) {
        GlanceTheme(content = content)
    } else {
        GlanceTheme(colors = AmberWidgetColors, content = content)
    }
}
