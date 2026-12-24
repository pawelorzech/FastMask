package com.fastmask.ui.list

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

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
    if (!uiState.isSelectionMode && uiState.contentMode() != ListContentMode.EMPTY) {
        CreateFab(
            extended = fabExtended,
            onNewMask = chromeActions.onNavigateToCreate,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(16.dp)
                .onGloballyPositioned { coords ->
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
            onDismiss = onDismissHygieneSheet,
        )
    }
}
