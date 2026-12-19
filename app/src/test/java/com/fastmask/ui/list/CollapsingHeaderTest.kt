package com.fastmask.ui.list

import androidx.compose.animation.core.tween
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

class CollapsingHeaderTest {
    private val steppingFrameClock =
        object : MonotonicFrameClock {
            private var frameTimeNanos = 0L

            override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
                frameTimeNanos += 16_000_000L
                return onFrame(frameTimeNanos)
            }
        }

    @Test
    fun `animateExpand restores collapsed header offset to zero`() =
        runTest {
            val state = CollapsingHeaderState().apply { heightPx = 200f }

            val consumed =
                state.connection.onPreScroll(
                    available = Offset(0f, -150f),
                    source = NestedScrollSource.UserInput,
                )
            assertEquals(Offset(0f, -150f), consumed)
            assertEquals(-150f, state.offsetPx, 0.01f)

            withContext(steppingFrameClock) {
                state.animateExpand(tween(durationMillis = 64))
            }
            assertEquals(0f, state.offsetPx, 0.01f)
        }
}
