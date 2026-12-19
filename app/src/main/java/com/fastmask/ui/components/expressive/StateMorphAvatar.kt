package com.fastmask.ui.components.expressive

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.theme.FastMaskTheme

internal fun polygonFor(state: EmailState): RoundedPolygon =
    when (state) {
        EmailState.ENABLED -> MaterialShapes.Sunny
        EmailState.PENDING -> MaterialShapes.SoftBurst
        EmailState.DISABLED -> MaterialShapes.Circle
        EmailState.DELETED -> MaterialShapes.Square
    }

@Composable
fun StateMorphAvatar(
    initial: String,
    state: EmailState,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    var from by remember { mutableStateOf(state) }
    var to by remember { mutableStateOf(state) }
    val progress = remember { Animatable(1f) }
    val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()

    val reduced = rememberMotionReduced()

    LaunchedEffect(state) {
        if (state != to) {
            if (reduced) {
                // No morph with system animations off: land on the new shape directly.
                from = state
                to = state
                progress.snapTo(1f)
                return@LaunchedEffect
            }
            // Progress goes back to 0 BEFORE the endpoints change: the other way
            // round, one frame is composed with the new target at the old progress
            // (1f) and flashes the destination shape. A plain Morph cannot restart
            // from where the shape visually is, so a mid-flight change begins from
            // the previous target.
            progress.snapTo(0f)
            from = to
            to = state
            progress.animateTo(1f, spatial)
        }
    }

    val morph = remember(from, to) { Morph(polygonFor(from), polygonFor(to)) }

    val pair = state.statusColors()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<androidx.compose.ui.graphics.Color>()
    val container by animateColorAsState(pair.container, effects, label = "avatarContainer")
    val content by animateColorAsState(pair.content, effects, label = "avatarContent")

    Box(
        modifier =
            modifier
                .size(size)
                // Drawn, not clipped: see drawMorph. Morph and progress are read in the draw phase.
                .drawMorph(morph = { morph }, progress = { progress.value }) { path ->
                    drawPath(path, container)
                }.clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = maskAvatarInitial(initial),
            color = content,
            style = MaterialTheme.typography.titleMediumEmphasized,
            // The initial lives in a fixed 40 dp shape: sized in dp, so the system font scale does not outgrow it.
            fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun StateMorphAvatarPreview() {
    FastMaskTheme {
        Row(Modifier.padding(8.dp)) {
            EmailState.entries.forEach { StateMorphAvatar("A", it, Modifier.padding(4.dp)) }
        }
    }
}
