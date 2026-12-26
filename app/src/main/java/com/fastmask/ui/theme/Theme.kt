package com.fastmask.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.fastmask.domain.model.Accent

val LocalDarkTheme: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

@Composable
fun FastMaskTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: Accent = Accent.DEFAULT,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val targetScheme = accent.seedScheme(darkTheme)
        ?: when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            else -> if (darkTheme) AmberDark else AmberLight
        }
    val motionScheme = MotionScheme.expressive()
    // No cross-fade of 35 colour roles: an accent or light/dark change is rare and takes effect at once.
    val colorScheme = targetScheme
    val reducedMotion = rememberSystemMotionReduced()

    CompositionLocalProvider(
        LocalReducedMotion provides reducedMotion,
        LocalDarkTheme provides darkTheme,
    ) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            motionScheme = motionScheme,
            typography = Typography,
            content = content,
        )
    }
}
