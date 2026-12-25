package com.fastmask.ui.list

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
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SwipeAction
import com.fastmask.ui.components.expressive.segmentedShape
import kotlinx.coroutines.launch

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
    val scope = rememberCoroutineScope()
    val dismissState = rememberSwipeToDismissBoxState()
    var thresholdHapticFired by remember { mutableStateOf(false) }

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

    val shape = segmentedShape(index, count)

    // SwipeToDismissBox re-runs its effect when the onDismiss instance changes. The action changes
    // `email`, so a lambda that captures it would fire twice: keep one instance for the row's life.
    val latestOnDismiss by rememberUpdatedState<(SwipeToDismissBoxValue) -> Unit> { direction ->
        val action = when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> swipeStartToEnd.takeIf { canSwipeStartToEnd }
            SwipeToDismissBoxValue.EndToStart -> swipeEndToStart.takeIf { canSwipeEndToStart }
            SwipeToDismissBoxValue.Settled -> null
        }
        if (action != null) {
            if (!thresholdHapticFired) {
                haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            }
            thresholdHapticFired = false
        }
        scope.launch {
            // Settle first, and at once: the action can move the row, and a row disposed while
            // still dismissed is restored dismissed and fires again.
            dismissState.snapTo(SwipeToDismissBoxValue.Settled)
            action?.invoke(
                email = email,
                onCopy = onCopy,
                onTogglePin = onTogglePin,
                onToggleState = onToggleState,
                onRequestArchive = onRequestArchive,
            )
        }
    }
    val onDismiss = remember { { direction: SwipeToDismissBoxValue -> latestOnDismiss(direction) } }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = canSwipeStartToEnd,
        enableDismissFromEndToStart = canSwipeEndToStart,
        gesturesEnabled = canSwipeStartToEnd || canSwipeEndToStart,
        onDismiss = onDismiss,
        backgroundContent = {
            val direction = dismissState.dismissDirection
            val action = when (direction) {
                SwipeToDismissBoxValue.StartToEnd -> swipeStartToEnd.takeIf { canSwipeStartToEnd }
                SwipeToDismissBoxValue.EndToStart -> swipeEndToStart.takeIf { canSwipeEndToStart }
                SwipeToDismissBoxValue.Settled -> null
            }
            if (action == null) {
                Box(modifier = Modifier.fillMaxSize())
            } else {
                SwipeActionBackground(
                    action = action,
                    email = email,
                    isPinned = isPinned,
                    direction = direction,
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
private fun SwipeActionBackground(
    action: SwipeAction,
    email: MaskedEmail,
    isPinned: Boolean,
    direction: SwipeToDismissBoxValue,
    modifier: Modifier = Modifier,
) {
    val containerColor: Color
    val contentColor: Color
    val icon = when (action) {
        SwipeAction.TOGGLE_STATE -> {
            containerColor = MaterialTheme.colorScheme.primaryContainer
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            if (email.state.isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow
        }
        SwipeAction.PIN_UNPIN -> {
            containerColor = MaterialTheme.colorScheme.secondaryContainer
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
            if (isPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin
        }
        SwipeAction.COPY -> {
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
            Icons.Filled.ContentCopy
        }
        SwipeAction.ARCHIVE -> {
            containerColor = MaterialTheme.colorScheme.errorContainer
            contentColor = MaterialTheme.colorScheme.onErrorContainer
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
                Icon(imageVector = icon, contentDescription = null, tint = contentColor)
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
                Icon(imageVector = icon, contentDescription = null, tint = contentColor)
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
