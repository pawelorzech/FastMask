package com.fastmask.ui.list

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ListBulkActionBar(
    uiState: MaskedEmailListUiState,
    selectionActions: ListSelectionActions,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()

    AnimatedVisibility(
        visible = uiState.isSelectionMode && uiState.selectedIds.isNotEmpty(),
        enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
        exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
        modifier = modifier,
    ) {
        BulkActionBar(
            canEnable = uiState.canBulkEnable,
            canDisable = uiState.canBulkDisable,
            canArchive = uiState.canBulkArchive,
            isUpdating = uiState.isBulkUpdating,
            isOffline = uiState.cachedAt != null,
            onEnable = { selectionActions.onBulkEnable?.invoke() },
            onDisable = { selectionActions.onBulkDisable?.invoke() },
            onArchive = { selectionActions.onBulkRequestArchive?.invoke() },
        )
    }
}

@Composable
internal fun BulkActionBar(
    canEnable: Boolean,
    canDisable: Boolean,
    canArchive: Boolean,
    isUpdating: Boolean,
    isOffline: Boolean,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onArchive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("bulk_action_bar"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            if (isUpdating) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onEnable,
                    enabled = canEnable && !isUpdating && !isOffline,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.list_bulk_enable))
                }
                TextButton(
                    onClick = onDisable,
                    enabled = canDisable && !isUpdating && !isOffline,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Block,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.list_bulk_disable))
                }
                TextButton(
                    onClick = onArchive,
                    enabled = canArchive && !isUpdating && !isOffline,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Archive,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.email_detail_delete_confirm))
                }
            }
        }
    }
}
