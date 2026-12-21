package com.fastmask.ui.list

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.fastmask.R

@Composable
internal fun BoxScope.ListFabAndSortOverlay(
    uiState: MaskedEmailListUiState,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    fabExtended: Boolean,
    sortSheetVisible: Boolean,
    onDismissSortSheet: () -> Unit,
    queryActions: ListQueryActions,
    chromeActions: ListChromeActions,
) {
    // Tap-outside target behind the open FAB menu. Placed above Scaffold so it covers
    // the top app bar as well; M3 FAB menus draw no scrim, so it is invisible.
    val closeMenuLabel = stringResource(R.string.list_fab_close_menu)
    if (menuExpanded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = closeMenuLabel,
                    role = Role.Button,
                ) { onMenuExpandedChange(false) },
        )
    }

    // Placed outside Scaffold because FloatingActionButtonMenu already applies 16dp edge padding.
    if (!uiState.isSelectionMode) {
        CreateFabMenu(
            expanded = menuExpanded,
            onExpandedChange = onMenuExpandedChange,
            extended = fabExtended,
            isCreating = uiState.isCreatingRandom,
            onNewMask = {
                onMenuExpandedChange(false)
                chromeActions.onNavigateToCreate()
            },
            onRandomMask = {
                onMenuExpandedChange(false)
                chromeActions.onRandomMask()
            },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding(),
            buttonModifier = Modifier.onGloballyPositioned { coords ->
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
}
