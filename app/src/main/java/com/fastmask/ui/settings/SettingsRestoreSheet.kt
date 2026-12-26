package com.fastmask.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.RestoreMode
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private data class RestoreBackupSheetSnapshot(
    val fileName: String,
    val summary: BackupSummary,
    val selectedMode: RestoreMode,
    val isApplying: Boolean,
)

@Composable
internal fun RestoreBackupBottomSheet(
    fileName: String?,
    summary: BackupSummary?,
    selectedMode: RestoreMode,
    isApplying: Boolean,
    onSelectMode: (RestoreMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val snapshot = if (fileName != null && summary != null) {
        RestoreBackupSheetSnapshot(fileName, summary, selectedMode, isApplying)
    } else {
        null
    }
    ExpressiveModalBottomSheet(
        data = snapshot,
        onDismissRequest = onDismiss,
        dismissEnabled = !isApplying,
        containerColor = MaterialTheme.colorScheme.surface,
    ) { current ->
        RestoreBackupSheetContent(
            fileName = current.fileName,
            summary = current.summary,
            selectedMode = current.selectedMode,
            isApplying = current.isApplying,
            onSelectMode = { mode -> if (isActive) onSelectMode(mode) },
            onConfirm = { if (isActive) onConfirm() },
            onDismiss = requestDismiss,
            interactive = isActive,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RestoreBackupSheetContent(
    fileName: String,
    summary: BackupSummary,
    selectedMode: RestoreMode,
    isApplying: Boolean,
    onSelectMode: (RestoreMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val formattedDate = remember(summary.createdAtEpochMs) { formatBackupDate(summary.createdAtEpochMs) }
    val isDestructiveReplace = !summary.isDifferentAccount && selectedMode == RestoreMode.REPLACE

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = stringResource(R.string.restore_sheet_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.screenHeading(),
            )
        }

        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.restore_sheet_subtitle, fileName, formattedDate),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 48.dp),
        )

        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth(),
        ) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SummaryPillItem(stringResource(R.string.restore_summary_pinned, summary.pinnedCount))
                SummaryPillItem(stringResource(R.string.restore_summary_watched, summary.watchedCount))
                SummaryPillItem(stringResource(R.string.restore_summary_preferences, summary.preferencesCount))
            }
        }

        Spacer(Modifier.height(16.dp))
        if (summary.isDifferentAccount) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .politeLiveRegion(),
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(R.string.restore_different_account_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = stringResource(R.string.restore_different_account_message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RestoreModeRadioCard(
                    title = stringResource(R.string.restore_mode_merge_title),
                    description = stringResource(R.string.restore_mode_merge_description),
                    selected = selectedMode == RestoreMode.MERGE,
                    enabled = interactive && !isApplying,
                    onClick = { onSelectMode(RestoreMode.MERGE) },
                )
                RestoreModeRadioCard(
                    title = stringResource(R.string.restore_mode_replace_title),
                    description = stringResource(R.string.restore_mode_replace_description),
                    selected = selectedMode == RestoreMode.REPLACE,
                    enabled = interactive && !isApplying,
                    onClick = { onSelectMode(RestoreMode.REPLACE) },
                )
            }
        }

        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(16.dp),
            )
            Text(
                text = stringResource(R.string.restore_api_token_notice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(24.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onDismiss,
                enabled = interactive && !isApplying,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            Button(
                onClick = {
                    if (isDestructiveReplace) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    onConfirm()
                },
                enabled = interactive && !isApplying,
                colors = if (isDestructiveReplace) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                shapes = ButtonDefaults.shapes(),
            ) {
                val confirmLabel = when {
                    summary.isDifferentAccount -> stringResource(R.string.restore_action_preferences_only)
                    isDestructiveReplace -> stringResource(R.string.restore_action_replace)
                    else -> stringResource(R.string.restore_action_confirm)
                }
                ButtonLoadingLabel(
                    loading = isApplying,
                    loadingDescription = stringResource(R.string.state_working),
                    label = confirmLabel,
                )
            }
        }
    }
}

@Composable
private fun SummaryPillItem(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun RestoreModeRadioCard(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val borderWidth by animateDpAsState(
        targetValue = if (selected) 2.dp else 1.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "restoreModeBorderWidth",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "restoreModeBorderColor",
    )
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "restoreModeContainerColor",
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        border = BorderStroke(borderWidth.coerceAtLeast(0.dp), borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun formatBackupDate(epochMs: Long): String = runCatching {
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(Locale.getDefault())
        .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate())
}.getOrDefault("")
