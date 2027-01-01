package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.components.expressive.MaskAvatar
import com.fastmask.ui.components.expressive.SegmentedRow

internal const val ROW_METADATA_PREVIEW_TAG = "row_metadata_preview"
private const val SAMPLE_PREVIEW_EMAIL = "shop.a7k2@fastmail.com"
private const val SAMPLE_PREVIEW_DOMAIN = "acme.com"

@get:StringRes
internal val RowMetadataField.labelRes: Int
    get() = when (this) {
        RowMetadataField.DOMAIN -> R.string.settings_row_metadata_domain
        RowMetadataField.STATE -> R.string.settings_row_metadata_state
        RowMetadataField.TIME -> R.string.settings_row_metadata_time
        RowMetadataField.NOTE -> R.string.settings_row_metadata_note
    }

@Composable
internal fun rowMetadataSummary(fields: Set<RowMetadataField>): String = when {
    fields.isEmpty() -> stringResource(R.string.settings_row_metadata_address_only)
    fields.size == RowMetadataField.entries.size -> stringResource(R.string.settings_row_metadata_all)
    else -> RowMetadataField.entries
        .filter { it in fields }
        .map { stringResource(it.labelRes) }
        .joinToString(", ")
}

@Composable
internal fun RowMetadataDialog(
    selected: Set<RowMetadataField>,
    onSave: (Set<RowMetadataField>) -> Unit,
    onDismiss: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var draftSerialized by rememberSaveable(selected) {
        mutableStateOf(RowMetadataField.serialize(selected))
    }
    val draft = remember(draftSerialized) { RowMetadataField.parseStored(draftSerialized) }

    val previewStatus = stringResource(R.string.state_enabled)
    val previewTime = stringResource(R.string.settings_row_metadata_preview_time)
    val previewNote = stringResource(R.string.settings_row_metadata_preview_note)
    val previewSupporting = remember(draft, previewStatus, previewTime, previewNote) {
        listOfNotNull(
            SAMPLE_PREVIEW_DOMAIN.takeIf { RowMetadataField.DOMAIN in draft },
            previewStatus.takeIf { RowMetadataField.STATE in draft },
            previewTime.takeIf { RowMetadataField.TIME in draft },
            previewNote.takeIf { RowMetadataField.NOTE in draft },
        ).joinToString(" · ")
    }

    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_row_metadata)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.create_email_preview_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    SegmentedRow(
                        index = 0,
                        count = 1,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        modifier = Modifier.testTag(ROW_METADATA_PREVIEW_TAG),
                        leading = {
                            MaskAvatar(
                                seedText = SAMPLE_PREVIEW_EMAIL,
                                state = EmailState.ENABLED,
                                size = 40.dp,
                            )
                        },
                        supporting = if (previewSupporting.isNotEmpty()) {
                            {
                                Text(
                                    text = previewSupporting,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            null
                        },
                        trailing = {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null,
                            )
                        },
                        headline = {
                            Text(
                                text = SAMPLE_PREVIEW_EMAIL,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }

                Column {
                    RowMetadataField.entries.forEach { field ->
                        val isChecked = field in draft
                        SettingsCheckboxOptionRow(
                            label = stringResource(field.labelRes),
                            checked = isChecked,
                            onCheckedChange = { checked ->
                                haptic.performHapticFeedback(
                                    if (checked) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
                                )
                                val next = if (checked) draft + field else draft - field
                                draftSerialized = RowMetadataField.serialize(next)
                            },
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.settings_row_metadata_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
        },
        dismissButton = {
            DialogTextButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
        confirmButton = {
            DialogTextButton(
                text = stringResource(R.string.settings_default_prefix_save),
                onClick = { onSave(draft) },
            )
        },
    )
}

@Composable
private fun SettingsCheckboxOptionRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
