package com.fastmask.ui.list

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.util.RelativeTime
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun ListSearchFilterHeader(
    uiState: MaskedEmailListUiState,
    showQueryControls: Boolean,
    searchQueryFlow: StateFlow<String>,
    compactHeight: Boolean,
    inPane: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    headerState: CollapsingHeaderState,
    searchFocusRequester: FocusRequester?,
    queryActions: ListQueryActions,
    chromeActions: ListChromeActions,
) {
    val context = LocalContext.current
    val motion = MaterialTheme.motionScheme
    val expandSpatial = motion.defaultSpatialSpec<IntSize>()
    val shrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val enterEffects = motion.defaultEffectsSpec<Float>()
    val exitEffects = motion.fastEffectsSpec<Float>()

    // The list is a cached snapshot — say so. Showing masks that
    // may since have been deleted or renamed without marking them
    // stale would quietly misinform.
    var lastCachedAt by remember { mutableStateOf(uiState.cachedAt) }
    if (uiState.cachedAt != null) lastCachedAt = uiState.cachedAt
    // A failed refresh puts an error banner on screen; two stacked banners
    // both explaining the same trouble help nobody, so the error wins.
    AnimatedVisibility(
        visible = uiState.cachedAt != null && uiState.inlineError == null,
        enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
        exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
    ) {
        lastCachedAt?.let { cachedAt ->
            OfflineBanner(
                text = stringResource(
                    R.string.list_offline_cached,
                    RelativeTime.format(context, cachedAt),
                ),
                modifier = if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List),
            )
        }
    }

    // A manual refresh can fail while the previous good list is
    // still usable. Keep the data on screen, but do not turn the
    // failed request into a silent no-op.
    var lastInlineError by remember { mutableStateOf(uiState.inlineError) }
    if (uiState.inlineError != null) lastInlineError = uiState.inlineError
    AnimatedVisibility(
        visible = uiState.inlineError != null,
        enter = expandVertically(expandSpatial) + fadeIn(enterEffects),
        exit = shrinkVertically(shrinkSpatial) + fadeOut(exitEffects),
    ) {
        lastInlineError?.let { error ->
            InlineErrorBanner(
                error = error,
                onRetry = chromeActions.onRefresh,
                onReauthenticate = chromeActions.onReauthenticate,
                onDismiss = chromeActions.onDismissError,
                modifier = (if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List))
                    .padding(horizontal = ListGutter, vertical = 4.dp),
            )
        }
    }

    if (showQueryControls) {
        val filterCounts = uiState.filterCounts
        val allMatchesCount = filterCounts[EmailFilter.ALL] ?: 0

        // Once the app bar collapses, this block takes the bar's scrolled
        // colour and real breathing room, so bar + search + filters read as
        // one header. In landscape the whole block scrolls away with the list.
        val background = MaterialTheme.colorScheme.background
        val scrolledBackground = MaterialTheme.colorScheme.surfaceContainer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (compactHeight) with(headerState) { Modifier.collapsing() } else Modifier,
                )
                .then(if (compactHeight) Modifier.draggable(headerState.dragState, Orientation.Vertical) else Modifier)
                .drawBehind {
                    val headerColor = if (compactHeight) {
                        background
                    } else {
                        lerp(background, scrolledBackground, scrollBehavior.state.collapsedFraction)
                    }
                    drawRect(headerColor)
                }
                .padding(top = 12.dp, bottom = 12.dp)
                .then(if (inPane) Modifier else Modifier.readableWidth(ContentWidth.List)),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val gutterPx = with(LocalDensity.current) { ListGutter.toPx() }
            SearchFieldSection(
                searchQueryFlow = searchQueryFlow,
                onQueryChange = queryActions.onSearchQueryChange,
                focusRequester = searchFocusRequester,
                modifier = Modifier
                    .padding(horizontal = ListGutter)
                    .onGloballyPositioned { coords ->
                        coords.boundsOnScreen()?.let { chromeActions.onTutorialBounds(TutorialTarget.SEARCH, it) }
                    },
            )

            FilterGroup(
                selected = uiState.selectedFilter,
                counts = filterCounts,
                onSelect = queryActions.onFilterSelect,
                hasPinnedMasks = uiState.pinnedCount > 0,
                hasWatchedMasks = uiState.watchedCount > 0,
                modifier = Modifier.onGloballyPositioned { coords ->
                    val full = coords.boundsOnScreen() ?: return@onGloballyPositioned
                    chromeActions.onTutorialBounds(
                        TutorialTarget.FILTER,
                        Rect(
                            left = full.left + gutterPx,
                            top = full.top,
                            right = full.right - gutterPx,
                            bottom = full.bottom,
                        ),
                    )
                },
            )

            SearchResultCount(
                searchQueryFlow = searchQueryFlow,
                appliedSearchQuery = uiState.appliedSearchQuery,
                totalEmailsCount = uiState.emails.size,
                filteredEmailsCount = uiState.filteredEmails.size,
                selectedFilter = uiState.selectedFilter,
                allMatchesCount = allMatchesCount,
            )
        }
    }
}

@Composable
private fun SearchFieldSection(
    searchQueryFlow: StateFlow<String>,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester?,
    modifier: Modifier = Modifier,
) {
    val searchQuery by searchQueryFlow.collectAsStateWithLifecycle()
    SearchField(
        query = searchQuery,
        onQueryChange = onQueryChange,
        focusRequester = focusRequester,
        modifier = modifier,
    )
}

@Composable
private fun SearchResultCount(
    searchQueryFlow: StateFlow<String>,
    appliedSearchQuery: String,
    totalEmailsCount: Int,
    filteredEmailsCount: Int,
    selectedFilter: EmailFilter,
    allMatchesCount: Int,
) {
    val searchQuery by searchQueryFlow.collectAsStateWithLifecycle()
    // Live region for TalkBack: announces the hit count while searching. Without a
    // query the filter buttons already carry the counts, so it stays out of the way.
    // Wait for appliedSearchQuery to be non-blank too so we never flash an unfiltered
    // count while the first debounced keystroke is still pending.
    val showResultCount = totalEmailsCount > 0 &&
        searchQuery.isNotBlank() &&
        appliedSearchQuery.isNotBlank()
    val resultCountText = if (showResultCount) {
        when {
            selectedFilter == EmailFilter.ALL -> stringResource(
                R.string.email_list_result_count,
                filteredEmailsCount,
                totalEmailsCount,
            )
            allMatchesCount == 0 -> stringResource(R.string.email_list_result_count_none)
            allMatchesCount > filteredEmailsCount -> stringResource(
                R.string.email_list_result_count_other_statuses,
                filteredEmailsCount,
                stringResource(selectedFilter.labelRes),
                allMatchesCount,
            )
            else -> stringResource(
                R.string.email_list_result_count_in_filter,
                filteredEmailsCount,
                stringResource(selectedFilter.labelRes),
            )
        }
    } else {
        null
    }
    // Shown by the first keystroke and hidden by the last one: keyboard-driven, so it
    // appears at once instead of expanding and pushing the list down.
    if (resultCountText != null) {
        Text(
            text = resultCountText,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ListGutter)
                .politeLiveRegion(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}
