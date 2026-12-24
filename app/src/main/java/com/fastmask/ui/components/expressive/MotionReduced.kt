package com.fastmask.ui.components.expressive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal

/**
 * Live reduced-motion state provided at [com.fastmask.ui.theme.FastMaskTheme] from
 * [android.provider.Settings.Global.ANIMATOR_DURATION_SCALE].
 */
val LocalReducedMotion: ProvidableCompositionLocal<Boolean> =
    com.fastmask.ui.theme.LocalReducedMotion

/**
 * True when the user has turned system animations off (animator duration scale 0).
 * Reads [LocalReducedMotion] so live system changes update active animations immediately,
 * and an unreadable setting fails safe to `false`.
 */
@Composable
fun rememberMotionReduced(): Boolean = LocalReducedMotion.current
