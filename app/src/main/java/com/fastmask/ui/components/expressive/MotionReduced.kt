package com.fastmask.ui.components.expressive

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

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

/**
 * Reduced-motion-aware specs for `LazyItemScope.animateItem`.
 * All specs are `null` when reduced motion is active or animation is disabled.
 */
@Immutable
data class ExpressiveListItemMotion(
    val fadeInSpec: FiniteAnimationSpec<Float>?,
    val placementSpec: FiniteAnimationSpec<IntOffset>?,
    val fadeOutSpec: FiniteAnimationSpec<Float>?,
)

/**
 * Derives `Modifier.animateItem` fade and placement specs from [MaterialTheme.motionScheme],
 * returning `null` specs when [LocalReducedMotion] is `true` or [enabled] is `false`.
 */
@Composable
fun rememberExpressiveListItemMotion(enabled: Boolean = true): ExpressiveListItemMotion {
    val reducedMotion = LocalReducedMotion.current
    if (!enabled || reducedMotion) {
        return ExpressiveListItemMotion(
            fadeInSpec = null,
            placementSpec = null,
            fadeOutSpec = null,
        )
    }
    val motion = MaterialTheme.motionScheme
    val spatial = motion.defaultSpatialSpec<IntOffset>()
    val effects = motion.defaultEffectsSpec<Float>()
    return remember(spatial, effects) {
        ExpressiveListItemMotion(
            fadeInSpec = effects,
            placementSpec = spatial,
            fadeOutSpec = effects,
        )
    }
}

/**
 * Reduced-motion-aware [ContentTransform] factory for bucket switches and in-place crossfades.
 */
@Immutable
class ExpressiveBucketMotion internal constructor(
    val reducedMotion: Boolean,
    private val enterEffects: FiniteAnimationSpec<Float>,
    private val exitEffects: FiniteAnimationSpec<Float>,
    private val enterSpatial: FiniteAnimationSpec<IntOffset>,
    private val exitSpatial: FiniteAnimationSpec<IntOffset>,
    private val sizeSpec: FiniteAnimationSpec<IntSize>,
) {
    /**
     * Horizontal slide + fade transition for switching between ordered buckets.
     * [direction] should be `1` for forward movement and `-1` for backward movement.
     * Snaps immediately when [reducedMotion] is `true`.
     */
    fun slideTransform(direction: Int, slideFractionDivisor: Int = 10): ContentTransform {
        if (reducedMotion) {
            return ContentTransform(
                targetContentEnter = EnterTransition.None,
                initialContentExit = ExitTransition.None,
                sizeTransform = null,
            )
        }
        val enter = fadeIn(enterEffects) + slideInHorizontally(enterSpatial) { width ->
            direction * (width / slideFractionDivisor)
        }
        val exit = fadeOut(exitEffects) + slideOutHorizontally(exitSpatial) { width ->
            -direction * (width / slideFractionDivisor)
        }
        return ContentTransform(
            targetContentEnter = enter,
            initialContentExit = exit,
            sizeTransform = SizeTransform(clip = false) { _, _ -> sizeSpec },
        )
    }

    /**
     * Crossfade transition for in-place content swaps such as list-to-empty states.
     * Snaps immediately when [reducedMotion] is `true`.
     */
    fun crossfadeTransform(): ContentTransform {
        if (reducedMotion) {
            return ContentTransform(
                targetContentEnter = EnterTransition.None,
                initialContentExit = ExitTransition.None,
                sizeTransform = null,
            )
        }
        return ContentTransform(
            targetContentEnter = fadeIn(enterEffects),
            initialContentExit = fadeOut(exitEffects),
            sizeTransform = SizeTransform(clip = false) { _, _ -> sizeSpec },
        )
    }
}

/**
 * Derives bucket [ContentTransform] specs from [MaterialTheme.motionScheme],
 * gated on [LocalReducedMotion].
 */
@Composable
fun rememberExpressiveBucketMotion(): ExpressiveBucketMotion {
    val reducedMotion = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val enterSpatial = motion.defaultSpatialSpec<IntOffset>()
    val exitSpatial = motion.fastSpatialSpec<IntOffset>()
    val sizeSpec = motion.defaultSpatialSpec<IntSize>()
    return remember(reducedMotion, enterEffects, exitEffects, enterSpatial, exitSpatial, sizeSpec) {
        ExpressiveBucketMotion(
            reducedMotion = reducedMotion,
            enterEffects = enterEffects,
            exitEffects = exitEffects,
            enterSpatial = enterSpatial,
            exitSpatial = exitSpatial,
            sizeSpec = sizeSpec,
        )
    }
}

/**
 * Non-spatial instant [ContentTransform] with no enter/exit or size animation.
 */
