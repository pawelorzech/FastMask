package com.fastmask.ui.list

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

internal const val MIDDLE_ELLIPSIS = '…'

internal val LocalMiddleTruncationTextMeasurer = staticCompositionLocalOf<TextMeasurer?> { null }

/**
 * [keep] characters of [text] around an ellipsis. The extra character goes to the end: two masks
 * with a long shared prefix differ at the end (`…wyprzed.k3fz` vs `…wyprzed.k3fa`).
 */
internal fun middleCut(text: String, keep: Int): String {
    val kept = keep.coerceIn(0, text.length)
    val tail = (kept + 1) / 2
    val head = kept - tail
    return text.take(head) + MIDDLE_ELLIPSIS + text.takeLast(tail)
}

/**
 * The longest middle-cut form of [text] for which [fits] holds; [text] itself when it fits whole.
 * [fits] must be monotonic in length (a shorter cut never fits worse), which text measurement is.
 */
internal fun middleTruncated(text: String, fits: (String) -> Boolean): String {
    if (fits(text)) return text
    var best = middleCut(text, 0)
    var lo = 1
    var hi = text.length - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val candidate = middleCut(text, mid)
        if (fits(candidate)) {
            best = candidate
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return best
}

private class MultiLineLayoutCache {
    var width: Int = -1
    var text: String? = null
    var style: TextStyle? = null
    var maxLines: Int = -1
    var display: ((String) -> String)? = null
    var result: TextLayoutResult? = null
}

/**
 * [text] in at most [maxLines] lines, cut in the middle when it does not fit, never at the end.
 * [display] turns the (possibly cut) plain text into what is drawn, e.g. with wrap hints.
 */
@Composable
internal fun MiddleTruncatedText(
    text: String,
    maxLines: Int,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    display: (String) -> String = { it },
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    if (maxLines == 1) {
        Text(
            text = display(text),
            style = style,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            onTextLayout = onTextLayout,
            modifier = modifier,
        )
        return
    }

    val measurer = LocalMiddleTruncationTextMeasurer.current ?: rememberTextMeasurer()
    val textColor = style.color.takeOrElse { LocalContentColor.current }
    val mergedStyle = style.merge(TextStyle(color = textColor))
    val cache = remember { MultiLineLayoutCache() }

    Layout(
        modifier = modifier.drawBehind {
            cache.result?.let { drawText(it) }
        },
    ) { _, constraints ->
        val width = constraints.maxWidth
        val result = if (
            cache.result != null &&
            cache.width == width &&
            cache.text == text &&
            cache.style == mergedStyle &&
            cache.maxLines == maxLines &&
            cache.display == display
        ) {
            cache.result!!
        } else {
            var lastFitting: TextLayoutResult? = null
            val shown = if (width == Constraints.Infinity) {
                text
            } else {
                middleTruncated(text) { candidate ->
                    val measured = measurer.measure(
                        text = display(candidate),
                        style = mergedStyle,
                        maxLines = maxLines,
                        overflow = TextOverflow.Clip,
                        constraints = Constraints(maxWidth = width),
                    )
                    if (!measured.hasVisualOverflow) {
                        lastFitting = measured
                        true
                    } else {
                        false
                    }
                }
            }
            val displayShown = display(shown)
            val measured = if (lastFitting != null && lastFitting!!.layoutInput.text.text == displayShown) {
                lastFitting!!
            } else {
                measurer.measure(
                    text = displayShown,
                    style = mergedStyle,
                    maxLines = maxLines,
                    overflow = TextOverflow.Clip,
                    constraints = Constraints(maxWidth = width),
                )
            }
            cache.width = width
            cache.text = text
            cache.style = mergedStyle
            cache.maxLines = maxLines
            cache.display = display
            cache.result = measured
            onTextLayout(measured)
            measured
        }
        val layoutWidth = result.size.width.coerceIn(constraints.minWidth, constraints.maxWidth)
        val layoutHeight = result.size.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(layoutWidth, layoutHeight) {}
    }
}
