package com.fastmask.ui.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedRow

private const val StackButtonsFontScale = 1.3f

private data class RotateMaskSheetSnapshot(
    val email: MaskedEmail,
    val rotationState: RotateMaskUiState,
)

@Composable
internal fun RotateMaskBottomSheet(
    visible: Boolean,
    email: MaskedEmail?,
    rotationState: RotateMaskUiState,
    onSelectMode: (RotateOldMaskMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onDismissError: () -> Unit,
    onReauthenticate: () -> Unit,
) {
    val snapshot = if (visible && email != null) {
        RotateMaskSheetSnapshot(email = email, rotationState = rotationState)
    } else {
        null
    }
    ExpressiveModalBottomSheet(
        data = snapshot,
        onDismissRequest = onDismiss,
        dismissEnabled = !rotationState.isRotating,
        containerColor = MaterialTheme.colorScheme.surface,
    ) { current ->
        RotateMaskSheetContent(
            email = current.email,
            rotationState = current.rotationState,
            onSelectMode = { mode -> if (isActive) onSelectMode(mode) },
            onConfirm = { if (isActive) onConfirm() },
            onDismiss = requestDismiss,
            onDismissError = { if (isActive) onDismissError() },
            onReauthenticate = { if (isActive) onReauthenticate() },
            interactive = isActive,
        )
    }
}

@Composable
internal fun RotateMaskSheetContent(
    email: MaskedEmail,
    rotationState: RotateMaskUiState,
    onSelectMode: (RotateOldMaskMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onDismissError: () -> Unit,
    onReauthenticate: () -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val dash = "—"
    val metadataRows = listOf(
        stringResource(R.string.email_detail_domain_label) to
            (email.forDomain?.takeIf { it.isNotBlank() } ?: dash),
        stringResource(R.string.email_detail_description_label) to
            (email.description?.takeIf { it.isNotBlank() } ?: dash),
        stringResource(R.string.email_detail_url_label) to
            (email.url?.takeIf { it.isNotBlank() } ?: dash),
        stringResource(R.string.email_detail_rotate_prefix_label) to
            (email.emailPrefix?.takeIf { it.isNotBlank() } ?: dash),
    )
    val options = listOf(
        Triple(
            RotateOldMaskMode.PAUSE_NOW,
            stringResource(R.string.email_detail_rotate_pause_now_title),
            stringResource(R.string.email_detail_rotate_pause_now_body),
        ),
        Triple(
            RotateOldMaskMode.KEEP_ACTIVE,
            stringResource(R.string.email_detail_rotate_keep_active_title),
            stringResource(R.string.email_detail_rotate_keep_active_body),
        ),
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.email_detail_rotate_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.screenHeading(),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.email_detail_rotate_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(16.dp))

        SegmentedGroup(count = 1) {
            SegmentedRow(
                index = 0,
                count = 1,
                supporting = {
                    Text(
                        text = email.email,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            ) {
                Text(
                    text = stringResource(R.string.email_detail_rotate_old_address_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.email_detail_rotate_metadata_section),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        SegmentedGroup(count = metadataRows.size) { index ->
            val (label, value) = metadataRows[index]
            SegmentedRow(
                index = index,
                count = metadataRows.size,
                supporting = {
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        Text(
            text = stringResource(R.string.email_detail_rotate_old_mask_section),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        val controlsEnabled = interactive && !rotationState.isRotating && !rotationState.creationOutcomeUnknown
        SegmentedGroup(
            count = options.size,
            modifier = Modifier.selectableGroup(),
        ) { index ->
            val (mode, title, body) = options[index]
            val selected = rotationState.mode == mode
            SegmentedRow(
                index = index,
                count = options.size,
                selected = selected,
                onClick = if (!controlsEnabled) {
                    null
                } else {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onSelectMode(mode)
                    }
                },
                containerColor = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                supporting = {
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                trailing = {
                    RadioButton(
                        selected = selected,
                        onClick = null,
                        enabled = controlsEnabled,
                    )
                },
            ) {
                Text(
                    text = title,
                    fontWeight = if (selected) FontWeight.Medium else null,
                )
            }
        }

        val motion = MaterialTheme.motionScheme
        val errorExpandSpatial = motion.defaultSpatialSpec<IntSize>()
        val errorShrinkSpatial = motion.fastSpatialSpec<IntSize>()
        val errorEnterEffects = motion.defaultEffectsSpec<Float>()
        val errorExitEffects = motion.fastEffectsSpec<Float>()
        var lastError by remember { mutableStateOf(rotationState.error) }
        if (rotationState.error != null) {
            lastError = rotationState.error
        }

        AnimatedVisibility(
            visible = rotationState.error != null,
            enter = expandVertically(errorExpandSpatial) + fadeIn(errorEnterEffects),
            exit = shrinkVertically(errorShrinkSpatial) + fadeOut(errorExitEffects),
            label = "rotateMaskErrorBanner",
        ) {
            val error = rotationState.error ?: lastError
            if (error != null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(12.dp))
                    InlineErrorBanner(
                        error = error,
                        onRetry = { if (controlsEnabled) onConfirm() },
                        onReauthenticate = { if (interactive) onReauthenticate() },
                        onDismiss = if (!interactive || rotationState.creationOutcomeUnknown) null else onDismissError,
                    )
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        val buttonHeight = ButtonDefaults.MediumContainerHeight
        val stackButtons = LocalDensity.current.fontScale >= StackButtonsFontScale
        val cancelButton: @Composable (Modifier) -> Unit = { buttonModifier ->
            OutlinedButton(
                onClick = onDismiss,
                enabled = interactive && !rotationState.isRotating,
                modifier = buttonModifier.heightIn(min = buttonHeight),
                shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.contentPaddingFor(buttonHeight),
            ) {
                Text(
                    text = stringResource(
                        if (rotationState.creationOutcomeUnknown) {
                            R.string.action_close
                        } else {
                            R.string.action_cancel
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        val confirmButton: @Composable (Modifier) -> Unit = { buttonModifier ->
            Button(
                onClick = onConfirm,
                enabled = controlsEnabled,
                modifier = buttonModifier.heightIn(min = buttonHeight),
                shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.contentPaddingFor(buttonHeight),
            ) {
                ButtonLoadingLabel(
                    loading = rotationState.isRotating,
                    loadingDescription = stringResource(R.string.state_working),
                    label = stringResource(R.string.email_detail_rotate_confirm),
                    icon = Icons.Filled.Autorenew,
                    iconSize = ButtonDefaults.iconSizeFor(buttonHeight),
                    iconSpacing = ButtonDefaults.iconSpacingFor(buttonHeight),
                    textStyle = MaterialTheme.typography.titleMedium,
                )
            }
        }
        if (stackButtons) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                cancelButton(Modifier.fillMaxWidth())
                confirmButton(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                cancelButton(Modifier.weight(1f))
                confirmButton(Modifier.weight(1f))
            }
        }
    }
}
