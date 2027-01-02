package com.fastmask.ui.list

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.ui.adaptive.fastMaskKeyShortcuts
import kotlinx.coroutines.flow.StateFlow

internal fun Modifier.listKeyShortcuts(
    inPane: Boolean,
    isSelectionMode: Boolean,
    searchQueryFlow: StateFlow<String>,
    searchFocusRequester: FocusRequester,
    focusManager: FocusManager,
    onNavigateToCreate: () -> Unit,
    onExitSelectionMode: () -> Unit,
    onClearSearch: () -> Unit,
): Modifier = if (inPane) {
    this
} else {
    fastMaskKeyShortcuts(
        onNewMask = onNavigateToCreate,
        onSearch = { runCatching { searchFocusRequester.requestFocus() } },
        onEscape = {
            when {
                isSelectionMode -> {
                    onExitSelectionMode()
                    true
                }
                searchQueryFlow.value.isNotEmpty() -> {
                    onClearSearch()
                    focusManager.clearFocus()
                    true
                }
                else -> false
            }
        },
    )
}

@Immutable
internal data class ListQueryActions(
    val onSearchQueryChange: (String) -> Unit = {},
    val onSearchSubmit: () -> Unit = {},
    val onSelectRecentSearch: (String) -> Unit = {},
    val onRemoveRecentSearch: (String) -> Unit = {},
    val onClearRecentSearches: () -> Unit = {},
    val onFilterSelect: (EmailFilter) -> Unit = {},
    val onSortFieldSelect: (MaskSortField) -> Unit = {},
    val onSortDirectionSelect: (SortDirection) -> Unit = {},
)

@Immutable
internal data class ListRowActions(
    val onOpen: (MaskedEmail) -> Unit = {},
    val onCopy: (MaskedEmail) -> Boolean = { true },
    val onLongClick: ((MaskedEmail) -> Unit)? = null,
    val onToggleSelection: ((MaskedEmail) -> Unit)? = null,
    val onToggleState: ((MaskedEmail) -> Unit)? = null,
    val onRequestArchive: ((MaskedEmail) -> Unit)? = null,
    val onTogglePin: ((MaskedEmail) -> Unit)? = null,
    val onPresent: ((MaskedEmail) -> Unit)? = null,
)

@Immutable
internal data class ListSelectionActions(
    val onExitSelectionMode: (() -> Unit)? = null,
    val onToggleSelectAllVisible: (() -> Unit)? = null,
    val onBulkPin: (() -> Unit)? = null,
    val onBulkUnpin: (() -> Unit)? = null,
    val onBulkEnable: (() -> Unit)? = null,
    val onBulkDisable: (() -> Unit)? = null,
    val onBulkRequestArchive: (() -> Unit)? = null,
    val onBulkDisableMasks: ((Set<String>) -> Unit)? = null,
    val onBulkArchiveMasks: ((Set<String>) -> Unit)? = null,
    val onBulkDeleteMasks: ((Set<String>) -> Unit)? = null,
)

@Immutable
internal data class ListChromeActions(
    val onReauthenticate: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onDismissError: (() -> Unit)? = null,
    val onNavigateToCreate: () -> Unit = {},
    val onNavigateToCreateForQuery: ((String) -> Unit)? = null,
    val onRandomMask: () -> Unit = {},
    val onDismissHygieneSheet: () -> Unit = {},
    val onSelectHygieneBucket: (MaskHygieneBucket) -> Unit = {},
    val onOpenHygieneMask: ((MaskedEmail) -> Unit)? = null,
    val onNavigateToSettings: () -> Unit = {},
    val onTutorialBounds: (TutorialTarget, Rect) -> Unit = { _, _ -> },
)

@Stable
internal data class ListDisplayOptions(
    val highlightEmail: String? = null,
    val isCreatingQuickMask: Boolean = false,
    val selectedEmailId: String? = null,
    val inPane: Boolean = false,
    val searchFocusRequester: FocusRequester? = null,
)
