package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.components.MaskField

@Composable
internal fun DefaultPrefixDialog(
    currentPrefix: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(currentPrefix) { mutableStateOf(currentPrefix) }
    val onContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val randomText = stringResource(R.string.create_email_preview_random)
    val suffix = stringResource(R.string.create_email_preview_suffix)

    val previewAddress = remember(draft, onContainer, onSurfaceVariant, randomText, suffix) {
        buildAnnotatedString {
            if (draft.isEmpty()) {
                withStyle(SpanStyle(color = onSurfaceVariant, fontStyle = FontStyle.Italic)) {
                    append(randomText)
                }
            } else {
                withStyle(SpanStyle(color = onContainer, fontWeight = FontWeight.SemiBold)) {
                    append(draft)
                }
            }
            withStyle(SpanStyle(color = onSurfaceVariant)) {
                append(suffix)
            }
        }
    }

    HingeAwareAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null) },
        title = { Text(stringResource(R.string.settings_default_prefix_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .semantics(mergeDescendants = true) {},
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.create_email_preview_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = previewAddress,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                MaskField(
                    value = draft,
                    onValueChange = { draft = MaskPrefix.sanitize(it).take(MaskPrefix.MAX_LENGTH) },
                    filter = { MaskPrefix.sanitize(it).take(MaskPrefix.MAX_LENGTH) },
                    label = stringResource(R.string.create_email_prefix_label),
                    placeholder = stringResource(R.string.create_email_prefix_placeholder),
                    supporting = stringResource(R.string.create_email_prefix_hint),
                    enabled = true,
                    trailingIcon = if (draft.isNotEmpty()) {
                        {
                            IconButton(onClick = { draft = "" }) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.settings_default_prefix_clear_cd),
                                )
                            }
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onSave(draft) }),
                )
                Text(
                    text = stringResource(R.string.settings_default_prefix_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            DialogTextButton(
                text = stringResource(R.string.settings_default_prefix_clear),
                onClick = { onSave("") },
                enabled = currentPrefix.isNotEmpty(),
            )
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
