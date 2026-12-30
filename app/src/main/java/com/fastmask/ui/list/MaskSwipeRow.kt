package com.fastmask.ui.list

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SwipeAction
import com.fastmask.ui.components.expressive.segmentedShape
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

internal const val SWIPE_THRESHOLD_ICON_SCALE = 1.18f

@Composable
internal fun SwipeableMaskRow(
    email: MaskedEmail,
    index: Int,
    count: Int,
    selectionMode: Boolean,
    isPinned: Boolean,
    swipeStartToEnd: SwipeAction,
    swipeEndToStart: SwipeAction,
    onTogglePin: ((MaskedEmail) -> Unit)?,
    onToggleState: ((MaskedEmail) -> Unit)?,
    onRequestArchive: ((MaskedEmail) -> Unit)?,
    modifier: Modifier = Modifier,
    onCopy: ((MaskedEmail) -> Boolean)? = null,
    isPending: Boolean = false,
    content: @Composable () -> Unit,
) {
    val swipeAllowed = !selectionMode && !isPending && email.state != EmailState.DELETED
    val canSwipeStartToEnd = swipeAllowed && swipeStartToEnd.hasHandler(onCopy, onTogglePin, onToggleState, onRequestArchive)
    val canSwipeEndToStart = swipeAllowed && swipeEndToStart.hasHandler(onCopy, onTogglePin, onToggleState, onRequestArchive)

    val haptic = LocalHapticFeedback.current
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    // Ephemeral swipe state: never persist a dismissed anchor across disposal/restoration
    // (SaveableStateHolder / LazyColumn recycling / filter or section changes) so a restored row
    // always starts Settled and cannot re-fire onDismiss.
    val positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold
    val dismissState = remember(email.id, positionalThreshold) {
        SwipeToDismissBoxState(
            initialValue = SwipeToDismissBoxValue.Settled,
            positionalThreshold = positionalThreshold,
        )
    }
    var thresholdHapticFired by remember(email.id) { mutableStateOf(false) }
    var isSettling by remember(email.id) { mutableStateOf(false) }
    var settlingDirection by remember(email.id) { mutableStateOf(SwipeToDismissBoxValue.Settled) }
    var settlingAction by remember(email.id) { mutableStateOf<SwipeAction?>(null) }

    LaunchedEffect(dismissState.targetValue) {
        val target = dismissState.targetValue
        if (target != SwipeToDismissBoxValue.Settled) {
            if (!thresholdHapticFired) {
                haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                thresholdHapticFired = true
            }
        } else {
            thresholdHapticFired = false
        }
    }

    // If swiping becomes disallowed (e.g. an external mutation flips isPending=true or selection
    // mode starts) while the row is displaced/dismissed and not running our own settle animation,
    // snap it back to Settled so it cannot remain stuck off-axis.
    LaunchedEffect(swipeAllowed, isSettling) {
        if (!swipeAllowed && !isSettling) {
            val needsSettle =
                dismissState.currentValue != SwipeToDismissBoxValue.Settled ||
                    dismissState.targetValue != SwipeToDismissBoxValue.Settled ||
                    dismissState.settledValue != SwipeToDismissBoxValue.Settled ||
                    dismissState.dismissDirection != SwipeToDismissBoxValue.Settled
            if (needsSettle) {
                dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            }
        }
    }

    val shape = segmentedShape(index, count)

    fun startSettle(
        direction: SwipeToDismissBoxValue,
        action: SwipeAction?,
        snapImmediately: Boolean,
    ) {
        isSettling = true
        settlingDirection = direction
        settlingAction = action
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (snapImmediately) {
                    dismissState.snapTo(SwipeToDismissBoxValue.Settled)
                } else {
                    dismissState.reset()
                }
            } finally {
                isSettling = false
                settlingDirection = SwipeToDismissBoxValue.Settled
                settlingAction = null
            }
        }
    }

    // SwipeToDismissBox re-runs its effect when the onDismiss instance changes. The action changes
    // `email`, so a lambda that captures it would fire twice: keep one instance for the row's life.
    val latestOnDismiss by rememberUpdatedState<(SwipeToDismissBoxValue) -> Unit> { direction ->
        if (direction == SwipeToDismissBoxValue.Settled || isSettling) return@rememberUpdatedState
        val action = when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> swipeStartToEnd.takeIf { canSwipeStartToEnd }
            SwipeToDismissBoxValue.EndToStart -> swipeEndToStart.takeIf { canSwipeEndToStart }
            SwipeToDismissBoxValue.Settled -> null
        }
        if (action == null) {
            // Even when swiping is currently disabled (e.g. isPending flipped true right at commit),
            // never leave a dismissed row stuck off-screen.
            startSettle(direction = direction, action = null, snapImmediately = true)
            return@rememberUpdatedState
        }
        if (!thresholdHapticFired) {
            haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        }
        thresholdHapticFired = false
        val snapImmediately = reducedMotion || action == SwipeAction.ARCHIVE
        // Start transient row settle (snap for archive/reduced-motion, spring for in-place)
        // independently of the authoritative action dispatch below, so disposing the row mid-spring
        // (navigation, filter change, scroll) cancels only the visual return and never drops the action.
        startSettle(direction = direction, action = action, snapImmediately = snapImmediately)
        action.invoke(
            email = email,
            onCopy = onCopy,
            onTogglePin = onTogglePin,
            onToggleState = onToggleState,
            onRequestArchive = onRequestArchive,
        )
    }
    val onDismiss = remember(email.id) { { direction: SwipeToDismissBoxValue -> latestOnDismiss(direction) } }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = canSwipeStartToEnd || (isSettling && settlingDirection == SwipeToDismissBoxValue.StartToEnd),
        enableDismissFromEndToStart = canSwipeEndToStart || (isSettling && settlingDirection == SwipeToDismissBoxValue.EndToStart),
        gesturesEnabled = !isSettling && (canSwipeStartToEnd || canSwipeEndToStart),
        onDismiss = onDismiss,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val action = when (direction) {
                SwipeToDismissBoxValue.StartToEnd ->
                    if (isSettling && settlingDirection == direction) settlingAction else swipeStartToEnd.takeIf { canSwipeStartToEnd }
                SwipeToDismissBoxValue.EndToStart ->
                    if (isSettling && settlingDirection == direction) settlingAction else swipeEndToStart.takeIf { canSwipeEndToStart }
                SwipeToDismissBoxValue.Settled -> null
            }
            if (action == null) {
                Box(modifier = Modifier.fillMaxSize())
            } else {
                val isThresholdReached = dismissState.targetValue != SwipeToDismissBoxValue.Settled
                SwipeActionBackground(
                    action = action,
                    email = email,
                    isPinned = isPinned,
                    direction = direction,
                    isThresholdReached = isThresholdReached,
                    reducedMotion = reducedMotion,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(shape),
                )
            }
        },
        content = { content() },
    )
}

