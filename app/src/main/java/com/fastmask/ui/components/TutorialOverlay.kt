package com.fastmask.ui.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.theme.FastMaskTheme

data class TutorialStep(
    val title: String,
    val description: String,
    val targetBounds: Rect?,
)

private val TooltipMaxWidth = 480.dp
private val TooltipPadding = 20.dp
private val ScreenEdgePadding = 16.dp
private val TooltipEdgeMargin = 24.dp
private val CutoutCornerRadius = 20.dp
private val CutoutPadding = 8.dp

/** `BlendMode.Clear` needs `CompositingStrategy.Offscreen` to punch the cutout without bleeding through. */
@Composable
fun TutorialOverlay(
    steps: List<TutorialStep>,
    visible: Boolean,
    onComplete: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return

    var currentStep by rememberSaveable { mutableIntStateOf(0) }
    var wasVisible by rememberSaveable { mutableStateOf(visible) }

    // Restart from step 1 on hide -> show cycles while preserving the active step across rotation.
    LaunchedEffect(visible) {
        if (visible && !wasVisible) {
            currentStep = 0
        }
        wasVisible = visible
    }

    BackHandler(enabled = visible) { onSkip() }

    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(motion.defaultEffectsSpec()),
        exit = fadeOut(motion.fastEffectsSpec()),
    ) {
        val safeIndex = currentStep.coerceIn(0, steps.lastIndex)
        val step = steps[safeIndex]

        Box(
            modifier =
                modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { /* swallow */ }
                    // The scrim swallowed touches but not semantics: claim traversal for this
                    // subtree and sort it first, so the overlay is modal for a screen reader
                    // as it already is for the finger.
                    .semantics {
                        isTraversalGroup = true
                        traversalIndex = -1f
                    },
        ) {
            ScrimWithCutout(targetBounds = step.targetBounds)

            // Specs are read here: the transitionSpec lambda is not composable.
            val slideInSpec = motion.defaultSpatialSpec<IntOffset>()
            val slideOutSpec = motion.fastSpatialSpec<IntOffset>()
            val fadeInSpec = motion.defaultEffectsSpec<Float>()
            val fadeOutSpec = motion.fastEffectsSpec<Float>()
            AnimatedContent(
                targetState = safeIndex,
                transitionSpec = {
                    val forward = targetState > initialState
                    val slideIn =
                        slideIntoContainer(
                            towards = if (forward) SlideDirection.Start else SlideDirection.End,
                            animationSpec = slideInSpec,
                        ) { it / 3 } + fadeIn(fadeInSpec)
                    val slideOut =
                        slideOutOfContainer(
                            towards = if (forward) SlideDirection.Start else SlideDirection.End,
                            animationSpec = slideOutSpec,
                        ) { it / 3 } + fadeOut(fadeOutSpec)
                    slideIn togetherWith slideOut
                },
                label = "tutorial-step",
                modifier =
                    Modifier
                        .fillMaxSize()
                        .animateEnterExit(
                            enter = scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f),
                            exit = scaleOut(motion.fastSpatialSpec(), targetScale = 0.92f),
                        ),
            ) { idx ->
                val active = steps[idx]
                // AnimatedContent keeps the outgoing and incoming TooltipBubble mounted for
                // the whole crossfade; a live region on the shared container would merge
                // both texts. Scope it to the entering instance and strip the exiting one
                // out of the accessibility tree, so only the new step is announced.
                val isEntering = transition.targetState == EnterExitState.Visible
                TooltipBubble(
                    step = active,
                    isLast = idx == steps.lastIndex,
                    onSkip = onSkip,
                    onNext = {
                        if (idx == steps.lastIndex) {
                            onComplete()
                        } else {
                            currentStep = idx + 1
                        }
                    },
                    modifier =
                        if (isEntering) {
                            Modifier.politeLiveRegion()
                        } else {
                            // `Modifier.semantics { invisibleToUser() }` is @ExperimentalComposeUiApi;
                            // `clearAndSetSemantics` is not.
                            Modifier.clearAndSetSemantics { }
                        },
                )
            }
        }
    }
}

