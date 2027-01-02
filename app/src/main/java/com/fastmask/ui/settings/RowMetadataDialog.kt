package com.fastmask.ui.settings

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
import com.fastmask.ui.common.formatRowMetadataSupporting
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.components.expressive.MaskAvatar
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.labelRes

private const val PREVIEW_EMAIL = "shop.a7k2@fastmail.com"
private const val PREVIEW_DOMAIN = "acme.com"
private val PREVIEW_STATE = EmailState.DISABLED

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
    selectedFields: Set<RowMetadataField>,
    onSave: (Set<RowMetadataField>) -> Unit,
    onDismiss: () -> Unit,
) {
    var encodedDraft by rememberSaveable(selectedFields) {
        mutableStateOf(RowMetadataField.encode(selectedFields))
    }
    val draft = RowMetadataField.fromStored(encodedDraft)
    val haptic = LocalHapticFeedback.current

    val previewState = stringResource(PREVIEW_STATE.labelRes)
    val previewTime = stringResource(R.string.settings_row_metadata_preview_time)
    val previewNote = stringResource(R.string.settings_row_metadata_preview_note)
    val previewSupporting = formatRowMetadataSupporting(
        visibleRowMetadata = draft,
        domain = PREVIEW_DOMAIN,
        state = PREVIEW_STATE,
        stateLabel = previewState,
        timeText = previewTime,
        note = previewNote,
    )

    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_row_metadata)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.create_email_preview_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                    SegmentedRow(
                        index = 0,
                        count = 1,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        modifier = Modifier.testTag("row_metadata_preview"),
                        leading = {
                            MaskAvatar(
                                seedText = PREVIEW_EMAIL,
                                state = PREVIEW_STATE,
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
                                text = PREVIEW_EMAIL,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }

                Column {
                    RowMetadataField.entries.forEach { field ->
                        val checked = field in draft
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { next ->
                                        haptic.performHapticFeedback(
                                            if (next) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff,
                                        )
                                        val updated = if (next) draft + field else draft - field
                                        encodedDraft = RowMetadataField.encode(updated)
                                    },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(field.labelRes),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.settings_row_metadata_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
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
