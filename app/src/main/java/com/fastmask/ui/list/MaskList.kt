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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.components.expressive.SectionHeader
import com.fastmask.ui.components.expressive.SegmentedGap
import com.fastmask.ui.util.RelativeTimeBuckets
import kotlinx.coroutines.delay
import java.time.Instant

@Composable
internal fun MaskList(
    uiState: MaskedEmailListUiState,
    listState: LazyListState,
    highlightEmail: String?,
    onRefresh: () -> Unit,
    onRowOpen: (MaskedEmail) -> Unit,
    onRowCopy: (MaskedEmail) -> Boolean,
    onTutorialBounds: (TutorialTarget, Rect) -> Unit,
    demoBanner: @Composable () -> Unit,
    selectedEmailId: String? = null,
    inPane: Boolean = false,
    onRowLongClick: ((MaskedEmail) -> Unit)? = null,
    onRowToggleSelection: ((MaskedEmail) -> Unit)? = null,
    onRowTogglePin: ((MaskedEmail) -> Unit)? = null,
    onRowToggleState: ((MaskedEmail) -> Unit)? = null,
    onRowRequestArchive: ((MaskedEmail) -> Unit)? = null,
    onRowPresent: ((MaskedEmail) -> Unit)? = null,
) {
    // "3 min ago" and the Today / Yesterday sections must not stand still on a list that stays open for hours.
    var minuteTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(RELATIVE_TIME_REFRESH_MS)
            minuteTick++
        }
    }
    val nowSec = remember(uiState.emails, minuteTick) { Instant.now().epochSecond }
    val sections = uiState.sections
    val pullState = rememberPullToRefreshState()
    // Typing a query re-filters asynchronously: rows then appear, leave and move at once.
    // Keyboard-driven changes never animate; archive, filter and refresh still do. The keystroke
    // that empties the query counts too, so the full list comes back at once. A plain holder, not
    // state: recording the query must not recompose and switch the specs back mid-insertion.
    val appliedQuery = uiState.appliedSearchQuery
    val lastAppliedQuery = remember { arrayOf(appliedQuery) }
    val searching = uiState.searchQuery.isNotBlank() ||
        appliedQuery.isNotBlank() ||
        appliedQuery != lastAppliedQuery[0]
    SideEffect { lastAppliedQuery[0] = appliedQuery }
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>().takeUnless { searching }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>().takeUnless { searching }

    val sharedTextMeasurer = rememberTextMeasurer(cacheSize = 64)

    // Wide windows: the list keeps a readable column. Inside the two-pane workspace the
    // pane itself bounds the width, so no extra horizontal inset is added.
    CompositionLocalProvider(LocalMiddleTruncationTextMeasurer provides sharedTextMeasurer) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wideInset = if (inPane) 0.dp else ((maxWidth - ContentWidth.List) / 2).coerceAtLeast(0.dp)
    PullToRefreshBox(
        isRefreshing = uiState.isLoading,
        onRefresh = onRefresh,
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(
                state = pullState,
                isRefreshing = uiState.isLoading,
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
                    onTutorialBounds(TutorialTarget.LIST, coords.boundsInRoot())
                },
        ) {
            item(key = "demo-banner", contentType = "demo-banner") {
                Box(
                    Modifier.animateItem(
                        fadeInSpec = effects,
                        placementSpec = spatial,
                        fadeOutSpec = effects,
                    ),
                ) { demoBanner() }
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
                            onTutorialBounds(TutorialTarget.FIRST_MASK, coords.boundsInRoot())
                        }
                    }
                    val timeBucket = RelativeTimeBuckets.of(email.lastActivityAt?.epochSecond, nowSec)
                    val isPinned = email.id in uiState.pinnedIds
                    val isPending = email.id in uiState.pendingMutationIds
                    SwipeableMaskRow(
                        email = email,
                        index = index,
                        count = section.items.size,
                        selectionMode = uiState.isSelectionMode,
                        isPinned = isPinned,
                        isPending = isPending,
                        swipeStartToEnd = uiState.swipeStartToEnd,
                        swipeEndToStart = uiState.swipeEndToStart,
                        onTogglePin = onRowTogglePin,
                        onToggleState = onRowToggleState,
                        onRequestArchive = onRowRequestArchive,
                        modifier = rowModifier,
                    ) {
                        MaskRow(
                            email = email,
                            index = index,
                            count = section.items.size,
                            timeBucket = timeBucket,
                            highlighted = highlightEmail != null && email.email == highlightEmail,
                            selected = selectedEmailId != null && email.id == selectedEmailId,
                            selectionMode = uiState.isSelectionMode,
                            isChecked = email.id in uiState.selectedIds,
                            isPinned = isPinned,
                            isPending = isPending,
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

internal const val MASK_LIST_LEADING_ITEM_COUNT = 1

internal fun MaskListSection.hasHeader(): Boolean = titleRes != null

/**
 * Maps [targetEmail] to its rendered item index in [MaskList]'s `LazyColumn`,
 * accounting for the leading demo-banner slot and any section headers.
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

private const val RELATIVE_TIME_REFRESH_MS = 60_000L