@Composable
private fun ScrimWithCutout(targetBounds: Rect?) {
    val density = LocalDensity.current
    val padPx = with(density) { CutoutPadding.toPx() }
    val radiusPx = with(density) { CutoutCornerRadius.toPx() }
    val scrim = MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f)

    val padded =
        targetBounds?.let {
            Rect(it.left - padPx, it.top - padPx, it.right + padPx, it.bottom + padPx)
        }
    val animated by animateRectAsState(
        targetValue = padded ?: Rect.Zero,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Rect>(),
        label = "spotlight",
    )

    Canvas(
        modifier =
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        drawRect(color = scrim, size = size)
        if (padded != null) {
            val left = animated.left.coerceAtLeast(0f)
            val top = animated.top.coerceAtLeast(0f)
            val right = animated.right.coerceAtMost(size.width)
            val bottom = animated.bottom.coerceAtMost(size.height)
            val width = (right - left).coerceAtLeast(0f)
            val height = (bottom - top).coerceAtLeast(0f)
            if (width > 0f && height > 0f) {
                drawRoundRect(
                    color = Color.Transparent,
                    topLeft = Offset(left, top),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    blendMode = BlendMode.Clear,
                )
            }
        }
    }
}

@Composable
private fun TooltipBubble(
    step: TutorialStep,
    isLast: Boolean,
    onSkip: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenHeight = constraints.maxHeight.toFloat()
        val bounds = step.targetBounds
        // Pointing at a compact element in the lower part of the screen (the
        // FAB): put the card above, otherwise it would sit on top of the
        // spotlight. A target that is most of the screen (the whole list) or
        // sits in the upper half keeps the card at the bottom, where the
        // thumb is. Targets are never chased around the screen.
        val atTop = bounds != null && bounds.height < screenHeight * 0.4f && bounds.center.y > screenHeight * 0.55f

        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            modifier =
                Modifier
                    .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                    .then(if (atTop) Modifier.statusBarsPadding() else Modifier.navigationBarsPadding())
                    .padding(
                        start = ScreenEdgePadding,
                        end = ScreenEdgePadding,
                        top = if (atTop) TooltipEdgeMargin else 0.dp,
                        bottom = if (atTop) 0.dp else TooltipEdgeMargin,
                    ).fillMaxWidth()
                    .widthIn(max = TooltipMaxWidth),
        ) {
            Column(modifier = Modifier.padding(TooltipPadding)) {
                Text(
                    text = step.title,
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = step.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onSkip) {
                        Text(
                            text = stringResource(R.string.tutorial_skip),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onNext) {
                        Text(
                            text =
                                if (isLast) {
                                    stringResource(
                                        R.string.tutorial_done,
                                    )
                                } else {
                                    stringResource(R.string.tutorial_next)
                                },
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }
            }
        }
    }
}

private val previewSteps =
    listOf(
        TutorialStep(
            title = "Your masked emails",
            description = "Each address forwards mail to your inbox while hiding your real email.",
            targetBounds = Rect(Offset(40f, 400f), Size(1000f, 700f)),
        ),
        TutorialStep(
            title = "Create a new mask",
            description = "Tap here to generate a fresh address for any service.",
            targetBounds = Rect(Offset(700f, 1900f), Size(340f, 168f)),
        ),
    )

@Preview(name = "Tutorial", showBackground = true, widthDp = 411, heightDp = 860)
@Composable
private fun TutorialOverlayPreview() {
    FastMaskTheme {
        TutorialOverlay(steps = previewSteps, visible = true, onComplete = {}, onSkip = {})
    }
}

@Preview(
    name = "Tutorial dark",
    showBackground = true,
    widthDp = 411,
    heightDp = 860,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun TutorialOverlayDarkPreview() {
    FastMaskTheme {
        TutorialOverlay(steps = previewSteps.reversed(), visible = true, onComplete = {}, onSkip = {})
    }
}
