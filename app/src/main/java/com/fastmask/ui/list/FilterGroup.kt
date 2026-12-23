package com.fastmask.ui.list

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import com.fastmask.ui.components.expressive.ConnectedGap
import com.fastmask.ui.components.expressive.connectedToggleShapes

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FilterGroup(
    selected: EmailFilter,
    counts: Map<EmailFilter, Int>,
    onSelect: (EmailFilter) -> Unit,
    modifier: Modifier = Modifier,
    hasPinnedMasks: Boolean = (counts[EmailFilter.PINNED] ?: 0) > 0,
    hasWatchedMasks: Boolean = (counts[EmailFilter.WATCHED] ?: 0) > 0,
) {
    val showPinned = hasPinnedMasks || selected == EmailFilter.PINNED
    val showWatched = hasWatchedMasks || selected == EmailFilter.WATCHED
    val filters = remember(showPinned, showWatched) {
        EmailFilter.entries.filter { filter ->
            when (filter) {
                EmailFilter.PINNED -> showPinned
                EmailFilter.WATCHED -> showWatched
                else -> true
            }
        }
    }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val gutterPx = with(density) { ListGutter.roundToPx() }
    val gapPx = with(density) { ConnectedGap.roundToPx() }
    val scrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val spans = remember { mutableStateMapOf<EmailFilter, IntRange>() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            // A row that scrolls says so: the end fades out while there is more to scroll to, so a chip never
            // ends exactly at the edge as if it were the last one (large font).
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                if (scroll.canScrollForward) {
                    val fade = EdgeFade.toPx()
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(Color.Black, Color.Transparent),
                            startX = size.width - fade,
                            endX = size.width,
                        ),
                        topLeft = Offset(size.width - fade, 0f),
                        size = Size(fade, size.height),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        val viewportPx = constraints.maxWidth
        val span = spans[selected]

        LaunchedEffect(selected, span, viewportPx) {
            span ?: return@LaunchedEffect
            val start = scroll.value
            val target = when {
                span.first - gutterPx < start -> span.first - gutterPx
                span.last + gutterPx > start + viewportPx -> span.last + gutterPx - viewportPx
                else -> return@LaunchedEffect
            }
            scroll.animateScrollTo(target.coerceAtLeast(0), scrollSpec)
        }

        FilterRowLayout(
            viewportPx = viewportPx,
            gutterPx = gutterPx,
            gapPx = gapPx,
            canCompactPinned = showPinned,
            modifier = Modifier.horizontalScroll(scroll),
        ) { mode ->
            val showCounts = mode != FilterRowMode.LABELS_ONLY
            filters.forEachIndexed { index, filter ->
                val label = stringResource(filter.labelRes)
                val countText = NumberFormat.getIntegerInstance().format(counts[filter].orZero())
                val isCompactPinned = filter == EmailFilter.PINNED && mode == FilterRowMode.COMPACT_PINNED_WITH_COUNTS
                val buttonShapes = connectedToggleShapes(index = index, count = filters.size)
                // Unchecked buttons sit on the header, which turns surfaceContainer once
                // the app bar collapses; the highest container tone keeps them visible on both.
                val buttonColors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                // Single-select: announce as a radio, not a checkbox.
                val buttonModifier = Modifier
                    .semantics {
                        role = Role.RadioButton
                        if (isCompactPinned) {
                            contentDescription = label
                        }
                    }
                    .onPlaced { coords ->
                        val x = coords.positionInParent().x.toInt()
                        spans[filter] = x..(x + coords.size.width)
                    }
                val buttonContent: @Composable RowScope.() -> Unit = {
                    if (isCompactPinned) {
                        Icon(
                            imageVector = Icons.Filled.PushPin,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = countText,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    } else {
                        Text(text = label, style = MaterialTheme.typography.labelLarge)
                        if (showCounts) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = countText,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
                if (mode == FilterRowMode.COMPACT_PINNED_WITH_COUNTS) {
                    ToggleButton(
                        checked = selected == filter,
                        onCheckedChange = { checked -> if (checked) onSelect(filter) },
                        shapes = buttonShapes,
                        colors = buttonColors,
                        contentPadding = CompactFilterContentPadding,
                        modifier = buttonModifier,
                        content = buttonContent,
                    )
                } else {
                    ToggleButton(
                        checked = selected == filter,
                        onCheckedChange = { checked -> if (checked) onSelect(filter) },
                        shapes = buttonShapes,
                        colors = buttonColors,
                        modifier = buttonModifier,
                        content = buttonContent,
                    )
                }
            }
        }
    }
}

private val EdgeFade = 28.dp
private val CompactFilterContentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

private fun Int?.orZero(): Int = this ?: 0

private enum class FilterRowMode {
    FULL_WITH_COUNTS,
    COMPACT_PINNED_WITH_COUNTS,
    LABELS_ONLY,
}

/**
 * Picks the densest chip layout that fits without scrolling:
 * 1. Full labels with counts.
 * 2. Compact pin icon + count for [EmailFilter.PINNED] while keeping counts on every chip.
 * 3. Labels only (falling back to horizontal scroll + edge fade when even labels overflow).
 */
@Composable
private fun FilterRowLayout(
    viewportPx: Int,
    gutterPx: Int,
    gapPx: Int,
    canCompactPinned: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (mode: FilterRowMode) -> Unit,
) {
    SubcomposeLayout(modifier = modifier) { _ ->
        val available = viewportPx - 2 * gutterPx
        fun natural(ms: List<Measurable>) = ms.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        fun total(ws: List<Int>) = ws.sum() + gapPx * (ws.size - 1)
        fun probeWidth(slotId: String, mode: FilterRowMode): Int {
            // Probe rows are measured for width only. Their semantics are cleared so neither
            // TalkBack nor tests ever see duplicate buttons (and they are never placed).
            val probe = subcompose(slotId) {
                Row(
                    modifier = Modifier.clearAndSetSemantics { },
                    horizontalArrangement = Arrangement.spacedBy(gapPx.toDp()),
                ) { content(mode) }
            }.first()
            return probe.maxIntrinsicWidth(Constraints.Infinity)
        }

        val mode = when {
            probeWidth("probe-full", FilterRowMode.FULL_WITH_COUNTS) <= available ->
                FilterRowMode.FULL_WITH_COUNTS
            canCompactPinned &&
                probeWidth("probe-compact", FilterRowMode.COMPACT_PINNED_WITH_COUNTS) <= available ->
                FilterRowMode.COMPACT_PINNED_WITH_COUNTS
            else -> FilterRowMode.LABELS_ONLY
        }
        val measurables = subcompose(mode) { content(mode) }
        val naturalWidths = natural(measurables)
        val count = measurables.size
        val sum = total(naturalWidths)
        val fits = sum <= available
        val extra = if (fits) available - sum else 0
        val height = measurables.indices.maxOf { measurables[it].maxIntrinsicHeight(naturalWidths[it]) }

        val placeables = measurables.mapIndexed { i, measurable ->
            val share = extra / count + if (i == count - 1) extra % count else 0
            measurable.measure(Constraints.fixed(naturalWidths[i] + share, height))
        }
        val width = if (fits) viewportPx else sum + 2 * gutterPx
        layout(width, height) {
            var x = gutterPx
            placeables.forEach {
                it.placeRelative(x, 0)
                x += it.width + gapPx
            }
        }
    }
}
