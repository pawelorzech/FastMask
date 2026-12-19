package com.fastmask.ui.list

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

/**
 * Sits above the list rather than being a list item, so it survives the list
 * switching to an empty/no-match state (the search field keeps its focus).
 */
@Stable
internal class CollapsingHeaderState {
    internal var heightPx by mutableFloatStateOf(0f)

    /** 0 = fully shown, -heightPx = fully collapsed. */
    var offsetPx by mutableFloatStateOf(0f)
        private set

    /**
     * Dragging the header itself moves it too. Without this, with the header fully
     * shown and only a sliver of list visible, the only way to scroll would be to
     * hit that sliver.
     */
    val dragState = DraggableState { delta -> shiftBy(delta) }

    /** Bumped by every user-driven move, so a running [animateExpand] can tell the user took over. */
    private var userShifts = 0

    private class UserTookOver : CancellationException("header moved by the user")

    private fun shiftBy(delta: Float): Float {
        if (delta != 0f) userShifts++
        val next = (offsetPx + delta).coerceIn(-heightPx, 0f)
        val consumed = next - offsetPx
        offsetPx = next
        return consumed
    }

    fun expand() {
        offsetPx = 0f
    }

    /** Stops as soon as the user drags or scrolls the header: the animation must not fight their finger. */
    suspend fun animateExpand(spec: AnimationSpec<Float>) {
        if (offsetPx == 0f) return
        val startedAt = userShifts
        try {
            animate(
                initialValue = offsetPx,
                targetValue = 0f,
                animationSpec = spec,
            ) { value, _ ->
                if (userShifts != startedAt) throw UserTookOver()
                offsetPx = value.coerceAtMost(0f)
            }
        } catch (e: UserTookOver) {
            // The user's gesture owns the offset now.
        }
    }

    val connection =
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (heightPx <= 0f || available.y == 0f) return Offset.Zero
                return Offset(0f, shiftBy(available.y))
            }
        }

    fun Modifier.collapsing(): Modifier =
        this
            .clipToBounds()
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                // Local value for the clamp: reading heightPx right after writing it would make this
                // layout pass observe (and invalidate itself on) its own write.
                val height = placeable.height.toFloat()
                heightPx = height
                offsetPx = offsetPx.coerceIn(-height, 0f)
                val visible = (placeable.height + offsetPx).roundToInt().coerceAtLeast(0)
                layout(placeable.width, visible) { placeable.place(0, offsetPx.roundToInt()) }
            }
}