fun instantContentTransform(
    targetContentZIndex: Float = 0f,
): ContentTransform = ContentTransform(
    targetContentEnter = EnterTransition.None,
    initialContentExit = ExitTransition.None,
    targetContentZIndex = targetContentZIndex,
    sizeTransform = null,
)

/**
 * Shared reduced-motion-aware [ContentTransform] factories for screen-to-screen swaps,
 * pane swaps, vertical top-bar switches, and scale/fade state swaps.
 *
 * All factories return [instantContentTransform] when [reducedMotion] is `true`.
 */
@Immutable
class ExpressiveTransitionMotion internal constructor(
    val reducedMotion: Boolean,
    private val enterEffects: FiniteAnimationSpec<Float>,
    private val exitEffects: FiniteAnimationSpec<Float>,
    private val enterSpatialFloat: FiniteAnimationSpec<Float>,
    private val exitSpatialFloat: FiniteAnimationSpec<Float>,
    private val enterSpatialOffset: FiniteAnimationSpec<IntOffset>,
    private val exitSpatialOffset: FiniteAnimationSpec<IntOffset>,
    private val sizeSpec: FiniteAnimationSpec<IntSize>,
) {
    /**
     * Screen-level state swap (e.g., loading/error/empty/content) combining a subtle vertical
     * rise and scale with a fade. Snaps immediately when [reducedMotion] is `true`.
     */
    fun screenSwapTransform(
        slideInDivisor: Int = 16,
        scale: Float = 0.96f,
    ): ContentTransform {
        if (reducedMotion) return instantContentTransform()
        val enter = fadeIn(enterEffects) +
            slideInVertically(enterSpatialOffset) { it / slideInDivisor } +
            scaleIn(enterSpatialFloat, initialScale = scale)
        val exit = fadeOut(exitEffects) +
            scaleOut(exitSpatialFloat, targetScale = scale)
        return enter togetherWith exit
    }

    /**
     * Pane-to-pane swap (e.g., two-pane detail workspace) combining scale and fade with no size
     * transform. Snaps immediately when [reducedMotion] is `true`.
     */
    fun paneSwapTransform(scale: Float = 0.96f): ContentTransform {
        if (reducedMotion) return instantContentTransform()
        return ContentTransform(
            targetContentEnter = fadeIn(enterEffects) + scaleIn(enterSpatialFloat, initialScale = scale),
            initialContentExit = fadeOut(exitEffects) + scaleOut(exitSpatialFloat, targetScale = scale),
            sizeTransform = null,
        )
    }

    /**
     * Vertical top-bar switch (e.g., normal top bar <-> selection top bar).
     * Snaps immediately when [reducedMotion] is `true`.
     */
    fun verticalBarSwitchTransform(
        enterFromTop: Boolean,
        slideFractionDivisor: Int = 4,
    ): ContentTransform {
        if (reducedMotion) return instantContentTransform()
        val enter = fadeIn(enterEffects) + slideInVertically(enterSpatialOffset) { height ->
            if (enterFromTop) -height / slideFractionDivisor else height / slideFractionDivisor
        }
        val exit = fadeOut(exitEffects) + slideOutVertically(exitSpatialOffset) { height ->
            if (enterFromTop) height / slideFractionDivisor else -height / slideFractionDivisor
        }
        return ContentTransform(
            targetContentEnter = enter,
            initialContentExit = exit,
            sizeTransform = SizeTransform(clip = false) { _, _ -> sizeSpec },
        )
    }

    /**
     * Scale + fade state swap (e.g., lock gate unlock, lock glyph, status control, action icon).
     * Snaps immediately when [reducedMotion] is `true`.
     */
    fun scaleFadeTransform(
        initialScale: Float = 0.96f,
        targetScale: Float = initialScale,
        targetContentZIndex: Float = 0f,
        fastEnter: Boolean = false,
        exitUsesDefaultSpatial: Boolean = false,
        includeSizeTransform: Boolean = true,
        useExpressiveSizeSpec: Boolean = false,
    ): ContentTransform {
        if (reducedMotion) return instantContentTransform(targetContentZIndex = targetContentZIndex)
        val enterFadeSpec = if (fastEnter) exitEffects else enterEffects
        val enterScaleSpec = if (fastEnter) exitSpatialFloat else enterSpatialFloat
        val exitScaleSpec = if (exitUsesDefaultSpatial) enterSpatialFloat else exitSpatialFloat
        val enter = fadeIn(enterFadeSpec) + scaleIn(enterScaleSpec, initialScale = initialScale)
        val exit = fadeOut(exitEffects) + scaleOut(exitScaleSpec, targetScale = targetScale)
        val sizeTransform = when {
            !includeSizeTransform -> null
            useExpressiveSizeSpec -> SizeTransform(clip = false) { _, _ -> sizeSpec }
            else -> SizeTransform()
        }
        return ContentTransform(
            targetContentEnter = enter,
            initialContentExit = exit,
            targetContentZIndex = targetContentZIndex,
            sizeTransform = sizeTransform,
        )
    }
}

