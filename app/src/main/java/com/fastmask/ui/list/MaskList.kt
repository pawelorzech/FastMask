package com.fastmask.ui.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.SwipeAction
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.components.expressive.SectionHeader
import com.fastmask.ui.components.expressive.SegmentedGap
import com.fastmask.ui.theme.LocalReducedMotion
import com.fastmask.ui.util.RelativeTimeBuckets

@Immutable
internal data class MaskListState(
    val isLoading: Boolean,
    val sections: List<MaskListSection>,
    val pinnedIds: Set<String>,
    val pendingMutationIds: Set<String> = emptySet(),
    val selectedIds: Set<String>,
    val isSelectionMode: Boolean,
    val rowTapAction: RowTapAction = RowTapAction.DEFAULT,
    val swipeStartToEnd: SwipeAction,
    val swipeEndToStart: SwipeAction,
    val visibleRowMetadata: Set<RowMetadataField> = RowMetadataField.DEFAULT,
    val appliedSearchQuery: String,
    val isSearching: Boolean,
)

@Composable
internal fun MaskList(
    state: MaskListState,
    nowSecProvider: () -> Long,
    listState: LazyListState,
    highlightEmail: String?,
    onRefresh: () -> Unit,
    onRowOpen: (MaskedEmail) -> Unit,
    onRowCopy: (MaskedEmail) -> Boolean,
    onTutorialBounds: (TutorialTarget, Rect) -> Unit,
    demoBanner: @Composable () -> Unit,
    workflowTipCard: @Composable () -> Unit = {},
    selectedEmailId: String? = null,
    inPane: Boolean = false,
    onRowLongClick: ((MaskedEmail) -> Unit)? = null,
    onRowToggleSelection: ((MaskedEmail) -> Unit)? = null,
    onRowTogglePin: ((MaskedEmail) -> Unit)? = null,
    onRowToggleState: ((MaskedEmail) -> Unit)? = null,
    onRowRequestArchive: ((MaskedEmail) -> Unit)? = null,
    onRowPresent: ((MaskedEmail) -> Unit)? = null,
) {
    val sections = state.sections
    val pullState = rememberPullToRefreshState()
    // Typing a query re-filters asynchronously: rows then appear, leave and move at once.
    // Keyboard-driven changes never animate; archive, filter and refresh still do. The keystroke
    // that empties the query counts too, so the full list comes back at once. A plain holder, not
    // state: recording the query must not recompose and switch the specs back mid-insertion.
    val appliedQuery = state.appliedSearchQuery
    val lastAppliedQuery = remember { arrayOf(appliedQuery) }
    val searching = state.isSearching || appliedQuery != lastAppliedQuery[0]
    SideEffect { lastAppliedQuery[0] = appliedQuery }
    val reducedMotion = LocalReducedMotion.current
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>().takeUnless { searching || reducedMotion }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>().takeUnless { searching || reducedMotion }

    val sharedTextMeasurer = rememberTextMeasurer(cacheSize = 64)

    // Wide windows: the list keeps a readable column. Inside the two-pane workspace the
    // pane itself bounds the width, so no extra horizontal inset is added.
    CompositionLocalProvider(LocalMiddleTruncationTextMeasurer provides sharedTextMeasurer) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wideInset = if (inPane) 0.dp else ((maxWidth - ContentWidth.List) / 2).coerceAtLeast(0.dp)
    PullToRefreshBox(
        isRefreshing = state.isLoading,
        onRefresh = onRefresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(
                state = pullState,
                isRefreshing = state.isLoading,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        },
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(start = wideInset, end = wideInset, top = 0.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(SegmentedGap),
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    coords.boundsOnScreen()?.let { onTutorialBounds(TutorialTarget.LIST, it) }
                },
        ) {
            item(key = "demo-banner", contentType = "demo-banner") {
                Box(
                    Modifier.animateItem(
                        fadeInSpec = effects,
                        placementSpec = spatial,
                        fadeOutSpec = effects,
                    ),
                ) {
                    demoBanner()
                }
            }
            item(key = "workflow-tip-card", contentType = "workflow-tip-card") {
                Box(
                    Modifier.animateItem(
                        fadeInSpec = effects,
                        placementSpec = spatial,
                        fadeOutSpec = effects,
                    ),
                ) {
                    workflowTipCard()
                }
            }
            sections.forEachIndexed { sectionIndex, section ->
                if (section.hasHeader()) {
                    val titleRes = requireNotNull(section.titleRes)
                    item(key = "section-${section.key}", contentType = "section-header") {
                        SectionHeader(
                            text = stringResource(titleRes),
                            modifier = Modifier
                                .padding(horizontal = ListGutter)
                                .animateItem(
                                    fadeInSpec = effects,
                                    placementSpec = spatial,
                                    fadeOutSpec = effects,
                                ),
                        )
                    }
                }
                itemsIndexed(
                    items = section.items,
                    key = { _, e -> e.id },
                    // One row type: composition nodes are reused across rows while a 1000-mask list is flung.
                    contentType = { _, _ -> "mask-row" },
                ) { index, email ->
                    var rowModifier = Modifier.padding(horizontal = ListGutter).animateItem(
                        fadeInSpec = effects,
                        placementSpec = spatial,
                        fadeOutSpec = effects,
                    )
                    if (sectionIndex == 0 && index == 0) {
                        rowModifier = rowModifier.onGloballyPositioned { coords ->
                            coords.boundsOnScreen()?.let { onTutorialBounds(TutorialTarget.FIRST_MASK, it) }
                        }
                    }
                    val isPinned = email.id in state.pinnedIds
                    val isPending = email.id in state.pendingMutationIds
                    val isChecked = email.id in state.selectedIds
                    val selectionMode = state.isSelectionMode
                    val sectionSize = section.items.size
                    val effectiveRowTapAction = if (inPane) RowTapAction.OPEN_DETAILS else state.rowTapAction
                    SwipeableMaskRow(
                        email = email,
                        index = index,
                        count = sectionSize,
                        selectionMode = selectionMode,
                        isPinned = isPinned,
                        isPending = isPending,
                        swipeStartToEnd = state.swipeStartToEnd,
                        swipeEndToStart = state.swipeEndToStart,
                        onCopy = onRowCopy,
                        onTogglePin = onRowTogglePin,
                        onToggleState = onRowToggleState,
                        onRequestArchive = onRowRequestArchive,
                        modifier = rowModifier,
                    ) {
                        TimedMaskRow(
                            email = email,
                            index = index,
                            count = sectionSize,
                            nowSecProvider = nowSecProvider,
                            highlighted = highlightEmail != null && email.email == highlightEmail,
                            selected = selectedEmailId != null && email.id == selectedEmailId,
                            selectionMode = selectionMode,
                            isChecked = isChecked,
                            isPinned = isPinned,
                            isPending = isPending,
                            rowTapAction = effectiveRowTapAction,
                            visibleRowMetadata = state.visibleRowMetadata,
                            onOpen = onRowOpen,
                            onCopy = onRowCopy,
                            onLongClick = onRowLongClick,
                            onToggleSelection = onRowToggleSelection,
                            onTogglePin = onRowTogglePin,
                            onToggleState = onRowToggleState,
                            onRequestArchive = onRowRequestArchive,
                            onPresent = onRowPresent,
                        )
                    }
                }
            }
        }
    }
    }
    }
}

