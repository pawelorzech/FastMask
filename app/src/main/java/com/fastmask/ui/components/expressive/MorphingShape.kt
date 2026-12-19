package com.fastmask.ui.components.expressive

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private class MorphHolder(
    first: RoundedPolygon,
) {
    var to: RoundedPolygon = first

    /** Where the rotation is headed, so an interrupted turn can be finished instead of left part-way. */
    var rotationTarget = 0f
    var morph by mutableStateOf(Morph(first, first))
}

/**
 * Decorative. Pausing is lifecycle-bound: nothing animates while the host is not RESUMED,
 * and an interrupted morph is finished when it comes back. With system animations off it
 * snaps to the first polygon. [polygons] must be a remembered/stable list or the loop
 * restarts every recomposition.
 */
@Composable
internal fun MorphingShape(
    polygons: List<RoundedPolygon>,
    color: Color,
    modifier: Modifier = Modifier,
    holdMillis: Long = 2400L,
    startDelayMillis: Long = 0L,
    rotationStepDegrees: Float = 0f,
    fast: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val reduced = rememberMotionReduced()
    val motion = MaterialTheme.motionScheme
    val spec =
        rememberUpdatedState(
            if (fast) motion.fastSpatialSpec<Float>() else motion.slowSpatialSpec<Float>(),
        )
    val hold = rememberUpdatedState(holdMillis)
    val step = rememberUpdatedState(rotationStepDegrees)

    val holder = remember { MorphHolder(polygons.first()) }
    val progress = remember { Animatable(1f) }
    val rotation = remember { Animatable(0f) }
    val path = remember { Path() }
    val matrix = remember { Matrix() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(polygons, reduced) {
        if (reduced) {
            holder.to = polygons.first()
            holder.morph = Morph(holder.to, holder.to)
            progress.snapTo(1f)
            holder.rotationTarget = 0f
            rotation.snapTo(0f)
            return@LaunchedEffect
        }

        // Runs progress and rotation to their targets together, then folds the angle
        // back below a full turn (visually identical) so it cannot grow without bound.
        suspend fun finishMotion() {
            coroutineScope {
                if (rotation.value != holder.rotationTarget) {
                    launch { rotation.animateTo(holder.rotationTarget, spec.value) }
                }
                progress.animateTo(1f, spec.value)
            }
            val folded = holder.rotationTarget % 360f
            holder.rotationTarget = folded
            rotation.snapTo(folded)
        }

        suspend fun morphTo(target: RoundedPolygon) {
            if (target === holder.to) return
            holder.morph = Morph(holder.to, target)
            holder.to = target
            progress.snapTo(0f)
            holder.rotationTarget += step.value
            finishMotion()
        }

        var firstRun = true
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // A pause can cancel a morph (and its turn) half way; finish both before moving on.
            if (progress.value != 1f || rotation.value != holder.rotationTarget) finishMotion()
            if (holder.to !in polygons) morphTo(polygons.first())
            if (polygons.size > 1) {
                if (firstRun) delayInfinite(startDelayMillis)
                firstRun = false
                while (true) {
                    delayInfinite(hold.value)
                    val next = (polygons.indexOf(holder.to) + 1) % polygons.size
                    morphTo(polygons[next])
                }
            }
        }
    }

    Box(
        modifier =
            modifier.drawBehind {
                holder.morph.toScaledPath(progress.value, size, path, matrix)
                withTransform({ rotate(degrees = rotation.value, pivot = center) }) {
                    drawPath(path, color)
                }
            },
        contentAlignment = Alignment.Center,
        content = content,
    )
}
