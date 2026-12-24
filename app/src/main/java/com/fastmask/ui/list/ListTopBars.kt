package com.fastmask.ui.list

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Casino
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.adaptive.ActionTooltip

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ListTopBar(
    uiState: MaskedEmailListUiState,
    compactHeight: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    selectionActions: ListSelectionActions,
    onRandomMask: () -> Unit,
    onOpenHygieneSheet: () -> Unit,
    onOpenSortSheet: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()
    val enterSpatial = motion.defaultSpatialSpec<IntOffset>()
    val exitSpatial = motion.fastSpatialSpec<IntOffset>()
    val sizeSpec = motion.defaultSpatialSpec<IntSize>()

    AnimatedContent(
        targetState = uiState.isSelectionMode,
        transitionSpec = {
            val enter = fadeIn(enterEffects) + slideInVertically(enterSpatial) { height ->
                if (targetState) -height / 4 else height / 4
            }
            val exit = fadeOut(exitEffects) + slideOutVertically(exitSpatial) { height ->
                if (targetState) height / 4 else -height / 4
            }
            (enter togetherWith exit).using(
                SizeTransform(clip = false) { _, _ -> sizeSpec },
            )
        },
        label = "listTopBar",
    ) { isSelectionMode ->
        if (isSelectionMode) {
            SelectionTopBar(
                selectedCount = uiState.selectedIds.size,
                allVisibleSelected = uiState.allVisibleSelected,
                selectAllEnabled = uiState.filteredEmails.isNotEmpty() && !uiState.isBulkUpdating,
                onExitSelectionMode = { selectionActions.onExitSelectionMode?.invoke() },
                onToggleSelectAllVisible = { selectionActions.onToggleSelectAllVisible?.invoke() },
            )
        } else {
            NormalListTopBar(
                uiState = uiState,
                compactHeight = compactHeight,
                scrollBehavior = scrollBehavior,
                onRandomMask = onRandomMask,
                onEnterSelectionMode = selectionActions.onEnterSelectionMode,
                onOpenHygieneSheet = onOpenHygieneSheet,
                onOpenSortSheet = onOpenSortSheet,
                onNavigateToSettings = onNavigateToSettings,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SelectionTopBar(
    selectedCount: Int,
    allVisibleSelected: Boolean,
    selectAllEnabled: Boolean,
    onExitSelectionMode: () -> Unit,
    onToggleSelectAllVisible: () -> Unit,
) {
    val closeLabel = stringResource(R.string.list_selection_close)
    val selectAllLabel = stringResource(
        if (allVisibleSelected) R.string.list_selection_deselect_all else R.string.list_selection_select_all,
    )
    TopAppBar(
        modifier = Modifier.testTag("selection_top_bar"),
        navigationIcon = {
            ActionTooltip(label = closeLabel) {
                IconButton(onClick = onExitSelectionMode) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = closeLabel,
                    )
                }
            }
        },
        title = {
            Text(
                text = if (selectedCount == 0) {
                    stringResource(R.string.list_selection_empty_title)
                } else {
                    pluralStringResource(
                        R.plurals.list_selection_count,
                        selectedCount,
                        selectedCount,
                    )
                },
                style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.politeLiveRegion(),
            )
        },
        actions = {
            ActionTooltip(label = selectAllLabel) {
                IconButton(
                    onClick = onToggleSelectAllVisible,
                    enabled = selectAllEnabled,
                ) {
                    Icon(
                        imageVector = if (allVisibleSelected) Icons.Filled.Deselect else Icons.Filled.SelectAll,
                        contentDescription = selectAllLabel,
                    )
                }
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NormalListTopBar(
    uiState: MaskedEmailListUiState,
    compactHeight: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    onRandomMask: () -> Unit,
    onEnterSelectionMode: (() -> Unit)?,
    onOpenHygieneSheet: () -> Unit,
    onOpenSortSheet: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val totalCount = uiState.emails.size
    val activeCount = uiState.activeCount
    val motion = MaterialTheme.motionScheme
    val barTitle: @Composable () -> Unit = {
        Text(
            text = stringResource(R.string.email_list_title),
            style = if (compactHeight) {
                MaterialTheme.typography.titleLargeEmphasized
            } else {
                MaterialTheme.typography.displaySmallEmphasized
            },
            modifier = Modifier.screenHeading(),
        )
    }
    // Two pluralized fragments joined by a translatable format, not one string
    // with two %d: Polish, Russian, Ukrainian and Arabic inflect the noun by
    // count, and the separator in the resource lets RTL locales reorder them.
    val barSubtitle: @Composable () -> Unit = {
        Text(
            text = stringResource(
                R.string.list_stats,
                pluralStringResource(R.plurals.list_stats_active, activeCount, activeCount),
                pluralStringResource(R.plurals.list_stats_total, totalCount, totalCount),
            ),
        )
    }
    val barActions: @Composable RowScope.() -> Unit = {
        val randomLabel = stringResource(R.string.list_random_mask)
        val workingDescription = stringResource(R.string.state_working)
        val randomFadeIn = motion.fastEffectsSpec<Float>()
        val randomScaleIn = motion.fastSpatialSpec<Float>()
        val randomFadeOut = motion.fastEffectsSpec<Float>()
        val randomScaleOut = motion.fastSpatialSpec<Float>()
        ActionTooltip(label = randomLabel) {
            IconButton(
                onClick = onRandomMask,
                enabled = !uiState.isCreatingRandom,
                modifier = Modifier
                    .testTag("random_mask_action")
                    .semantics {
                        contentDescription = randomLabel
                        if (uiState.isCreatingRandom) {
                            stateDescription = workingDescription
                        }
                    },
            ) {
                AnimatedContent(
                    targetState = uiState.isCreatingRandom,
                    transitionSpec = {
                        (fadeIn(randomFadeIn) + scaleIn(randomScaleIn, initialScale = 0.9f)) togetherWith
                            (fadeOut(randomFadeOut) + scaleOut(randomScaleOut, targetScale = 0.9f))
                    },
                    label = "randomMaskActionIcon",
                ) { loading ->
                    if (loading) {
                        LoadingIndicator(
                            modifier = Modifier.size(20.dp),
                            color = LocalContentColor.current,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Casino,
                            contentDescription = null,
                        )
                    }
                }
            }
        }
        if (uiState.emails.isNotEmpty() && onEnterSelectionMode != null) {
            val selectLabel = stringResource(R.string.list_selection_select)
            ActionTooltip(label = selectLabel) {
                IconButton(onClick = onEnterSelectionMode) {
                    Icon(
                        imageVector = Icons.Filled.Checklist,
                        contentDescription = selectLabel,
                    )
                }
            }
        }
        val hygieneTooltip = stringResource(R.string.list_hygiene_title)
        val hygieneDescription = stringResource(R.string.list_hygiene_action_description)
        val hygieneSummary = uiState.hygieneSummary
        val hygieneStateDescription = if (hygieneSummary.hasFindings) {
            stringResource(R.string.list_hygiene_action_state_findings, hygieneSummary.totalFlaggedCount)
        } else {
            stringResource(R.string.list_hygiene_action_state_clean)
        }
        ActionTooltip(label = hygieneTooltip) {
            IconButton(
                onClick = onOpenHygieneSheet,
                modifier = Modifier
                    .testTag("hygiene_audit_action")
                    .semantics {
                        contentDescription = hygieneDescription
                        stateDescription = hygieneStateDescription
                    },
            ) {
                Box(modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Filled.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    if (hygieneSummary.hasFindings) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .testTag("hygiene_audit_badge")
                                .background(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = CircleShape,
                                ),
                        )
                    }
                }
            }
        }
        val sortTooltip = stringResource(R.string.list_sort_title)
        val sortDescription = stringResource(
            R.string.list_sort_action_description,
            stringResource(uiState.sort.field.labelRes),
            stringResource(uiState.sort.directionLabelRes()),
        )
        ActionTooltip(label = sortTooltip) {
            IconButton(onClick = onOpenSortSheet) {
                Box(modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Filled.SwapVert,
                        contentDescription = sortDescription,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    if (!uiState.sort.isDefault) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(8.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primary,
                                    shape = CircleShape,
                                ),
                        )
                    }
                }
            }
        }
        val settingsLabel = stringResource(R.string.email_list_settings)
        ActionTooltip(label = settingsLabel) {
            IconButton(onClick = onNavigateToSettings) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = settingsLabel,
                )
            }
        }
    }
    val barColors = TopAppBarDefaults.topAppBarColors(
        containerColor = MaterialTheme.colorScheme.background,
        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
    if (compactHeight) {
        TopAppBar(
            title = barTitle,
            subtitle = barSubtitle,
            actions = barActions,
            colors = barColors,
            scrollBehavior = scrollBehavior,
        )
    } else {
        LargeFlexibleTopAppBar(
            title = barTitle,
            subtitle = barSubtitle,
            actions = barActions,
            colors = barColors,
            scrollBehavior = scrollBehavior,
        )
    }
}
