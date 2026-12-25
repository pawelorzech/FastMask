package com.fastmask.ui.list

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxScope.ListFabAndSortOverlay(
    uiState: MaskedEmailListUiState,
    fabExtended: Boolean,
    sortSheetVisible: Boolean,
    onDismissSortSheet: () -> Unit,
    hygieneSheetVisible: Boolean,
    onDismissHygieneSheet: () -> Unit,
    hygieneSnackbarHostState: SnackbarHostState,
    queryActions: ListQueryActions,
    rowActions: ListRowActions,
    selectionActions: ListSelectionActions,
    chromeActions: ListChromeActions,
) {
    val motion = MaterialTheme.motionScheme
    val enterSpatial = motion.defaultSpatialSpec<Float>()
    val exitSpatial = motion.fastSpatialSpec<Float>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()

    AnimatedVisibility(
        visible = !uiState.isSelectionMode && uiState.contentMode() != ListContentMode.EMPTY,
        enter = scaleIn(enterSpatial, initialScale = 0.8f) + fadeIn(enterEffects),
        exit = scaleOut(exitSpatial, targetScale = 0.8f) + fadeOut(exitEffects),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .navigationBarsPadding()
            .padding(16.dp),
        label = "createFabVisibility",
    ) {
        CreateFab(
            extended = fabExtended,
            onNewMask = chromeActions.onNavigateToCreate,
            modifier = Modifier.onGloballyPositioned { coords ->
                chromeActions.onTutorialBounds(TutorialTarget.CREATE_FAB, coords.boundsInRoot())
            },
        )
    }

    if (sortSheetVisible) {
        SortMasksBottomSheet(
            sort = uiState.sort,
            onSelectField = queryActions.onSortFieldSelect,
            onSelectDirection = queryActions.onSortDirectionSelect,
            onDismiss = onDismissSortSheet,
        )
    }

    if (hygieneSheetVisible) {
        MaskHygieneBottomSheet(
            report = uiState.hygieneReport,
            isBulkUpdating = uiState.isBulkUpdating,
            isOffline = uiState.cachedAt != null,
            selectedBucket = uiState.selectedHygieneBucket,
            onSelectBucket = chromeActions.onSelectHygieneBucket,
            snackbarHostState = hygieneSnackbarHostState,
            pendingMutationIds = uiState.pendingMutationIds,
            onOpenMask = chromeActions.onOpenHygieneMask ?: rowActions.onOpen,
            onBulkDisable = { ids -> selectionActions.onBulkDisableMasks?.invoke(ids) },
            onBulkArchive = { ids -> selectionActions.onBulkArchiveMasks?.invoke(ids) },
            onBulkDelete = { ids -> selectionActions.onBulkDeleteMasks?.invoke(ids) },
            onDismiss = onDismissHygieneSheet,
        )
    }
}
