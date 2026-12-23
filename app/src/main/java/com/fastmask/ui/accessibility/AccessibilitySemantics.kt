package com.fastmask.ui.accessibility

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

fun Modifier.screenHeading(): Modifier = semantics { heading() }

/** Announces text changes without interrupting the current screen-reader utterance. */
fun Modifier.politeLiveRegion(): Modifier = semantics {
    liveRegion = LiveRegionMode.Polite
}

/** Announces whether an expandable control is currently expanded or collapsed. */
fun Modifier.expandableStateDescription(
    expanded: Boolean,
    expandedLabel: String,
    collapsedLabel: String,
): Modifier = semantics {
    stateDescription = if (expanded) expandedLabel else collapsedLabel
}

/** Announces an indeterminate progress indicator politely with a localized busy label. */
fun Modifier.politeBusyIndicator(description: String): Modifier = semantics {
    liveRegion = LiveRegionMode.Polite
    contentDescription = description
}
