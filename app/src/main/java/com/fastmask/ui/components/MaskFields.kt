package com.fastmask.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.fastmask.R
import androidx.compose.foundation.selection.selectableGroup
import com.fastmask.ui.common.rememberEchoedText
import com.fastmask.ui.components.expressive.AdaptiveToggleGroup
import com.fastmask.ui.components.expressive.ExpressiveTextField
import com.fastmask.ui.components.expressive.connectedToggleShapes

/**
 * The label is part of the field; naming the node explicitly keeps it addressable by
 * label (TalkBack, instrumented tests), and an invalid entry puts its message on the
 * field's own node.
 */
@Composable
fun MaskField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    enabled: Boolean,
    keyboardOptions: KeyboardOptions,
    modifier: Modifier = Modifier,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    supporting: String? = null,
    isError: Boolean = false,
    trailingIcon: (@Composable () -> Unit)? = null,
    // What the owner does to typed text, applied here too so the field never shows what it rejects.
    filter: (String) -> String = { it },
) {
    val typed = rememberEchoedText(value)
    ExpressiveTextField(
        value = typed.text,
        onValueChange = {
            typed.type(filter(it))
            onValueChange(it)
        },
        enabled = enabled,
        isError = isError,
        errorText = if (isError) supporting else null,
        label = label,
        placeholder = placeholder,
        supportingText = supporting?.let { text -> { Text(text) } },
        trailingIcon = trailingIcon,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = label
            },
    )
}

const val MAX_DESCRIPTION_CHARS = 255

@Composable
fun MaskDescriptionField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
    onDone: (() -> Unit)? = null,
) = MaskField(
    value = value,
    // A one-line field that scrolls sideways for 300 characters is not a description: capped (the cap is ours, a
    // sane size for a label next to an address, not a documented Fastmail limit).
    onValueChange = { onValueChange(it.take(MAX_DESCRIPTION_CHARS)) },
    filter = { it.take(MAX_DESCRIPTION_CHARS) },
    label = label,
    placeholder = stringResource(R.string.mask_field_description_placeholder),
    enabled = enabled,
    keyboardOptions = KeyboardOptions(imeAction = imeAction),
    keyboardActions = KeyboardActions(
        onNext = { onNext() },
        onDone = onDone?.let { action -> { action() } },
    ),
    modifier = modifier,
)

@Composable
fun MaskDomainField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: (@Composable () -> Unit)? = null,
) = MaskField(
    value = value,
    onValueChange = onValueChange,
    label = label,
    placeholder = stringResource(R.string.mask_field_domain_placeholder),
    enabled = enabled,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
    keyboardActions = KeyboardActions(onNext = { onNext() }),
    modifier = modifier,
    trailingIcon = trailingIcon,
)

@Composable
fun MaskUrlField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) = MaskField(
    value = value,
    onValueChange = onValueChange,
    label = label,
    placeholder = stringResource(R.string.mask_field_url_placeholder),
    enabled = enabled,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = onDone?.let { action -> { action() } }),
    modifier = modifier,
    trailingIcon = trailingIcon,
)

/**
 * Exactly one option is always chosen, so this is a radio choice for screen readers
 * rather than two independent toggles.
 */
@Composable
private fun MaskStateToggle(
    label: String,
    checked: Boolean,
    shapes: ToggleButtonShapes,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val height = ButtonDefaults.MediumContainerHeight
    ToggleButton(
        checked = checked,
        onCheckedChange = { if (it && !checked) onSelect() },
        enabled = enabled,
        modifier = modifier
            .heightIn(min = height)
            .semantics { role = Role.RadioButton },
        shapes = shapes,
        contentPadding = ToggleButtonDefaults.contentPaddingFor(height),
    ) {
        AnimatedVisibility(
            visible = checked,
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
                expandHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()),
        ) {
            Box(modifier = Modifier.padding(end = ToggleButtonDefaults.IconSpacing)) {
                if (loading) {
                    LoadingIndicator(
                        modifier = Modifier.size(ToggleButtonDefaults.IconSize),
                        color = LocalContentColor.current,
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(ToggleButtonDefaults.IconSize),
                    )
                }
            }
        }
        Text(text = label, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * While a save is in flight the buttons ignore taps but stay visually enabled (no dimming flash
 * on the checked one). Say so to the accessibility tree instead of advertising a button that
 * does nothing.
 */
private fun Modifier.busySemantics(busy: Boolean): Modifier =
    if (busy) semantics { disabled() } else this

@Composable
fun EnabledDisabledToggle(
    activeSelected: Boolean,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    loading: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    AdaptiveToggleGroup(
        modifier = modifier.selectableGroup(),
        first = { toggleModifier, stacked ->
            MaskStateToggle(
                label = stringResource(R.string.state_enabled),
                checked = activeSelected,
                loading = loading && activeSelected,
                enabled = enabled,
                shapes = connectedToggleShapes(index = 0, count = 2, vertical = stacked),
                modifier = toggleModifier.busySemantics(busy),
                onSelect = {
                    if (!busy) {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onEnable()
                    }
                },
            )
        },
        second = { toggleModifier, stacked ->
            MaskStateToggle(
                label = stringResource(R.string.state_disabled),
                checked = !activeSelected,
                loading = loading && !activeSelected,
                enabled = enabled,
                shapes = connectedToggleShapes(index = 1, count = 2, vertical = stacked),
                modifier = toggleModifier.busySemantics(busy),
                onSelect = {
                    if (!busy) {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOff)
                        onDisable()
                    }
                },
            )
        },
    )
}

@Composable
fun rememberDiscardChangesGuard(isDirty: Boolean, onLeave: () -> Unit, isBusy: Boolean = false): () -> Unit {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    // [isBusy]: a request that cannot be taken back is in flight (create). Leaving now would close the screen while
    // the mask is still made on the server, and "discard" would be a lie, so Back and close do nothing until it ends.
    BackHandler(enabled = isDirty || isBusy) { if (!isBusy) showDialog = true }
    // The form can stop being dirty under an open dialog (reset in the two-pane workspace);
    // "discard your changes?" over nothing would be a ghost.
    LaunchedEffect(isDirty) { if (!isDirty) showDialog = false }
    if (showDialog && isDirty) {
        DiscardChangesDialog(
            onConfirm = { showDialog = false; onLeave() },
            onDismiss = { showDialog = false },
        )
    }
    return { if (isBusy) Unit else if (isDirty) showDialog = true else onLeave() }
}
