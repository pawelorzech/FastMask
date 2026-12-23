package com.fastmask.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.expressive.SectionHeader
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.SegmentedSurface

@Composable
internal fun SettingsSection(
    title: String,
    rows: MutableList<@Composable (index: Int, count: Int) -> Unit>.() -> Unit,
) {
    val list = buildList(rows)
    if (list.isEmpty()) return
    SectionHeader(title)
    SegmentedGroup(
        count = list.size,
        modifier = Modifier.padding(horizontal = 16.dp),
    ) { index ->
        list[index](index, list.size)
    }
}

@Composable
internal fun StaticSegment(
    index: Int,
    count: Int,
    content: @Composable RowScope.() -> Unit,
) {
    SegmentedSurface(index = index, count = count, minHeight = 56.dp, content = content)
}

@Composable
internal fun SettingsRow(
    index: Int,
    count: Int,
    label: String,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    supporting: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    labelColor: Color = Color.Unspecified,
    showProgress: Boolean = false,
    progressDescription: String? = null,
    enabled: Boolean = true,
) {
    val motion = MaterialTheme.motionScheme
    val fastEffects = motion.fastEffectsSpec<Float>()
    val fastSpatial = motion.fastSpatialSpec<Float>()
    val trailingSlot: (@Composable () -> Unit)? = if (showProgress || trailing != null) {
        {
            AnimatedContent(
                targetState = showProgress,
                transitionSpec = {
                    (fadeIn(fastEffects) + scaleIn(fastSpatial, initialScale = 0.9f)) togetherWith
                        (fadeOut(fastEffects) + scaleOut(fastSpatial, targetScale = 0.9f))
                },
                label = "settingsTrailing",
            ) { progress ->
                if (progress) {
                    LoadingIndicator(modifier = Modifier.size(32.dp))
                } else {
                    trailing?.invoke()
                }
            }
        }
    } else {
        null
    }

    val baseModifier = if (showProgress && progressDescription != null) {
        Modifier
            .politeLiveRegion()
            .semantics { stateDescription = progressDescription }
    } else {
        Modifier
    }
    val rowModifier = if (enabled) {
        baseModifier
    } else {
        baseModifier
            .alpha(0.38f)
            .semantics { disabled() }
    }

    SegmentedRow(
        index = index,
        count = count,
        modifier = rowModifier,
        // A row that shows progress is mid-operation: a second tap must not start another.
        onClick = if (enabled) {
            { if (!showProgress) onClick() }
        } else {
            null
        },
        leading = leading,
        supporting = supporting?.let { text -> { Text(text) } },
        trailing = trailingSlot,
        headline = { Text(text = label, color = labelColor) },
    )
}

@Composable
internal fun SettingsInfoRow(
    index: Int,
    count: Int,
    label: String,
    supporting: String,
    leading: @Composable () -> Unit,
) {
    SegmentedRow(
        index = index,
        count = count,
        onClick = null,
        leading = leading,
        supporting = { Text(supporting) },
        headline = { Text(label) },
    )
}

/**
 * A clickable row plus an independently-clickable Switch gives TalkBack two focus targets
 * for one setting, so the Switch itself is purely visual (`onCheckedChange = null`).
 */
@Composable
internal fun SettingsToggleRow(
    index: Int,
    count: Int,
    label: String,
    supporting: String,
    leading: @Composable () -> Unit,
    checked: Boolean?,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val rowModifier = if (enabled) {
        Modifier
    } else {
        Modifier
            .alpha(0.38f)
            .semantics { disabled() }
    }
    SegmentedRow(
        index = index,
        count = count,
        modifier = rowModifier,
        checked = checked ?: false,
        onCheckedChange = if (enabled) {
            checked?.let {
                { next ->
                    haptic.performHapticFeedback(
                        if (next) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
                    )
                    onCheckedChange(next)
                }
            }
        } else {
            null
        },
        leading = leading,
        supporting = { Text(supporting) },
        trailing = {
            if (checked != null) {
                Switch(
                    checked = checked,
                    onCheckedChange = null,
                    enabled = enabled,
                    thumbContent = if (checked) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                modifier = Modifier.size(SwitchDefaults.IconSize),
                            )
                        }
                    } else {
                        null
                    },
                )
            } else {
                // Reserve standard Material 3 Switch bounds while loading so the row
                // never shifts layout or flashes an opposite switch position.
                Spacer(Modifier.size(width = 52.dp, height = 32.dp))
            }
        },
        headline = { Text(label) },
    )
}

@Composable
internal fun ChevronIcon() {
    // KeyboardArrowRight is AutoMirrored, so RTL (Arabic) points "deeper".
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
    )
}