/**
 * Derives shared [ExpressiveTransitionMotion] specs from [MaterialTheme.motionScheme],
 * gated on [LocalReducedMotion].
 */
@Composable
fun rememberExpressiveTransitionMotion(): ExpressiveTransitionMotion {
    val reducedMotion = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val enterSpatialFloat = motion.defaultSpatialSpec<Float>()
    val exitSpatialFloat = motion.fastSpatialSpec<Float>()
    val enterSpatialOffset = motion.defaultSpatialSpec<IntOffset>()
    val exitSpatialOffset = motion.fastSpatialSpec<IntOffset>()
    val sizeSpec = motion.defaultSpatialSpec<IntSize>()
    return remember(
        reducedMotion,
        enterEffects,
        exitEffects,
        enterSpatialFloat,
        exitSpatialFloat,
        enterSpatialOffset,
        exitSpatialOffset,
        sizeSpec,
    ) {
        ExpressiveTransitionMotion(
            reducedMotion = reducedMotion,
            enterEffects = enterEffects,
            exitEffects = exitEffects,
            enterSpatialFloat = enterSpatialFloat,
            exitSpatialFloat = exitSpatialFloat,
            enterSpatialOffset = enterSpatialOffset,
            exitSpatialOffset = exitSpatialOffset,
            sizeSpec = sizeSpec,
        )
    }
}

/**
 * Reduced-motion-aware vertical expand/shrink transitions for `AnimatedVisibility`.
 */
@Immutable
data class ExpressiveVerticalVisibilityTransitions(
    val enter: EnterTransition,
    val exit: ExitTransition,
)

/**
 * Derives vertical expand/shrink + fade transitions from [MaterialTheme.motionScheme],
 * falling back to [EnterTransition.None] and [ExitTransition.None] when [LocalReducedMotion] is `true`.
 */
@Composable
fun rememberExpressiveVerticalVisibilityTransitions(): ExpressiveVerticalVisibilityTransitions {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        return ExpressiveVerticalVisibilityTransitions(
            enter = EnterTransition.None,
            exit = ExitTransition.None,
        )
    }
    val motion = MaterialTheme.motionScheme
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    return remember(expandSpatial, shrinkSpatial, enterEffects, exitEffects) {
        ExpressiveVerticalVisibilityTransitions(
            enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
            exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
        )
    }
}

/**
 * Derives fast vertical expand/shrink + fade transitions from [MaterialTheme.motionScheme],
 * falling back to [EnterTransition.None] and [ExitTransition.None] when [LocalReducedMotion] is `true`.
 */
@Composable
fun rememberExpressiveFastVerticalVisibilityTransitions(): ExpressiveVerticalVisibilityTransitions {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        return ExpressiveVerticalVisibilityTransitions(
            enter = EnterTransition.None,
            exit = ExitTransition.None,
        )
    }
    val motion = MaterialTheme.motionScheme
    val fastSpatial = motion.fastSpatialSpec<IntSize>()
    val fastEffects = motion.fastEffectsSpec<Float>()
    return remember(fastSpatial, fastEffects) {
        ExpressiveVerticalVisibilityTransitions(
            enter = fadeIn(fastEffects) + expandVertically(fastSpatial),
            exit = fadeOut(fastEffects) + shrinkVertically(fastSpatial),
        )
    }
}

/**
 * Reduced-motion-aware horizontal expand/shrink transitions for `AnimatedVisibility`.
 */
@Immutable
data class ExpressiveHorizontalVisibilityTransitions(
    val enter: EnterTransition,
    val exit: ExitTransition,
)

/**
 * Derives horizontal expand/shrink + fade transitions from [MaterialTheme.motionScheme],
 * falling back to [EnterTransition.None] and [ExitTransition.None] when [LocalReducedMotion] is `true`.
 */
@Composable
fun rememberExpressiveHorizontalVisibilityTransitions(): ExpressiveHorizontalVisibilityTransitions {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) {
        return ExpressiveHorizontalVisibilityTransitions(
            enter = EnterTransition.None,
            exit = ExitTransition.None,
        )
    }
    val motion = MaterialTheme.motionScheme
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    return remember(expandSpatial, shrinkSpatial, enterEffects, exitEffects) {
        ExpressiveHorizontalVisibilityTransitions(
            enter = fadeIn(enterEffects) + expandHorizontally(expandSpatial),
            exit = fadeOut(exitEffects) + shrinkHorizontally(shrinkSpatial),
        )
    }
}
