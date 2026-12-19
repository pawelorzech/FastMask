package com.fastmask.ui.list

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints

internal const val MIDDLE_ELLIPSIS = '…'

/**
 * [keep] characters of [text] around an ellipsis. The extra character goes to the end: two masks
 * with a long shared prefix differ at the end (`…wyprzed.k3fz` vs `…wyprzed.k3fa`).
 */
internal fun middleCut(
    text: String,
    keep: Int,
): String {
    val kept = keep.coerceIn(0, text.length)
    val tail = (kept + 1) / 2
    val head = kept - tail
    return text.take(head) + MIDDLE_ELLIPSIS + text.takeLast(tail)
}

/**
 * The longest middle-cut form of [text] for which [fits] holds; [text] itself when it fits whole.
 * [fits] must be monotonic in length (a shorter cut never fits worse), which text measurement is.
 */
internal fun middleTruncated(
    text: String,
    fits: (String) -> Boolean,
): String {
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
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val width = constraints.maxWidth
        val shown =
            remember(text, width, style, maxLines, measurer) {
                if (width == Constraints.Infinity) {
                    text
                } else {
                    middleTruncated(text) { candidate ->
                        !measurer
                            .measure(
                                text = display(candidate),
                                style = style,
                                maxLines = maxLines,
                                constraints = Constraints(maxWidth = width),
                            ).hasVisualOverflow
                    }
                }
            }
        Text(
            text = display(shown),
            style = style,
            maxLines = maxLines,
            overflow = TextOverflow.Clip,
            onTextLayout = onTextLayout,
        )
    }
}
