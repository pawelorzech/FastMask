package com.fastmask.ui.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
fun DialogTextButton(
    text: String,
    onClick: () -> Unit,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
) {
    DialogTextButton(
        onClick = onClick,
        color = color,
        enabled = enabled,
    ) {
        Text(text)
    }
}

@Composable
fun DialogTextButton(
    onClick: () -> Unit,
    color: Color = Color.Unspecified,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        shapes = ButtonDefaults.shapes(),
        colors = if (color == Color.Unspecified) {
            ButtonDefaults.textButtonColors()
        } else {
            ButtonDefaults.textButtonColors(contentColor = color)
        },
        content = content,
    )
}
