package com.fastmask.ui.adaptive

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.isCrossWindowBlurEnabled
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.abs

/**
 * Horizontal placement parameters for positioning a modal bottom sheet inside a single
 * hinge-free vertical pane. [horizontalOffset] is in physical left-to-right window coordinates
 * (intended for [androidx.compose.foundation.layout.absoluteOffset]).
 */
@Immutable
data class VerticalHingeSheetPlacement(
    val sheetMaxWidth: Dp,
    val horizontalOffset: Dp,
)

private val SHEET_HINGE_CLEARANCE = 12.dp
private val SHEET_OUTER_MARGIN = 16.dp
private val SHEET_MIN_PANE_WIDTH = 200.dp
private val SHEET_EQUAL_SPLIT_TOLERANCE = 1.dp

/**
 * Computes [VerticalHingeSheetPlacement] for a modal bottom sheet given the window width,
 * layout direction, and any separating vertical hinges (in window pixel coordinates).
 *
 * Picks the widest hinge-free pane using the same 12dp hinge clearance and 16dp outer edge
 * margins as [HingeAwareDialog]. On an equal split (within 1dp), picks the right pane in LTR
 * and the left pane in RTL. When no padded pane reaches [minPaneWidth] (for example, narrow
 * book posture), falls back to the widest positive padded pane, or to the widest positive raw
 * physical hinge-free pane if margins collapse every pane to non-positive width—never centering
 * across a valid separating hinge. Falls back to centered placement ([defaultMaxWidth], `0.dp`
 * offset) only when no separating vertical hinge splits the window or hinges span the entire
 * window width with no positive hinge-free pane.
 */
fun computeVerticalHingeSheetPlacement(
    windowWidthPx: Int,
    density: Density,
    layoutDirection: LayoutDirection,
    separatingVerticalHinges: List<Rect>,
    defaultMaxWidth: Dp = 640.dp,
    minPaneWidth: Dp = SHEET_MIN_PANE_WIDTH,
    hingeClearance: Dp = SHEET_HINGE_CLEARANCE,
    outerMargin: Dp = SHEET_OUTER_MARGIN,
): VerticalHingeSheetPlacement {
    val defaultPlacement = VerticalHingeSheetPlacement(
        sheetMaxWidth = defaultMaxWidth,
        horizontalOffset = 0.dp,
    )
    if (windowWidthPx <= 0 || separatingVerticalHinges.isEmpty()) return defaultPlacement

    val windowWidthDp = with(density) { windowWidthPx.toDp() }
    val validHinges = separatingVerticalHinges
        .asSequence()
        .filter { it.right >= it.left && it.right > 0f && it.left < windowWidthPx }
        .map { hinge ->
            with(density) {
                val left = hinge.left.coerceIn(0f, windowWidthPx.toFloat()).toDp()
                val right = hinge.right.coerceIn(0f, windowWidthPx.toFloat()).toDp()
                left to right
            }
        }
        .sortedBy { it.first }
        .toList()

    if (validHinges.isEmpty()) return defaultPlacement

    // Merge overlapping or touching hinges so candidate panes are disjoint.
    val mergedHinges = mutableListOf<Pair<Dp, Dp>>()
    for (hinge in validHinges) {
        val last = mergedHinges.lastOrNull()
        if (last != null && hinge.first <= last.second) {
            mergedHinges[mergedHinges.lastIndex] = last.first to maxOf(last.second, hinge.second)
        } else {
            mergedHinges.add(hinge)
        }
    }

    val paddedPanes = buildList {
        // Leftmost pane: outer edge -> first hinge
        add(outerMargin to (mergedHinges.first().first - hingeClearance))
        // Intermediate panes between adjacent vertical hinges
        for (index in 0 until mergedHinges.lastIndex) {
            add((mergedHinges[index].second + hingeClearance) to (mergedHinges[index + 1].first - hingeClearance))
        }
        // Rightmost pane: last hinge -> outer edge
        add((mergedHinges.last().second + hingeClearance) to (windowWidthDp - outerMargin))
    }

    val preferredPanes = paddedPanes.filter { (left, right) -> right - left >= minPaneWidth }
    val candidatePanes = when {
        preferredPanes.isNotEmpty() -> preferredPanes
        else -> {
            val positivePaddedPanes = paddedPanes.filter { (left, right) -> right - left > 0.dp }
            if (positivePaddedPanes.isNotEmpty()) {
                positivePaddedPanes
            } else {
                // Ultra-narrow window or wide hinge where margins/clearance collapse every padded pane:
                // fall back to raw physical hinge-free panes rather than centering across the hinge.
                buildList {
                    add(0.dp to mergedHinges.first().first)
                    for (index in 0 until mergedHinges.lastIndex) {
                        add(mergedHinges[index].second to mergedHinges[index + 1].first)
                    }
                    add(mergedHinges.last().second to windowWidthDp)
                }.filter { (left, right) -> right - left > 0.dp }
            }
        }
    }

    if (candidatePanes.isEmpty()) return defaultPlacement

    val bestPane = candidatePanes.reduce { best, candidate ->
        val bestWidth = best.second - best.first
        val candidateWidth = candidate.second - candidate.first
        val widthDiff = candidateWidth.value - bestWidth.value
        when {
            abs(widthDiff) <= SHEET_EQUAL_SPLIT_TOLERANCE.value -> {
                // Equal split: prefer right pane in LTR, left pane in RTL.
                if (layoutDirection == LayoutDirection.Ltr) {
                    if (candidate.first > best.first) candidate else best
                } else {
                    if (candidate.first < best.first) candidate else best
                }
            }
            widthDiff > 0f -> candidate
            else -> best
        }
    }

    val paneWidth = bestPane.second - bestPane.first
    val sheetMaxWidth = minOf(paneWidth, defaultMaxWidth)
    val paneCenter = (bestPane.first + bestPane.second) / 2f
    val horizontalOffset = paneCenter - (windowWidthDp / 2f)

    return VerticalHingeSheetPlacement(
        sheetMaxWidth = sheetMaxWidth,
        horizontalOffset = horizontalOffset,
    )
}

