package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SwipeLeft
import androidx.compose.material.icons.outlined.SwipeRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.SwipeAction
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.DialogTextButton

internal data class SwipeDirectionUi(
    @StringRes val startToEndTitle: Int,
    val startToEndIcon: ImageVector,
    @StringRes val endToStartTitle: Int,
    val endToStartIcon: ImageVector,
)

// The two settings are start/end based and the rows name a physical direction, which flips in RTL.
internal fun swipeDirectionUi(rtl: Boolean): SwipeDirectionUi = SwipeDirectionUi(
    startToEndTitle = if (rtl) R.string.settings_swipe_left else R.string.settings_swipe_right,
    startToEndIcon = if (rtl) Icons.Outlined.SwipeLeft else Icons.Outlined.SwipeRight,
    endToStartTitle = if (rtl) R.string.settings_swipe_right else R.string.settings_swipe_left,
    endToStartIcon = if (rtl) Icons.Outlined.SwipeRight else Icons.Outlined.SwipeLeft,
)

@get:StringRes
internal val SwipeAction.labelRes: Int
    get() = when (this) {
        SwipeAction.TOGGLE_STATE -> R.string.swipe_action_toggle_state
        SwipeAction.PIN_UNPIN -> R.string.swipe_action_pin_unpin
        SwipeAction.ARCHIVE -> R.string.swipe_action_archive
        SwipeAction.NONE -> R.string.swipe_action_none
    }

@Composable
internal fun SwipeActionPickerDialog(
    title: String,
    icon: ImageVector,
    selected: SwipeAction,
    onSelect: (SwipeAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, contentDescription = null) },
        title = { Text(title) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                SwipeAction.entries.forEach { action ->
                    val isSelected = action == selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                                    onSelect(action)
                                },
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = isSelected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = stringResource(action.labelRes),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmButton = {
            DialogTextButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    )
}
