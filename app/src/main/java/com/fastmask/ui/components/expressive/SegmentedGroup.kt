package com.fastmask.ui.components.expressive

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.dp
import com.fastmask.ui.adaptive.fastMaskFocusAndHover
import com.fastmask.ui.theme.FastMaskTheme

val SegmentedGap: Dp = 2.dp

internal val SegmentOuterCorner: Dp = 20.dp

internal val SegmentInnerCorner: Dp = 4.dp

private val SingleSegmentShape = RoundedCornerShape(SegmentOuterCorner)
private val TopSegmentShape = RoundedCornerShape(
    topStart = SegmentOuterCorner,
    topEnd = SegmentOuterCorner,
    bottomEnd = SegmentInnerCorner,
    bottomStart = SegmentInnerCorner,
)
private val BottomSegmentShape = RoundedCornerShape(
    topStart = SegmentInnerCorner,
    topEnd = SegmentInnerCorner,
    bottomEnd = SegmentOuterCorner,
    bottomStart = SegmentOuterCorner,
)
private val MiddleSegmentShape = RoundedCornerShape(SegmentInnerCorner)

fun segmentedShape(index: Int, count: Int): RoundedCornerShape {
    val isFirst = index == 0
    val isLast = index == count - 1
    return when {
        isFirst && isLast -> SingleSegmentShape
        isFirst -> TopSegmentShape
        isLast -> BottomSegmentShape
        else -> MiddleSegmentShape
    }
}

@Composable
fun SegmentedGroup(
    count: Int,
    modifier: Modifier = Modifier,
    row: @Composable (index: Int) -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(SegmentedGap),
    ) {
        repeat(count) { row(it) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SegmentedRow(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    selected: Boolean? = null,
    checked: Boolean = false,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    toggleRole: Role = Role.Switch,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    leading: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    headline: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val interactionModifier = when {
        onCheckedChange != null -> Modifier.toggleable(
            value = checked,
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(),
            role = toggleRole,
            onValueChange = onCheckedChange,
        )
        selected != null && onClick != null -> Modifier.selectable(
            selected = selected,
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(),
            role = Role.RadioButton,
            onClick = onClick,
        )
        onClick != null && onLongClick != null -> Modifier.combinedClickable(
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(),
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick,
            onLongClickLabel = onLongClickLabel,
        )
        onClick != null -> Modifier.clickable(
            interactionSource = interaction,
            indication = androidx.compose.material3.ripple(),
            role = Role.Button,
            onClick = onClick,
        )
        else -> Modifier.semantics(mergeDescendants = true) { }
    }

    SegmentedSurface(
        index = index,
        count = count,
        interaction = interaction,
        minHeight = if (supporting != null) 72.dp else 56.dp,
        containerColor = containerColor,
        interactive = onClick != null || onCheckedChange != null,
        modifier = modifier,
        interactionModifier = interactionModifier,
    ) {
        if (leading != null) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                leading()
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                ProvideTextStyle(MaterialTheme.typography.bodyLarge) { headline() }
            }
            if (supporting != null) {
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) { supporting() }
                }
            }
        }
        if (trailing != null) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                trailing()
            }
        }
    }
}

@Composable
internal fun SegmentedSurface(
    index: Int,
    count: Int,
    minHeight: Dp,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    interactive: Boolean = false,
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
    interactionModifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = if (!interactive) {
        segmentedShape(index, count)
    } else {
        val pressed by interaction.collectIsPressedAsState()
        // Only the press morphs. A row moving to the top or bottom of its group (a search re-filtering
        // the list on every keystroke) takes its new corners at once.
        val pressAmount by animateFloatAsState(
            if (pressed) 1f else 0f,
            MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "segPress",
        )
        if (pressAmount == 0f) {
            segmentedShape(index, count)
        } else {
            val restingTop = if (index == 0) SegmentOuterCorner else SegmentInnerCorner
            val restingBottom = if (index == count - 1) SegmentOuterCorner else SegmentInnerCorner
            val top = lerp(restingTop, SegmentOuterCorner, pressAmount).coerceAtLeast(0.dp)
            val bottom = lerp(restingBottom, SegmentOuterCorner, pressAmount).coerceAtLeast(0.dp)
            // Spatial springs overshoot; a negative corner radius is invalid.
            RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
        }
    }

    val focusHoverModifier = if (interactive) {
        Modifier.fastMaskFocusAndHover(
            interactionSource = interaction,
            shape = shape,
            hoverOverlayColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
            focusRingColor = MaterialTheme.colorScheme.primary,
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        )
    } else {
        Modifier
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor)
            .then(focusHoverModifier)
            .then(interactionModifier)
            .defaultMinSize(minHeight = minHeight)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Preview(showBackground = true)
@Composable
private fun SegmentedGroupPreview() {
    FastMaskTheme {
        Column(Modifier.padding(16.dp)) {
            SectionHeader("Security")
            val items = listOf("App lock" to "Require biometrics", "Export" to null, "Sign out" to null)
            SegmentedGroup(count = items.size) { i ->
                SegmentedRow(
                    index = i,
                    count = items.size,
                    onClick = {},
                    supporting = items[i].second?.let { s -> { Text(s) } },
                ) { Text(items[i].first) }
            }
        }
    }
}
