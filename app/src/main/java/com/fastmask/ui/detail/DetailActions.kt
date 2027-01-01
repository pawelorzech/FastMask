package com.fastmask.ui.detail

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.MediumActionButton
import com.fastmask.ui.components.MediumActionButtonStyle

private const val WatchRotateStackFontScale = 1.3f
private val WatchRotateActionGap = 8.dp
private val WatchRotateFitBuffer = 2.dp

@Composable
internal fun WatchAndRotateActions(
    watching: Boolean,
    canWatch: Boolean,
    canRotate: Boolean,
    onToggleWatch: () -> Unit,
    onRotate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val watchLabel = stringResource(
        if (watching) R.string.action_stop_watching else R.string.action_watch,
    )
    val watchedStateLabel = stringResource(R.string.filter_watched)
    val rotateLabel = stringResource(R.string.action_rotate_mask)
    val textStyle = MaterialTheme.typography.titleMedium
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val textMeasurer = rememberTextMeasurer()

    val watchSingleLineWidthPx = remember(textMeasurer, watchLabel, textStyle, density, layoutDirection) {
        textMeasurer.measure(
            text = watchLabel,
            style = textStyle,
            maxLines = 1,
            softWrap = false,
        ).size.width
    }
    val rotateSingleLineWidthPx = remember(textMeasurer, rotateLabel, textStyle, density, layoutDirection) {
        textMeasurer.measure(
            text = rotateLabel,
            style = textStyle,
            maxLines = 1,
            softWrap = false,
        ).size.width
    }

    val watchButton: @Composable (Modifier, Int) -> Unit = { buttonModifier, maxLines ->
        MediumActionButton(
            text = watchLabel,
            icon = if (watching) Icons.Filled.Notifications else Icons.Outlined.Notifications,
            onClick = { if (canWatch) onToggleWatch() },
            style = if (watching) MediumActionButtonStyle.Tonal else MediumActionButtonStyle.Outlined,
            enabled = canWatch,
            maxLines = maxLines,
            modifier = buttonModifier
                .politeLiveRegion()
                .semantics {
                    contentDescription = watchLabel
                    if (watching) {
                        stateDescription = watchedStateLabel
                    }
                },
        )
    }
    val rotateButton: @Composable (Modifier, Int) -> Unit = { buttonModifier, maxLines ->
        MediumActionButton(
            text = rotateLabel,
            icon = Icons.Filled.Autorenew,
            onClick = { if (canRotate) onRotate() },
            style = MediumActionButtonStyle.Outlined,
            enabled = canRotate,
            maxLines = maxLines,
            modifier = buttonModifier
                .semantics { contentDescription = rotateLabel },
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val height = ButtonDefaults.MediumContainerHeight
        val contentPadding = ButtonDefaults.contentPaddingFor(height)
        val availableLabelWidthPx = with(density) {
            val halfButtonWidth = (maxWidth - WatchRotateActionGap) / 2f
            val chromeWidth = contentPadding.calculateStartPadding(layoutDirection) +
                contentPadding.calculateEndPadding(layoutDirection) +
                ButtonDefaults.iconSizeFor(height) +
                ButtonDefaults.iconSpacingFor(height) +
                WatchRotateFitBuffer
            (halfButtonWidth - chromeWidth).roundToPx().coerceAtLeast(0)
        }
        val stackVertically = density.fontScale >= WatchRotateStackFontScale ||
            watchSingleLineWidthPx > availableLabelWidthPx ||
            rotateSingleLineWidthPx > availableLabelWidthPx

        if (stackVertically) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(WatchRotateActionGap),
            ) {
                watchButton(Modifier.fillMaxWidth(), Int.MAX_VALUE)
                rotateButton(Modifier.fillMaxWidth(), Int.MAX_VALUE)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(WatchRotateActionGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                watchButton(Modifier.weight(1f), 1)
                rotateButton(Modifier.weight(1f), 1)
            }
        }
    }
}

@Composable
internal fun ArchiveButton(
    deleting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val error = MaterialTheme.colorScheme.error
    val archiveDesc = stringResource(R.string.email_detail_delete)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            // The label is also the accessible name; spelled out so the button
            // stays addressable by name (TalkBack actions, instrumented tests).
            .semantics { contentDescription = archiveDesc },
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = error),
        border = BorderStroke(1.dp, error.copy(alpha = if (enabled) 1f else 0.38f)),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        ButtonLoadingLabel(
            loading = deleting,
            loadingDescription = stringResource(R.string.state_working),
            label = stringResource(R.string.email_detail_delete),
            icon = Icons.Filled.Archive,
            iconSize = ButtonDefaults.iconSizeFor(height),
            iconSpacing = ButtonDefaults.iconSpacingFor(height),
            textStyle = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun DeletePermanentlyButton(
    destroying: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val destroyLabel = stringResource(R.string.email_detail_destroy)
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .testTag("detail_delete_permanently")
            .semantics { contentDescription = destroyLabel },
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.error,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        ButtonLoadingLabel(
            loading = destroying,
            loadingDescription = stringResource(R.string.state_working),
            label = destroyLabel,
            icon = Icons.Filled.DeleteForever,
            iconSize = ButtonDefaults.iconSizeFor(height),
            iconSpacing = ButtonDefaults.iconSpacingFor(height),
            textStyle = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun EditActions(
    saving: Boolean,
    busy: Boolean,
    canSave: Boolean,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val cancelText = stringResource(R.string.action_cancel)
    val saveText = stringResource(R.string.email_detail_save)
    val workingDesc = stringResource(R.string.state_working)
    ButtonGroup(
        overflowIndicator = { menuState -> ButtonGroupDefaults.OverflowIndicator(menuState) },
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        customItem(
            buttonGroupContent = {
                val source = remember { MutableInteractionSource() }
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !busy,
                    interactionSource = source,
                    modifier = Modifier
                        .heightIn(min = height)
                        .animateWidth(source),
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(height),
                ) { Text(text = cancelText, style = MaterialTheme.typography.titleMedium) }
            },
            menuContent = { state ->
                DropdownMenuItem(
                    text = { Text(cancelText) },
                    onClick = { onCancel(); state.dismiss() },
                )
            },
        )
        customItem(
            buttonGroupContent = {
                val source = remember { MutableInteractionSource() }
                Button(
                    onClick = onSave,
                    enabled = canSave && !busy,
                    interactionSource = source,
                    modifier = Modifier
                        .heightIn(min = height)
                        .animateWidth(source),
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.contentPaddingFor(height),
                ) {
                    ButtonLoadingLabel(loading = saving, loadingDescription = workingDesc) {
                        Text(text = saveText, style = MaterialTheme.typography.titleMedium)
                    }
                }
            },
            menuContent = { state ->
                DropdownMenuItem(
                    text = { Text(saveText) },
                    enabled = canSave && !busy,
                    onClick = { onSave(); state.dismiss() },
                )
            },
        )
    }
}
