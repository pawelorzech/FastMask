package com.fastmask.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SiteLinkResolver
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.components.MaskDescriptionField
import com.fastmask.ui.components.MaskDomainField
import com.fastmask.ui.components.MaskUrlField
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.util.RelativeTime

@Composable
internal fun DetailMetadata(
    email: MaskedEmail,
    modifier: Modifier = Modifier,
) {
    val dash = "—"
    val rows = listOf(
        stringResource(R.string.email_detail_created) to
            (email.createdAt?.let { RelativeTime.full(it) } ?: dash),
        stringResource(R.string.email_detail_last_message) to
            (email.lastMessageAt?.let { RelativeTime.full(it) } ?: stringResource(R.string.time_never)),
        stringResource(R.string.email_detail_created_by) to (email.createdBy ?: dash),
    )
    Box(modifier = modifier) {
        SegmentedGroup(count = rows.size) { index ->
            val (label, value) = rows[index]
            SegmentedRow(
                index = index,
                count = rows.size,
                supporting = {
                    SelectionContainer {
                        Text(
                            text = value,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun EditFields(
    uiState: MaskedEmailDetailUiState,
    onDescriptionChange: (String) -> Unit,
    onForDomainChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onSaveChanges: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSite: (String) -> Unit = {},
) {
    val descriptionFocus = remember { FocusRequester() }
    val domainFocus = remember { FocusRequester() }
    val urlFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val enabled = !uiState.isUpdating && !uiState.isDeleting && !uiState.isRotating
    val resolvedDomainUrl = remember(uiState.editedForDomain) {
        SiteLinkResolver.resolveDomainUrl(uiState.editedForDomain)
    }
    val resolvedUrl = remember(uiState.editedUrl) {
        SiteLinkResolver.resolveWebUrl(uiState.editedUrl)
    }
    val openDomainLabel = stringResource(R.string.email_detail_open_domain)
    val openUrlLabel = stringResource(R.string.email_detail_open_url)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        MaskDescriptionField(
            value = uiState.editedDescription,
            onValueChange = onDescriptionChange,
            label = stringResource(R.string.email_detail_description_label),
            enabled = enabled,
            onNext = { domainFocus.requestFocus() },
            modifier = Modifier.focusRequester(descriptionFocus),
        )
        MaskDomainField(
            value = uiState.editedForDomain,
            onValueChange = onForDomainChange,
            label = stringResource(R.string.email_detail_domain_label),
            enabled = enabled,
            onNext = { urlFocus.requestFocus() },
            modifier = Modifier.focusRequester(domainFocus),
            trailingIcon = resolvedDomainUrl?.let { targetUrl ->
                {
                    OpenSiteFieldIconButton(
                        label = openDomainLabel,
                        enabled = enabled,
                        onClick = { onOpenSite(targetUrl) },
                    )
                }
            },
        )
        MaskUrlField(
            value = uiState.editedUrl,
            onValueChange = onUrlChange,
            label = stringResource(R.string.email_detail_url_label),
            enabled = enabled,
            onDone = {
                if (uiState.hasChanges && enabled) {
                    onSaveChanges()
                } else {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                }
            },
            modifier = Modifier.focusRequester(urlFocus),
            trailingIcon = resolvedUrl?.let { targetUrl ->
                {
                    OpenSiteFieldIconButton(
                        label = openUrlLabel,
                        enabled = enabled,
                        onClick = { onOpenSite(targetUrl) },
                    )
                }
            },
        )
    }
}

@Composable
private fun OpenSiteFieldIconButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    ActionTooltip(label = label) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = label,
            )
        }
    }
}