/**
 * Dialog host that positions its card strictly away from any separating vertical or horizontal
 * fold hinge. On flat screens and phones it centers the card with standard Material 3 width caps.
 */
@Composable
fun HingeAwareDialog(
    onDismissRequest: () -> Unit,
    posture: FastMaskPosture = currentFastMaskAdaptiveInfo().posture,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    var windowLeftPx by remember { mutableFloatStateOf(0f) }
    var windowTopPx by remember { mutableFloatStateOf(0f) }

    // Blur the screen behind every dialog (all of them come through here) where the
    // device allows cross-window blur; battery saver and old releases keep the plain scrim.
    val blurBehind = LocalWindowInfo.current.isCrossWindowBlurEnabled

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            blurBehindRadius = if (blurBehind) 16.dp else 0.dp,
        ),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    windowLeftPx = b.left
                    windowTopPx = b.top
                }
                // The dialog window spans the display so the platform never sees an outside tap;
                // dismiss on taps beside the card while the card itself consumes taps.
                .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } },
        ) {
            val vHinge = posture.separatingVerticalHinges.firstOrNull()
            val hHinge = if (posture.isTabletop) {
                posture.separatingHorizontalHinges.firstOrNull()
                    ?: posture.allHorizontalHinges.firstOrNull()
            } else {
                null
            }
            when {
                vHinge != null -> {
                    val hingeRightDp = with(density) { (vHinge.right - windowLeftPx).coerceAtLeast(0f).toDp() }
                    val startOffset = if (hingeRightDp > 0.dp && hingeRightDp < maxWidth - 120.dp) {
                        hingeRightDp + 12.dp
                    } else {
                        maxWidth / 2 + 12.dp
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = startOffset, end = 16.dp, top = 16.dp, bottom = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .widthIn(min = 280.dp, max = 480.dp)
                                .consumeTaps()
                                .testTag("hinge_aware_dialog_box"),
                        ) {
                            content()
                        }
                    }
                }
                hHinge != null -> {
                    val hingeBottomDp = with(density) { (hHinge.bottom - windowTopPx).coerceAtLeast(0f).toDp() }
                    val topOffset = if (hingeBottomDp > 0.dp && hingeBottomDp < maxHeight - 120.dp) {
                        hingeBottomDp + 12.dp
                    } else {
                        maxHeight / 2 + 12.dp
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = topOffset, start = 24.dp, end = 24.dp, bottom = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .widthIn(min = 280.dp, max = 520.dp)
                                .consumeTaps()
                                .testTag("hinge_aware_dialog_box"),
                        ) {
                            content()
                        }
                    }
                }
                else -> {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .widthIn(min = 280.dp, max = 560.dp)
                                .consumeTaps()
                                .testTag("hinge_aware_dialog_box"),
                        ) {
                            content()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Material 3 styled alert dialog rendered inside [HingeAwareDialog] so every confirmation and
 * picker dialog avoids foldable creases without losing Material 3 dialog visuals.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HingeAwareAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    posture: FastMaskPosture = currentFastMaskAdaptiveInfo().posture,
    scrollableBody: Boolean = true,
) {
    HingeAwareDialog(onDismissRequest = onDismissRequest, posture = posture) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
            shadowElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                if (icon != null) {
                    CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.iconContentColor) {
                        Box(
                            modifier = Modifier
                                .padding(bottom = 16.dp)
                                .align(Alignment.CenterHorizontally),
                        ) {
                            icon()
                        }
                    }
                }
                if (title != null) {
                    CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.titleContentColor) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall) {
                            Box(
                                modifier = Modifier
                                    .padding(bottom = 16.dp)
                                    .align(if (icon != null) Alignment.CenterHorizontally else Alignment.Start),
                            ) {
                                title()
                            }
                        }
                    }
                }
                if (text != null) {
                    CompositionLocalProvider(LocalContentColor provides AlertDialogDefaults.textContentColor) {
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                            val bodyModifier = Modifier
                                .weight(weight = 1f, fill = false)
                                .padding(bottom = 24.dp)
                                .align(Alignment.Start)
                                .let { modifier ->
                                    if (scrollableBody) {
                                        modifier.verticalScroll(rememberScrollState())
                                    } else {
                                        modifier
                                    }
                                }
                            Box(modifier = bodyModifier) {
                                text()
                            }
                        }
                    }
                }
                Box(modifier = Modifier.align(Alignment.End)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        dismissButton?.invoke()
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** Swallows taps on the dialog card so they never reach the dismiss-on-tap backdrop behind it. */
private fun Modifier.consumeTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }
