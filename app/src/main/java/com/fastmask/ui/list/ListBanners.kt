package com.fastmask.ui.list

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.theme.LocalReducedMotion

@Composable
internal fun OfflineBanner(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ListGutter, vertical = 4.dp)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            // The one banner that changes what the data MEANS (these masks may no
            // longer exist), so it announces itself as one phrase when it appears.
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = text
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun WorkflowTipCard(
    tip: WorkflowTip,
    stepNumber: Int,
    totalSteps: Int,
    onActionClick: (() -> Unit)?,
    onNextTip: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissDesc = stringResource(R.string.list_tip_dismiss_cd)
    val nextLabel = stringResource(R.string.list_tip_next)
    val reducedMotion = LocalReducedMotion.current
    val motion = MaterialTheme.motionScheme
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val enterSpatial = motion.defaultSpatialSpec<IntOffset>()
    val exitSpatial = motion.fastSpatialSpec<IntOffset>()
    val sizeSpec = motion.defaultSpatialSpec<IntSize>()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ListGutter, vertical = 4.dp)
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 10.dp)
            .testTag("workflow_tip_card"),
    ) {
        AnimatedContent(
            targetState = tip,
            transitionSpec = {
                if (reducedMotion) {
                    (EnterTransition.None togetherWith ExitTransition.None).using(null)
                } else {
                    val enter = slideIntoContainer(
                        towards = SlideDirection.Start,
                        animationSpec = enterSpatial,
                    ) { it / 12 } + fadeIn(enterEffects)
                    val exit = slideOutOfContainer(
                        towards = SlideDirection.Start,
                        animationSpec = exitSpatial,
                    ) { it / 12 } + fadeOut(exitEffects)
                    (enter togetherWith exit).using(
                        SizeTransform(clip = false) { _, _ -> sizeSpec },
                    )
                }
            },
            label = "workflowTipContent",
            modifier = Modifier.fillMaxWidth(),
        ) { activeTip ->
            // AnimatedContent keeps outgoing and incoming tip content mounted during the
            // crossfade; strip the exiting instance out of the accessibility tree so screen
            // readers never read duplicate tip text.
            val isEntering = transition.targetState == EnterExitState.Visible
            val activeStepNumber = if (activeTip == tip) stepNumber else activeTip.ordinal + 1
            val activeStepText = stringResource(
                R.string.list_tip_step_indicator,
                activeStepNumber,
                totalSteps,
            )
            var lastHasAction by remember(activeTip) { mutableStateOf(onActionClick != null) }
            if (activeTip == tip) {
                lastHasAction = onActionClick != null
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isEntering) Modifier else Modifier.clearAndSetSemantics { }),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(end = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = activeTip.icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(activeTip.titleRes),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = activeStepText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = stringResource(activeTip.bodyRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (lastHasAction) {
                        FilledTonalButton(
                            onClick = {
                                if (isEntering) {
                                    onActionClick?.invoke()
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("workflow_tip_action"),
                        ) {
                            Text(
                                text = stringResource(activeTip.actionLabelRes),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    TextButton(
                        onClick = {
                            if (isEntering) {
                                onNextTip()
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("workflow_tip_next"),
                    ) {
                        Text(
                            text = nextLabel,
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("workflow_tip_dismiss"),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = dismissDesc,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
internal fun HygieneBanner(
    totalFlaggedCount: Int,
    onReview: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val title = pluralStringResource(
        R.plurals.list_hygiene_banner_title,
        totalFlaggedCount,
        totalFlaggedCount,
    )
    val reviewLabel = stringResource(R.string.list_hygiene_banner_review)
    val dismissDesc = stringResource(R.string.list_hygiene_banner_dismiss_cd)
    val stacked = LocalDensity.current.fontScale >= HYGIENE_BANNER_STACKED_FONT_SCALE

    val containerModifier = modifier
        .fillMaxWidth()
        .padding(horizontal = ListGutter, vertical = 4.dp)
        .clip(MaterialTheme.shapes.large)
        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .then(if (enabled) Modifier.testTag("hygiene_banner") else Modifier.clearAndSetSemantics { })

    if (stacked) {
        Column(
            modifier = containerModifier
                .padding(start = 16.dp, top = 4.dp, end = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.CleaningServices,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = {
                        if (enabled) {
                            onDismiss()
                        }
                    },
                    enabled = enabled,
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("hygiene_banner_dismiss"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = dismissDesc,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            FilledTonalButton(
                onClick = {
                    if (enabled) {
                        onReview()
                    }
                },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .testTag("hygiene_banner_review"),
            ) {
                Text(
                    text = reviewLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    } else {
        Row(
            modifier = containerModifier
                .padding(start = 12.dp, top = 2.dp, end = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.CleaningServices,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp),
            )
            FilledTonalButton(
                onClick = {
                    if (enabled) {
                        onReview()
                    }
                },
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp)
                    .testTag("hygiene_banner_review"),
            ) {
                Text(
                    text = reviewLabel,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                )
            }
            IconButton(
                onClick = {
                    if (enabled) {
                        onDismiss()
                    }
                },
                enabled = enabled,
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("hygiene_banner_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = dismissDesc,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private const val HYGIENE_BANNER_STACKED_FONT_SCALE = 1.5f
