package com.fastmask.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion

enum class MediumActionButtonStyle {
    Filled,
    Tonal,
    Outlined,
}

@Composable
fun MediumActionButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: MediumActionButtonStyle = MediumActionButtonStyle.Filled,
    enabled: Boolean = true,
    fillMaxWidth: Boolean = true,
    maxLines: Int = 1,
    labelModifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val buttonModifier = modifier
        .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
        .heightIn(min = height)
        .widthIn(min = 48.dp)
    val shapes = ButtonDefaults.shapes()
    val contentPadding = ButtonDefaults.contentPaddingFor(height)
    val content: @Composable () -> Unit = {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ButtonDefaults.iconSpacingFor(height)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                maxLines = maxLines,
                overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = labelModifier,
            )
        }
    }

    Button(
        onClick = onClick,
        modifier = buttonModifier,
        enabled = enabled,
        shapes = shapes,
        colors = when (style) {
            MediumActionButtonStyle.Filled -> ButtonDefaults.buttonColors()
            MediumActionButtonStyle.Tonal -> ButtonDefaults.filledTonalButtonColors()
            MediumActionButtonStyle.Outlined -> ButtonDefaults.outlinedButtonColors()
        },
        elevation = when (style) {
            MediumActionButtonStyle.Filled -> ButtonDefaults.buttonElevation()
            MediumActionButtonStyle.Tonal -> ButtonDefaults.filledTonalButtonElevation()
            MediumActionButtonStyle.Outlined -> null
        },
        border = when (style) {
            MediumActionButtonStyle.Outlined -> ButtonDefaults.outlinedButtonBorder(enabled)
            MediumActionButtonStyle.Filled, MediumActionButtonStyle.Tonal -> null
        },
        contentPadding = contentPadding,
    ) { content() }
}

@Composable
fun CopyEmailButton(
    copied: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    fillMaxWidth: Boolean = true,
) {
    // Copying is the screen's most repeated action: the state flips at once and the haptic
    // (fired by the caller) is the confirmation. No transition here, in either direction.
    MediumActionButton(
        text = stringResource(
            if (copied) R.string.email_detail_copied else R.string.email_detail_copy_email,
        ),
        icon = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
        onClick = onClick,
        modifier = modifier,
        style = MediumActionButtonStyle.Filled,
        fillMaxWidth = fillMaxWidth,
        labelModifier = Modifier.politeLiveRegion(),
    )
}
