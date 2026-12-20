@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.fastmask.ui.adaptive

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val DefaultFastEffectsSpec: FiniteAnimationSpec<Float> = spring(stiffness = Spring.StiffnessMediumLow)

/**
 * Adds pointer hover feedback, hand cursor, and a visible Material 3 keyboard/D-pad focus ring
 * animated via `MaterialTheme.motionScheme`.
 */
fun Modifier.fastMaskFocusAndHover(
    interactionSource: MutableInteractionSource,
    shape: Shape,
    showFocusRing: Boolean = true,
    hoverOverlayColor: Color = Color.Unspecified,
    focusRingColor: Color = Color.Unspecified,
    animationSpec: FiniteAnimationSpec<Float> = DefaultFastEffectsSpec,
): Modifier = this
    .hoverable(interactionSource)
    .pointerHoverIcon(PointerIcon.Hand)
    .then(
        FocusAndHoverOverlayElement(
            interactionSource = interactionSource,
            shape = shape,
            showFocusRing = showFocusRing,
            hoverOverlayColor = hoverOverlayColor,
            focusRingColor = focusRingColor,
            animationSpec = animationSpec,
        ),
    )

private data class FocusAndHoverOverlayElement(
    val interactionSource: MutableInteractionSource,
    val shape: Shape,
    val showFocusRing: Boolean,
    val hoverOverlayColor: Color,
    val focusRingColor: Color,
    val animationSpec: FiniteAnimationSpec<Float>,
) : ModifierNodeElement<FocusAndHoverOverlayNode>() {
    override fun create(): FocusAndHoverOverlayNode = FocusAndHoverOverlayNode(
        interactionSource = interactionSource,
        shape = shape,
        showFocusRing = showFocusRing,
        hoverOverlayColor = hoverOverlayColor,
        focusRingColor = focusRingColor,
        animationSpec = animationSpec,
    )

    override fun update(node: FocusAndHoverOverlayNode) {
        node.update(
            interactionSource = interactionSource,
            shape = shape,
            showFocusRing = showFocusRing,
            hoverOverlayColor = hoverOverlayColor,
            focusRingColor = focusRingColor,
            animationSpec = animationSpec,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "fastMaskFocusAndHover"
        properties["interactionSource"] = interactionSource
        properties["shape"] = shape
        properties["showFocusRing"] = showFocusRing
        properties["hoverOverlayColor"] = hoverOverlayColor
        properties["focusRingColor"] = focusRingColor
    }
}

private class FocusAndHoverOverlayNode(
    private var interactionSource: MutableInteractionSource,
    private var shape: Shape,
    private var showFocusRing: Boolean,
    private var hoverOverlayColor: Color,
    private var focusRingColor: Color,
    private var animationSpec: FiniteAnimationSpec<Float>,
) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {

    private var isHovered = false
    private var isFocused = false
    private var hoverAlpha: Animatable<Float, AnimationVector1D>? = null
    private var focusAlpha: Animatable<Float, AnimationVector1D>? = null
    private var collectJob: Job? = null
    private var hoverAnimJob: Job? = null
    private var focusAnimJob: Job? = null

    private var cachedOutlineSize: Size = Size.Unspecified
    private var cachedOutlineLayoutDirection: LayoutDirection? = null
    private var cachedOutlineShape: Shape? = null
    private var cachedOutline: Outline? = null
    private var cachedOutlinePath: Path? = null

    override fun onAttach() {
        startCollecting()
    }

    override fun onDetach() {
        stopCollecting()
        isHovered = false
        isFocused = false
        clearOutlineCache()
    }

    override fun onReset() {
        super.onReset()
        stopCollecting()
        isHovered = false
        isFocused = false
        hoverAlpha = null
        focusAlpha = null
        clearOutlineCache()
    }

    fun update(
        interactionSource: MutableInteractionSource,
        shape: Shape,
        showFocusRing: Boolean,
        hoverOverlayColor: Color,
        focusRingColor: Color,
        animationSpec: FiniteAnimationSpec<Float>,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        val focusRingChanged = this.showFocusRing != showFocusRing
        val visualChanged = this.shape != shape ||
            this.hoverOverlayColor != hoverOverlayColor ||
            this.focusRingColor != focusRingColor ||
            focusRingChanged

        this.interactionSource = interactionSource
        this.shape = shape
        this.showFocusRing = showFocusRing
        this.hoverOverlayColor = hoverOverlayColor
        this.focusRingColor = focusRingColor
        this.animationSpec = animationSpec

        if (sourceChanged) {
            stopCollecting()
            isHovered = false
            isFocused = false
            hoverAlpha = null
            focusAlpha = null
            if (isAttached) startCollecting()
            invalidateDraw()
        } else {
            if (focusRingChanged && isAttached) {
                animateFocus(showFocusRing && isFocused)
            }
            if (visualChanged) {
                clearOutlineCache()
                invalidateDraw()
            }
        }
    }

    private fun startCollecting() {
        collectJob?.cancel()
        collectJob = coroutineScope.launch {
            var hoverCount = 0
            var focusCount = 0
            interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is HoverInteraction.Enter -> hoverCount++
                    is HoverInteraction.Exit -> hoverCount = (hoverCount - 1).coerceAtLeast(0)
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount = (focusCount - 1).coerceAtLeast(0)
                }
                val newHovered = hoverCount > 0
                if (newHovered != isHovered) {
                    isHovered = newHovered
                    animateHover(newHovered)
                }
                val newFocused = focusCount > 0
                if (newFocused != isFocused) {
                    isFocused = newFocused
                    animateFocus(showFocusRing && newFocused)
                }
            }
        }
    }

    private fun stopCollecting() {
        collectJob?.cancel()
        collectJob = null
        hoverAnimJob?.cancel()
        hoverAnimJob = null
        focusAnimJob?.cancel()
        focusAnimJob = null
    }

    private fun animateHover(hovered: Boolean) {
        val anim = hoverAlpha ?: if (hovered) Animatable(0f).also { hoverAlpha = it } else return
        hoverAnimJob?.cancel()
        hoverAnimJob = coroutineScope.launch {
            anim.animateTo(if (hovered) 1f else 0f, animationSpec)
        }
        invalidateDraw()
    }

    private fun animateFocus(visible: Boolean) {
        val anim = focusAlpha ?: if (visible) Animatable(0f).also { focusAlpha = it } else return
        focusAnimJob?.cancel()
        focusAnimJob = coroutineScope.launch {
            anim.animateTo(if (visible) 1f else 0f, animationSpec)
        }
        invalidateDraw()
    }

    private fun clearOutlineCache() {
        cachedOutlineSize = Size.Unspecified
        cachedOutlineLayoutDirection = null
        cachedOutlineShape = null
        cachedOutline = null
        cachedOutlinePath = null
    }

    private fun ContentDrawScope.outlineForCurrentBounds(): Outline {
        val existing = cachedOutline
        if (existing != null &&
            cachedOutlineSize == size &&
            cachedOutlineLayoutDirection == layoutDirection &&
            cachedOutlineShape == shape
        ) {
            return existing
        }
        val created = shape.createOutline(size, layoutDirection, this)
        cachedOutlineSize = size
        cachedOutlineLayoutDirection = layoutDirection
        cachedOutlineShape = shape
        cachedOutline = created
        cachedOutlinePath = null
        return created
    }

    override fun ContentDrawScope.draw() {
        val currentHoverAlpha = hoverAlpha?.value ?: 0f
        if (currentHoverAlpha > 0.001f) {
            val baseHoverColor = if (hoverOverlayColor.isSpecified) {
                hoverOverlayColor
            } else {
                currentValueOf(LocalContentColor).copy(alpha = 0.05f)
            }
            drawOutline(
                outline = outlineForCurrentBounds(),
                color = baseHoverColor,
                alpha = currentHoverAlpha,
            )
        }

        drawContent()

        val currentFocusAlpha = focusAlpha?.value ?: 0f
        if (showFocusRing && isFocused && currentFocusAlpha > 0.001f) {
            val baseFocusColor = if (focusRingColor.isSpecified) {
                focusRingColor
            } else {
                currentValueOf(LocalContentColor)
            }
            val strokeColor = baseFocusColor.copy(alpha = baseFocusColor.alpha * currentFocusAlpha)
            val strokeWidthPx = 2.dp.toPx()
            when (val outline = outlineForCurrentBounds()) {
                is Outline.Rectangle -> {
                    val halfStroke = strokeWidthPx / 2f
                    drawRect(
                        color = strokeColor,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size(
                            (size.width - strokeWidthPx).coerceAtLeast(0f),
                            (size.height - strokeWidthPx).coerceAtLeast(0f),
                        ),
                        style = Stroke(width = strokeWidthPx),
                    )
                }
                is Outline.Rounded, is Outline.Generic -> {
                    val path = cachedOutlinePath ?: Path().apply { addOutline(outline) }.also {
                        cachedOutlinePath = it
                    }
                    clipPath(path) {
                        drawPath(
                            path = path,
                            color = strokeColor,
                            style = Stroke(width = strokeWidthPx * 2f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Detects secondary (right-click) pointer presses without interfering with primary clicks,
 * touch taps, or drag-and-drop gestures.
 */
fun Modifier.onSecondaryClick(onRightClick: () -> Unit): Modifier =
    this then SecondaryClickElement(onRightClick)

private class SecondaryClickElement(
    private val onRightClick: () -> Unit,
) : ModifierNodeElement<SecondaryClickNode>() {
    override fun create(): SecondaryClickNode = SecondaryClickNode(onRightClick)

    override fun update(node: SecondaryClickNode) {
        node.onRightClick = onRightClick
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "onSecondaryClick"
        properties["onRightClick"] = onRightClick
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SecondaryClickElement) return false
        return onRightClick === other.onRightClick
    }

    override fun hashCode(): Int = System.identityHashCode(onRightClick)
}

private class SecondaryClickNode(
    var onRightClick: () -> Unit,
) : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (pass == PointerEventPass.Main &&
            pointerEvent.type == PointerEventType.Press &&
            pointerEvent.buttons.isSecondaryPressed
        ) {
            pointerEvent.changes.forEach { it.consume() }
            onRightClick()
        }
    }

    override fun onCancelPointerInput() = Unit
}

/**
 * Hardware keyboard shortcuts for the masks list and two-pane workspace.
 *
 * `Ctrl+N`, `Ctrl+F` and `Esc` run in the preview phase so they work from anywhere.
 * Plain `/`, `Ctrl+C`, `Del`, `↑` and `↓` run in the bubbling `onKeyEvent` phase so
 * focused text fields keep normal typing, copy, delete and cursor movement.
 */
fun Modifier.fastMaskKeyShortcuts(
    onNewMask: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onCopySelected: (() -> Boolean)? = null,
    onArchiveSelected: (() -> Boolean)? = null,
    onEscape: (() -> Boolean)? = null,
    onMoveSelection: ((delta: Int) -> Boolean)? = null,
): Modifier = this
    .onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val ctrlOnly = event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed
        when {
            ctrlOnly && event.key == Key.N && onNewMask != null -> {
                onNewMask()
                true
            }
            ctrlOnly && event.key == Key.F && onSearch != null -> {
                onSearch()
                true
            }
            event.key == Key.Escape && onEscape != null -> onEscape()
            else -> false
        }
    }
    .onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val plain = !event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed
        val ctrlOnly = event.isCtrlPressed && !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed
        when {
            plain && event.key == Key.Slash && onSearch != null -> {
                onSearch()
                true
            }
            ctrlOnly && event.key == Key.C && onCopySelected != null -> onCopySelected()
            plain && (event.key == Key.Delete || event.key == Key.Backspace) && onArchiveSelected != null ->
                onArchiveSelected()
            plain && event.key == Key.DirectionDown && onMoveSelection != null -> onMoveSelection(1)
            plain && event.key == Key.DirectionUp && onMoveSelection != null -> onMoveSelection(-1)
            else -> false
        }
    }

/**
 * Wraps an icon-only button with a Material 3 [PlainTooltip] for mouse hover and long-press
 * without altering the button's accessible semantics.
 */
@Composable
fun ActionTooltip(
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        modifier = modifier,
        content = content,
    )
}
