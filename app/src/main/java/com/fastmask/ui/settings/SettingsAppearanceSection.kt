package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.ThemeMode
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.theme.style
import kotlinx.coroutines.launch

@Composable
internal fun SettingsAppearanceSection(
    monetizationEnabled: Boolean,
    isPro: Boolean,
    accent: Accent,
    themeMode: ThemeMode,
    selectedLanguage: Language?,
    visibleRowMetadata: Set<RowMetadataField> = RowMetadataField.DEFAULT,
    rowTapAction: RowTapAction,
    swipeStartToEnd: SwipeAction,
    swipeEndToStart: SwipeAction,
    confirmBeforeDisable: Boolean?,
    snackbarHostState: SnackbarHostState,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val swipeDirection = swipeDirectionUi(rtl)
    val colorsLockedMessage = stringResource(R.string.pro_feature_locked)
    val unlockLabel = stringResource(R.string.settings_colors_unlock)

    SettingsSection(title = stringResource(R.string.settings_appearance_section)) {
        if (monetizationEnabled) {
            add { index, count ->
                StaticSegment(index, count) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_accent),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(accent.style.nameRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        ColorSwatchRow(
                            selected = accent,
                            isPro = isPro,
                            onSelect = { onAction(SettingsAction.SelectAccent(it)) },
                            onLockedTap = {
                                scope.launch {
                                    // Repeated taps replace the snackbar instead of queueing a new one each.
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    val result = snackbarHostState.showSnackbar(
                                        message = colorsLockedMessage,
                                        actionLabel = unlockLabel,
                                        duration = SnackbarDuration.Short,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        onAction(SettingsAction.UnlockColors)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_theme),
                supporting = stringResource(themeMode.labelRes),
                leading = { Icon(Icons.Outlined.Contrast, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.THEME_MODE) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_language),
                supporting = selectedLanguage?.let { stringResource(it.displayNameRes) }
                    ?: stringResource(R.string.settings_system_default),
                leading = { Icon(Icons.Outlined.Language, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.LANGUAGE) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_row_metadata),
                supporting = rowMetadataSummary(visibleRowMetadata),
                leading = { Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.ROW_METADATA) },
            )
        }
    }

    SettingsSection(title = stringResource(R.string.settings_row_actions_section)) {
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_tap_mask),
                supporting = stringResource(rowTapAction.labelRes),
                leading = { Icon(Icons.Outlined.TouchApp, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.ROW_TAP_ACTION) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(swipeDirection.startToEndTitle),
                supporting = stringResource(swipeStartToEnd.labelRes),
                leading = { Icon(swipeDirection.startToEndIcon, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.SWIPE_START_TO_END) },
            )
        }
        add { index, count ->
            SettingsRow(
                index = index,
                count = count,
                label = stringResource(swipeDirection.endToStartTitle),
                supporting = stringResource(swipeEndToStart.labelRes),
                leading = { Icon(swipeDirection.endToStartIcon, contentDescription = null) },
                trailing = { ChevronIcon() },
                onClick = { onOpenDialog(SettingsDialog.SWIPE_END_TO_START) },
            )
        }
        add { index, count ->
            SettingsToggleRow(
                index = index,
                count = count,
                label = stringResource(R.string.settings_confirm_disable),
                supporting = stringResource(R.string.settings_confirm_disable_description),
                leading = { Icon(Icons.Outlined.PauseCircle, contentDescription = null) },
                checked = confirmBeforeDisable,
                onCheckedChange = { onAction(SettingsAction.ToggleConfirmBeforeDisable(it)) },
            )
        }
    }
}
