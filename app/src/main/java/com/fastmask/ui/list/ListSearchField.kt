package com.fastmask.ui.list

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.adaptive.ActionTooltip

@Composable
internal fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onSearchSubmit: () -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val currentOnSearchSubmit by rememberUpdatedState(onSearchSubmit)
    val currentOnFocusChanged by rememberUpdatedState(onFocusChanged)
    LaunchedEffect(focused) {
        currentOnFocusChanged(focused)
    }
    val corner by animateDpAsState(
        targetValue = if (focused) 16.dp else 28.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "searchCorner",
    )
    // Spatial springs overshoot; a negative corner radius is invalid.
    val shape = RoundedCornerShape(corner.coerceAtLeast(0.dp))
    val searchLabel = stringResource(R.string.email_list_search_placeholder)

    // The query stays hoisted in the ViewModel (Escape, back and the empty state
    // clear it from outside, and it is length-bounded there), so the field state
    // mirrors it both ways: edits flow out, outside changes flow back in.
    // While typing fast, the query comes back a frame late; values the field sent
    // itself and that have not echoed back yet are remembered, so a late echo is
    // never mistaken for an outside change (which would drop the newer keystrokes).
    val state = rememberTextFieldState(query)
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)
    val unechoed = remember { ArrayDeque<String>() }
    val initialQuery = remember { query }
    LaunchedEffect(state) {
        var first = true
        snapshotFlow { state.text.toString() }.collect { text ->
            // snapshotFlow replays the starting text. That is not an edit the ViewModel has to
            // echo; queued, it would later pass for the echo of an outside clear to "".
            if (first) {
                first = false
                if (text == initialQuery) return@collect
            }
            unechoed.addLast(text)
            currentOnQueryChange(text)
        }
    }
    LaunchedEffect(query) {
        val echo = unechoed.indexOf(query)
        if (query == state.text.toString()) {
            // Field and query agree: whatever is still queued can only be stale
            // (conflated emissions), and would swallow the next outside clear.
            unechoed.clear()
        } else if (echo >= 0) {
            repeat(echo + 1) { unechoed.removeFirst() }
        } else {
            unechoed.clear()
            if (query != state.text.toString()) state.setTextAndPlaceCursorAtEnd(query)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(
                if (focused) {
                    Modifier.border(
                        width = 1.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                        shape = shape,
                    )
                } else {
                    Modifier
                },
            )
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = if (focused) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(12.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            BasicTextField(
                state = state,
                lineLimits = TextFieldLineLimits.SingleLine,
                // Same bound the ViewModel applies, so a paste over it never leaves the
                // field longer than the query it filters by.
                inputTransformation = InputTransformation.maxLengthTrim(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH),
                interactionSource = interaction,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = {
                    currentOnSearchSubmit()
                    focusManager.clearFocus()
                },
                // Visual-only placeholder gives TalkBack nothing to announce for
                // this field — label it explicitly.
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                    .semantics { contentDescription = searchLabel },
            )
            if (state.text.isEmpty()) {
                Text(
                    text = searchLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // Appears with the first keystroke and goes with the last: keyboard-driven, so no motion.
        if (state.text.isNotEmpty()) {
            val clearLabel = stringResource(R.string.email_list_clear_search)
            ActionTooltip(label = clearLabel) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        state.clearText()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = clearLabel,
                    )
                }
            }
        }
    }
}
