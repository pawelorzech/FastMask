package com.fastmask.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.components.expressive.ShapeBadge

@Composable
internal fun SettingsAccountProSection(
    isDemo: Boolean,
    isPro: Boolean,
    monetizationEnabled: Boolean,
    onAction: (SettingsAction) -> Unit,
    onOpenDialog: (SettingsDialog) -> Unit,
) {
    SettingsSection(title = stringResource(R.string.settings_demo_section)) {
        if (isDemo) {
            add { index, count ->
                StaticSegment(index, count) {
                    Icon(
                        imageVector = Icons.Filled.Science,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_demo_description),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { onAction(SettingsAction.ExitDemoMode) },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(R.string.settings_signin_with_fastmail))
                        }
                    }
                }
            }
        } else {
            add { index, count ->
                SettingsRow(
                    index = index,
                    count = count,
                    label = stringResource(R.string.settings_logout),
                    labelColor = MaterialTheme.colorScheme.error,
                    supporting = stringResource(R.string.settings_logout_description),
                    leading = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Logout,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                    },
                    onClick = { onOpenDialog(SettingsDialog.LOGOUT) },
                )
            }
        }
    }

    if (monetizationEnabled) {
        SettingsSection(title = stringResource(R.string.settings_pro_section)) {
            add { index, count ->
                SettingsRow(
                    index = index,
                    count = count,
                    label = stringResource(R.string.settings_pro_row_title),
                    supporting = if (isPro) {
                        stringResource(R.string.settings_pro_value_active)
                    } else {
                        stringResource(R.string.settings_pro_value_free)
                    },
                    leading = { ShapeBadge(MaterialShapes.Sunny, Icons.Filled.WorkspacePremium, size = 40.dp) },
                    trailing = { ChevronIcon() },
                    onClick = { onAction(SettingsAction.OpenPro) },
                )
            }
        }
    }
}