@Composable
internal fun SwipeActionBackground(
    action: SwipeAction,
    email: MaskedEmail,
    isPinned: Boolean,
    direction: SwipeToDismissBoxValue,
    isThresholdReached: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeContainerColor: Color
    val activeContentColor: Color
    val icon = when (action) {
        SwipeAction.TOGGLE_STATE -> {
            activeContainerColor = MaterialTheme.colorScheme.primaryContainer
            activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer
            if (email.state.isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow
        }
        SwipeAction.PIN_UNPIN -> {
            activeContainerColor = MaterialTheme.colorScheme.secondaryContainer
            activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer
            if (isPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin
        }
        SwipeAction.COPY -> {
            activeContainerColor = MaterialTheme.colorScheme.tertiaryContainer
            activeContentColor = MaterialTheme.colorScheme.onTertiaryContainer
            Icons.Filled.ContentCopy
        }
        SwipeAction.ARCHIVE -> {
            activeContainerColor = MaterialTheme.colorScheme.errorContainer
            activeContentColor = MaterialTheme.colorScheme.onErrorContainer
            Icons.Filled.Archive
        }
        SwipeAction.NONE -> return
    }
    val label = when (action) {
        SwipeAction.TOGGLE_STATE -> stringResource(
            if (email.state.isActive) R.string.swipe_label_pause else R.string.list_bulk_enable,
        )
        SwipeAction.PIN_UNPIN -> stringResource(
            if (isPinned) R.string.action_unpin else R.string.action_pin,
        )
        SwipeAction.COPY -> stringResource(R.string.list_copy_action)
        SwipeAction.ARCHIVE -> stringResource(R.string.swipe_action_archive)
        SwipeAction.NONE -> return
    }

    val targetContainerColor = if (isThresholdReached) {
        activeContainerColor
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val targetContentColor = if (isThresholdReached) {
        activeContentColor
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val motion = MaterialTheme.motionScheme
    val containerColor = if (reducedMotion) {
        targetContainerColor
    } else {
        animateColorAsState(
            targetValue = targetContainerColor,
            animationSpec = motion.fastEffectsSpec(),
            label = "swipeActionContainerColor",
        ).value
    }
    val contentColor = if (reducedMotion) {
        targetContentColor
    } else {
        animateColorAsState(
            targetValue = targetContentColor,
            animationSpec = motion.fastEffectsSpec(),
            label = "swipeActionContentColor",
        ).value
    }
    val iconScale = if (reducedMotion) {
        1f
    } else {
        animateFloatAsState(
            targetValue = if (isThresholdReached) SWIPE_THRESHOLD_ICON_SCALE else 1f,
            animationSpec = motion.fastSpatialSpec(),
            label = "swipeActionIconScale",
        ).value
    }

    val iconModifier = Modifier.graphicsLayer {
        scaleX = iconScale
        scaleY = iconScale
    }

    val isStartToEnd = direction == SwipeToDismissBoxValue.StartToEnd
    Box(
        modifier = modifier
            .background(containerColor)
            .padding(horizontal = 20.dp),
        contentAlignment = if (isStartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (isStartToEnd) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = iconModifier,
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                )
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                )
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = iconModifier,
                )
            }
        }
    }
}

private fun SwipeAction.hasHandler(
    onCopy: ((MaskedEmail) -> Boolean)?,
    onTogglePin: ((MaskedEmail) -> Unit)?,
    onToggleState: ((MaskedEmail) -> Unit)?,
    onRequestArchive: ((MaskedEmail) -> Unit)?,
): Boolean = when (this) {
    SwipeAction.TOGGLE_STATE -> onToggleState != null
    SwipeAction.PIN_UNPIN -> onTogglePin != null
    SwipeAction.COPY -> onCopy != null
    SwipeAction.ARCHIVE -> onRequestArchive != null
    SwipeAction.NONE -> false
}

private fun SwipeAction.invoke(
    email: MaskedEmail,
    onCopy: ((MaskedEmail) -> Boolean)?,
    onTogglePin: ((MaskedEmail) -> Unit)?,
    onToggleState: ((MaskedEmail) -> Unit)?,
    onRequestArchive: ((MaskedEmail) -> Unit)?,
) {
    when (this) {
        SwipeAction.TOGGLE_STATE -> onToggleState?.invoke(email)
        SwipeAction.PIN_UNPIN -> onTogglePin?.invoke(email)
        SwipeAction.COPY -> onCopy?.invoke(email)
        SwipeAction.ARCHIVE -> onRequestArchive?.invoke(email)
        SwipeAction.NONE -> Unit
    }
}