@Composable
private fun TimedMaskRow(
    email: MaskedEmail,
    index: Int,
    count: Int,
    nowSecProvider: () -> Long,
    highlighted: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    isChecked: Boolean,
    isPinned: Boolean,
    isPending: Boolean,
    rowTapAction: RowTapAction,
    visibleRowMetadata: Set<RowMetadataField>,
    onOpen: (MaskedEmail) -> Unit,
    onCopy: (MaskedEmail) -> Boolean,
    onLongClick: ((MaskedEmail) -> Unit)?,
    onToggleSelection: ((MaskedEmail) -> Unit)?,
    onTogglePin: ((MaskedEmail) -> Unit)?,
    onToggleState: ((MaskedEmail) -> Unit)?,
    onRequestArchive: ((MaskedEmail) -> Unit)?,
    onPresent: ((MaskedEmail) -> Unit)?,
) {
    val timeBucket by remember(email.lastActivityAt, nowSecProvider) {
        derivedStateOf {
            RelativeTimeBuckets.of(email.lastActivityAt?.epochSecond, nowSecProvider())
        }
    }
    MaskRow(
        email = email,
        index = index,
        count = count,
        timeBucket = timeBucket,
        highlighted = highlighted,
        selected = selected,
        selectionMode = selectionMode,
        isChecked = isChecked,
        isPinned = isPinned,
        isPending = isPending,
        rowTapAction = rowTapAction,
        visibleRowMetadata = visibleRowMetadata,
        onOpen = onOpen,
        onCopy = onCopy,
        onLongClick = onLongClick,
        onToggleSelection = onToggleSelection,
        onTogglePin = onTogglePin,
        onToggleState = onToggleState,
        onRequestArchive = onRequestArchive,
        onPresent = onPresent,
    )
}

internal const val MASK_LIST_LEADING_ITEM_COUNT = 2

internal fun MaskListSection.hasHeader(): Boolean = titleRes != null

/**
 * Maps [targetEmail] to its rendered item index in [MaskList]'s `LazyColumn`,
 * accounting for the leading demo-banner and workflow-tip-card slots and any section headers.
 * Returns `null` when [targetEmail] is not present in [sections].
 */
internal fun findMaskListItemIndex(
    sections: List<MaskListSection>,
    targetEmail: String,
): Int? {
    var index = MASK_LIST_LEADING_ITEM_COUNT
    for (section in sections) {
        if (section.hasHeader()) {
            index += 1
        }
        val rowIndex = section.items.indexOfFirst { it.email == targetEmail }
        if (rowIndex >= 0) {
            return index + rowIndex
        }
        index += section.items.size
    }
    return null
}
