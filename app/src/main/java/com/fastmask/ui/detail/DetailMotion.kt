package com.fastmask.ui.detail

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import com.fastmask.ui.components.expressive.ExpressiveHorizontalVisibilityTransitions
import com.fastmask.ui.components.expressive.ExpressiveTransitionMotion
import com.fastmask.ui.components.expressive.ExpressiveVerticalVisibilityTransitions
import com.fastmask.ui.components.expressive.LocalReducedMotion
import com.fastmask.ui.components.expressive.rememberExpressiveFastVerticalVisibilityTransitions
import com.fastmask.ui.components.expressive.rememberExpressiveHorizontalVisibilityTransitions
import com.fastmask.ui.components.expressive.rememberExpressiveTransitionMotion
import com.fastmask.ui.components.expressive.rememberExpressiveVerticalVisibilityTransitions

/** `transitionSpec` lambdas are not composable, so they capture these specs instead of reading `MaterialTheme`. */
@Immutable
internal class Motion(
    val reducedMotion: Boolean,
    val fastEffects: FiniteAnimationSpec<Float>,
    val defaultEffects: FiniteAnimationSpec<Float>,
    val fastSpatial: FiniteAnimationSpec<Float>,
    val defaultSpatial: FiniteAnimationSpec<Float>,
    val transitions: ExpressiveTransitionMotion,
    val verticalVisibility: ExpressiveVerticalVisibilityTransitions,
    val fastVerticalVisibility: ExpressiveVerticalVisibilityTransitions,
    val horizontalVisibility: ExpressiveHorizontalVisibilityTransitions,
)

@Composable
internal fun rememberMotion(): Motion {
    val reducedMotion = LocalReducedMotion.current
    val scheme = MaterialTheme.motionScheme
    val transitions = rememberExpressiveTransitionMotion()
    val verticalVisibility = rememberExpressiveVerticalVisibilityTransitions()
    val fastVerticalVisibility = rememberExpressiveFastVerticalVisibilityTransitions()
    val horizontalVisibility = rememberExpressiveHorizontalVisibilityTransitions()
    val fastEffects = if (reducedMotion) snap() else scheme.fastEffectsSpec<Float>()
    val defaultEffects = if (reducedMotion) snap() else scheme.defaultEffectsSpec<Float>()
    val fastSpatial = if (reducedMotion) snap() else scheme.fastSpatialSpec<Float>()
    val defaultSpatial = if (reducedMotion) snap() else scheme.defaultSpatialSpec<Float>()
    return remember(
        reducedMotion,
        fastEffects,
        defaultEffects,
        fastSpatial,
        defaultSpatial,
        transitions,
        verticalVisibility,
        fastVerticalVisibility,
        horizontalVisibility,
    ) {
        Motion(
            reducedMotion = reducedMotion,
            fastEffects = fastEffects,
            defaultEffects = defaultEffects,
            fastSpatial = fastSpatial,
            defaultSpatial = defaultSpatial,
            transitions = transitions,
            verticalVisibility = verticalVisibility,
            fastVerticalVisibility = fastVerticalVisibility,
            horizontalVisibility = horizontalVisibility,
        )
    }
}
