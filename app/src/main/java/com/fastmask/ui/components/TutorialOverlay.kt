package com.fastmask.ui.components

import android.content.res.Configuration
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateRectAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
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

internal fun toDialogLocalBounds(
    targetScreenBounds: Rect?,
    dialogScreenOrigin: Offset,
): Rect? {
    if (targetScreenBounds == null || dialogScreenOrigin.isUnspecified) return null
    return targetScreenBounds.translate(-dialogScreenOrigin)
}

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

    if (!visible) return

    val motion = MaterialTheme.motionScheme
    Dialog(
        onDismissRequest = onSkip,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
        ),
    ) {
        // ScrimWithCutout draws our own dimmed layer with a transparent spotlight cutout;
        // clear the platform dialog dim so the spotlighted target is not darkened behind it.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.setDimAmount(0f)
            dialogWindow?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        var dialogScreenOrigin by remember { mutableStateOf(Offset.Zero) }
        val dialogFocusRequester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            runCatching { dialogFocusRequester.requestFocus() }
        }
        val safeIndex = currentStep.coerceIn(0, steps.lastIndex)
        val step = steps[safeIndex]
        val localTargetBounds = toDialogLocalBounds(step.targetBounds, dialogScreenOrigin)

        Box(
            modifier = modifier
                .fillMaxSize()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                        onSkip()
                        true
                    } else {
                        false
                    }
                }
                .focusRequester(dialogFocusRequester)
                .focusable()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        val screenOrigin = coords.positionOnScreen()
                        if (screenOrigin.isSpecified) {
                            dialogScreenOrigin = screenOrigin
                        }
                    }
                }
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { isTraversalGroup = true },
        ) {
            ScrimWithCutout(targetBounds = localTargetBounds)

            // Specs are read here: the transitionSpec lambda is not composable.
            val slideInSpec = motion.defaultSpatialSpec<IntOffset>()
            val slideOutSpec = motion.fastSpatialSpec<IntOffset>()
            val fadeInSpec = motion.defaultEffectsSpec<Float>()
            val fadeOutSpec = motion.fastEffectsSpec<Float>()
            AnimatedContent(
                targetState = safeIndex,
                transitionSpec = {
                    val forward = targetState > initialState
                    val slideIn = slideIntoContainer(
                        towards = if (forward) SlideDirection.Start else SlideDirection.End,
                        animationSpec = slideInSpec,
                    ) { it / 3 } + fadeIn(fadeInSpec)
                    val slideOut = slideOutOfContainer(
                        towards = if (forward) SlideDirection.Start else SlideDirection.End,
                        animationSpec = slideOutSpec,
                    ) { it / 3 } + fadeOut(fadeOutSpec)
                    slideIn togetherWith slideOut
                },
                label = "tutorial-step",
                modifier = Modifier.fillMaxSize(),
            ) { idx ->
                val active = steps[idx]
                // AnimatedContent keeps the outgoing and incoming TooltipBubble mounted for
                // the whole crossfade; a live region on the shared container would merge
                // both texts. Scope it to the entering instance and strip the exiting one
                // out of the accessibility tree, so only the new step is announced.
                val isEntering = transition.targetState == EnterExitState.Visible
                TooltipBubble(
                    step = active,
                    targetBounds = toDialogLocalBounds(active.targetBounds, dialogScreenOrigin),
                    isLast = idx == steps.lastIndex,
                    onSkip = onSkip,
                    onNext = {
                        if (idx == steps.lastIndex) {
                            onComplete()
                        } else {
                            currentStep = idx + 1
                        }
                    },
                    modifier = if (isEntering) {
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

    val padded = targetBounds?.let {
        Rect(it.left - padPx, it.top - padPx, it.right + padPx, it.bottom + padPx)
    }
    val animated by animateRectAsState(
        targetValue = padded ?: Rect.Zero,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Rect>(),
        label = "spotlight",
    )

    Canvas(
        modifier = Modifier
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TooltipBubble(
    step: TutorialStep,
    targetBounds: Rect?,
    isLast: Boolean,
    onSkip: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenHeight = constraints.maxHeight.toFloat()
        // Pointing at a compact element in the lower part of the screen (the
        // FAB): put the card above, otherwise it would sit on top of the
        // spotlight. A target that is most of the screen (the whole list) or
        // sits in the upper half keeps the card at the bottom, where the
        // thumb is. Targets are never chased around the screen.
        val atTop = targetBounds != null && targetBounds.height < screenHeight * 0.4f && targetBounds.center.y > screenHeight * 0.55f

        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 3.dp,
            shadowElevation = 6.dp,
            modifier = Modifier
                .align(if (atTop) Alignment.TopCenter else Alignment.BottomCenter)
                .systemBarsPadding()
                .padding(
                    horizontal = ScreenEdgePadding,
                    vertical = TooltipEdgeMargin,
                )
                .fillMaxWidth()
                .widthIn(max = TooltipMaxWidth),
        ) {
            Column(modifier = Modifier.padding(TooltipPadding)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(weight = 1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.screenHeading(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = step.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onSkip) {
                        Text(
                            text = stringResource(R.string.tutorial_skip),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = onNext) {
                        Text(
                            text = if (isLast) stringResource(R.string.tutorial_done) else stringResource(R.string.tutorial_next),
                            style = MaterialTheme.typography.labelLargeEmphasized,
                        )
                    }
                }
            }
        }
    }
}

private val previewSteps = listOf(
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
