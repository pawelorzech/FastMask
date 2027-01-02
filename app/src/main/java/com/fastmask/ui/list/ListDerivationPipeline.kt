package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.core.QuietWriteFailure
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.hygiene.MaskHygieneReport
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortDirectionGroup
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.repository.MaskSortSetting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong

internal class ListDerivationPipeline(
    private val scope: CoroutineScope,
    private val emailsFlow: StateFlow<VersionedEmails>,
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val maskSortSetting: MaskSortSetting,
    private val savedStateHandle: SavedStateHandle,
    private val defaultDispatcher: CoroutineDispatcher,
    private val clockMillis: () -> Long,
    private val pinnedIdsFlow: Flow<Set<String>> = flowOf(emptySet()),
    private val watchedIdsFlow: Flow<Set<String>> = flowOf(emptySet()),
    private val currentAccountGeneration: () -> Long = { 0L },
    private val onSelectionPruned: suspend (Int, Long) -> Unit = { _, _ -> },
) {
    private val _searchQueryFlow = MutableStateFlow(readInitialSearchQuery(savedStateHandle))
    val searchQueryFlow: StateFlow<String> = _searchQueryFlow.asStateFlow()
    private val selectedFilterFlow = MutableStateFlow(readInitialSelectedFilter(savedStateHandle))
    private val sortFlow = MutableStateFlow(MaskSort.DEFAULT)
    private val _minuteEpochFlow = MutableStateFlow(currentMinuteSec())
    val minuteEpochFlow: StateFlow<Long> = _minuteEpochFlow.asStateFlow()
    private val hygieneRefreshTrigger = MutableStateFlow(0L)
    private val nextDormancyDeadlineFlow = MutableStateFlow<Long?>(null)
    private val nextHygieneOpenGeneration = AtomicLong(if (uiState.value.hygieneSheetVisible) 1L else 0L)
    private val hygieneOpenGenerationFlow = MutableStateFlow<Long?>(
        if (uiState.value.hygieneSheetVisible) nextHygieneOpenGeneration.get() else null,
    )

    private val _appliedEmailsVersion = MutableStateFlow(-1L)
    val appliedEmailsVersion: StateFlow<Long> = _appliedEmailsVersion.asStateFlow()

    private fun currentMinuteSec(): Long = minuteFloorSec(clockMillis())

    fun start() {
        observeDerivedState()
        observeHygieneSummary()
        observeHygieneReport()
        observeMinuteTick()
        observeSortSetting()
    }

    fun refreshMinuteEpoch() {
        _minuteEpochFlow.value = currentMinuteSec()
        refreshHygieneIfDue()
    }

    fun setHygieneSheetVisible(visible: Boolean) {
        if (visible) {
            if (hygieneOpenGenerationFlow.value != null) return
            uiState.update { state ->
                if (state.hygieneReport == MaskHygieneReport.EMPTY && state.isHygieneReportLoading) {
                    state
                } else {
                    state.copy(
                        hygieneReport = MaskHygieneReport.EMPTY,
                        isHygieneReportLoading = true,
                    )
                }
            }
            hygieneOpenGenerationFlow.value = nextHygieneOpenGeneration.incrementAndGet()
        } else {
            if (hygieneOpenGenerationFlow.value == null) return
            hygieneOpenGenerationFlow.value = null
            uiState.update { state ->
                if (state.hygieneReport == MaskHygieneReport.EMPTY && !state.isHygieneReportLoading) {
                    state
                } else {
                    state.copy(
                        hygieneReport = MaskHygieneReport.EMPTY,
                        isHygieneReportLoading = false,
                    )
                }
            }
        }
    }

    fun refreshHygieneIfDue() {
        val deadlineMs = nextDormancyDeadlineFlow.value ?: return
        if (clockMillis() >= deadlineMs) {
            hygieneRefreshTrigger.update { it + 1L }
        }
    }

    fun clearSearchQuery() {
        savedStateHandle.remove<String>(KEY_SEARCH_QUERY)
        if (_searchQueryFlow.value.isNotEmpty()) {
            _searchQueryFlow.value = ""
        }
    }

    fun onSearchQueryChange(query: String) {
        // A hardware keyboard / IME paste bypasses any custom paste action, and
        // comparing an unbounded document on every keystroke makes typing lag.
        val boundedQuery = query.take(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH)
        savedStateHandle[KEY_SEARCH_QUERY] = boundedQuery
        _searchQueryFlow.value = boundedQuery
    }

    fun onFilterChange(filter: EmailFilter) {
        savedStateHandle[KEY_SELECTED_FILTER] = filter.name
        uiState.update { it.copy(selectedFilter = filter) }
        selectedFilterFlow.value = filter
    }

    fun onSortFieldChange(field: MaskSortField) {
        updateSort(uiState.value.sort.withField(field))
    }

    fun onSortDirectionChange(direction: SortDirection) {
        updateSort(uiState.value.sort.copy(direction = direction))
    }

    private fun updateSort(sort: MaskSort) {
        if (uiState.value.sort == sort) return
        uiState.update { it.copy(sort = sort) }
        sortFlow.value = sort
        scope.launch(QuietWriteFailure) {
            maskSortSetting.setSort(sort)
        }
    }

    private fun observeSortSetting() {
        scope.launch {
            maskSortSetting.sort.collect { sort ->
                uiState.update { if (it.sort == sort) it else it.copy(sort = sort) }
                sortFlow.value = sort
            }
        }
    }

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    private fun observeDerivedState() {
        var isFirstQuery = true
        val debouncedQueryFlow = searchQueryFlow
            .debounce { query ->
                if (isFirstQuery || query.isBlank()) {
                    isFirstQuery = false
                    0L
                } else {
                    MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS
                }
            }
            .distinctUntilChanged()

        val emailsWithCountsFlow = combine(
            emailsFlow,
            pinnedIdsFlow,
            watchedIdsFlow,
        ) { versionedEmails, pinnedIds, watchedIds ->
            withContext(defaultDispatcher) {
                val emails = versionedEmails.emails
                val accountCounts = EmailFilter.countsOf(
                    emails = emails,
                    pinnedIds = pinnedIds,
                    watchedIds = watchedIds,
                )
                EmailsWithCounts(
                    version = versionedEmails.version,
                    accountGeneration = versionedEmails.accountGeneration,
                    emails = emails,
                    pinnedIds = pinnedIds,
                    watchedIds = watchedIds,
                    accountFilterCounts = accountCounts,
                    activeCount = accountCounts[EmailFilter.ENABLED] ?: 0,
                    pinnedCount = accountCounts[EmailFilter.PINNED] ?: 0,
                    watchedCount = accountCounts[EmailFilter.WATCHED] ?: 0,
                )
            }
        }

        val filteredFlow = combine(
            emailsWithCountsFlow,
            debouncedQueryFlow,
            selectedFilterFlow,
            sortFlow,
        ) { emailsWithCounts, query, filter, sort ->
            withContext(defaultDispatcher) {
                val (filterCounts, matchingEmails) = if (query.isBlank()) {
                    emailsWithCounts.accountFilterCounts to filterMasks(
                        emails = emailsWithCounts.emails,
                        query = query,
                        filter = filter,
                        pinnedIds = emailsWithCounts.pinnedIds,
                        watchedIds = emailsWithCounts.watchedIds,
                    )
                } else {
                    val result = filterAndCountMasks(
                        emails = emailsWithCounts.emails,
                        query = query,
                        filter = filter,
                        pinnedIds = emailsWithCounts.pinnedIds,
                        watchedIds = emailsWithCounts.watchedIds,
                    )
                    result.filterCounts to result.filteredEmails
                }
                FilteredWithCounts(
                    version = emailsWithCounts.version,
                    accountGeneration = emailsWithCounts.accountGeneration,
                    emails = emailsWithCounts.emails,
                    pinnedIds = emailsWithCounts.pinnedIds,
                    watchedIds = emailsWithCounts.watchedIds,
                    filterCounts = filterCounts,
                    activeCount = emailsWithCounts.activeCount,
                    pinnedCount = emailsWithCounts.pinnedCount,
                    watchedCount = emailsWithCounts.watchedCount,
                    appliedQuery = query,
                    selectedFilter = filter,
                    sort = sort,
                    filteredEmails = matchingEmails.sortedWith(sort.comparator()),
                )
            }
        }

        val derivedFlow = filteredFlow.flatMapLatest { filtered ->
            if (filtered.sort.field.directionGroup == MaskSortDirectionGroup.DATE) {
                var lastGroupedNowSec: Long? = null
                var nextBoundarySec: Long? = null
                _minuteEpochFlow.transform { nowSec ->
                    val previousNowSec = lastGroupedNowSec
                    val boundary = nextBoundarySec
                    val needsRegroup = previousNowSec == null ||
                        nowSec < previousNowSec ||
                        (boundary != null && nowSec >= boundary)
                    if (!needsRegroup) return@transform
                    val (derived, nextBoundary) = withContext(defaultDispatcher) {
                        deriveListData(filtered, nowSec) to nextTimeSectionBoundarySec(
                            emails = filtered.filteredEmails,
                            sortField = filtered.sort.field,
                            nowSec = nowSec,
                            pinnedIds = filtered.pinnedIds,
                            selectedFilter = filtered.selectedFilter,
                        )
                    }
                    lastGroupedNowSec = nowSec
                    nextBoundarySec = nextBoundary
                    emit(derived)
                }
            } else {
                flowOf(
                    withContext(defaultDispatcher) {
                        deriveListData(filtered, nowSec = 0L)
                    },
                )
            }
        }

        scope.launch {
            derivedFlow.collect { derived ->
                if (derived.accountGeneration != currentAccountGeneration()) {
                    if (derived.version > _appliedEmailsVersion.value) {
                        _appliedEmailsVersion.value = derived.version
                    }
                    return@collect
                }
                var droppedCount = 0
                uiState.update { state ->
                    val prunedSelectedIds = if (
                        state.selectedIds.isEmpty() ||
                        (derived.filteredEmails.isNotEmpty() && derived.filteredEmails === state.filteredEmails)
                    ) {
                        state.selectedIds
                    } else {
                        val validIds = derived.filteredEmails.mapTo(HashSet(derived.filteredEmails.size)) { it.id }
                        state.selectedIds.filterTo(LinkedHashSet()) { it in validIds }
                    }
                    droppedCount = if (state.isSelectionMode && prunedSelectedIds.size < state.selectedIds.size) {
                        state.selectedIds.size - prunedSelectedIds.size
                    } else {
                        0
                    }
                    state.copy(
                        emails = derived.emails,
                        pinnedIds = derived.pinnedIds,
                        watchedIds = derived.watchedIds,
                        appliedSearchQuery = derived.appliedQuery,
                        filteredEmails = derived.filteredEmails,
                        sections = derived.sections,
                        filterCounts = derived.filterCounts,
                        selectedIds = prunedSelectedIds,
                        activeCount = derived.activeCount,
                        pinnedCount = derived.pinnedCount,
                        watchedCount = derived.watchedCount,
                        accountGeneration = derived.accountGeneration,
                    )
                }
                _appliedEmailsVersion.value = derived.version
                if (droppedCount > 0) {
                    onSelectionPruned(droppedCount, derived.accountGeneration)
                }
            }
        }
    }

    /**
     * Keeps the lightweight [MaskHygieneSummary] (used by the closed-sheet list banner) and the
     * dormancy deadline timer independent from the full [MaskHygieneReport] derivation, so lazily
     * deriving or clearing the full sheet report while the sheet is closed never hides the banner.
     */
    private fun observeHygieneSummary() {
        val hygieneInputFlow = combine(
            emailsFlow,
            hygieneRefreshTrigger,
        ) { versionedEmails, _ -> versionedEmails }

        scope.launch {
            hygieneInputFlow.collectLatest { versionedEmails ->
                if (versionedEmails.accountGeneration != currentAccountGeneration()) return@collectLatest
                val (summary, nextDeadlineMs) = withContext(defaultDispatcher) {
                    val now = Instant.ofEpochMilli(clockMillis())
                    MaskHygieneAnalyzer.summarize(versionedEmails.emails, now) to
                        MaskHygieneAnalyzer.nextDormancyDeadlineMillis(versionedEmails.emails, now)
                }
                if (versionedEmails.accountGeneration != currentAccountGeneration()) return@collectLatest
                nextDormancyDeadlineFlow.value = nextDeadlineMs
                uiState.update { state ->
                    if (state.hygieneSummary == summary) state else state.copy(hygieneSummary = summary)
                }
            }
        }

        scope.launch {
            combine(
                uiState.subscriptionCount
                    .map { it > 0 }
                    .distinctUntilChanged(),
                nextDormancyDeadlineFlow,
            ) { hasSubscribers, deadlineMs ->
                if (hasSubscribers) deadlineMs else null
            }
                .distinctUntilChanged()
                .collectLatest { deadlineMs ->
                    if (deadlineMs == null) return@collectLatest
                    var minDelayMs = 1L
                    while (true) {
                        val sleepStartMs = clockMillis()
                        val remainingMs = deadlineMs - sleepStartMs
                        if (remainingMs <= 0L) {
                            hygieneRefreshTrigger.update { it + 1L }
                            return@collectLatest
                        }
                        delay(remainingMs.coerceAtLeast(minDelayMs))
                        val afterMs = clockMillis()
                        if (afterMs >= deadlineMs) {
                            hygieneRefreshTrigger.update { it + 1L }
                            return@collectLatest
                        }
                        minDelayMs = if (afterMs <= sleepStartMs) {
                            MIN_CLOCK_RETRY_DELAY_MS
                        } else {
                            1L
                        }
                    }
                }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeHygieneReport() {
        scope.launch {
            hygieneOpenGenerationFlow
                .flatMapLatest { openGeneration ->
                    if (openGeneration != null) {
                        combine(
                            emailsFlow,
                            hygieneRefreshTrigger,
                        ) { versionedEmails, _ -> versionedEmails to openGeneration }
                    } else {
                        emptyFlow()
                    }
                }
                .collectLatest { (versionedEmails, openGeneration) ->
                    if (versionedEmails.accountGeneration != currentAccountGeneration()) return@collectLatest
                    if (hygieneOpenGenerationFlow.value != openGeneration) return@collectLatest
                    val report = withContext(defaultDispatcher) {
                        val now = Instant.ofEpochMilli(clockMillis())
                        MaskHygieneAnalyzer.analyze(versionedEmails.emails, now)
                    }
                    if (versionedEmails.accountGeneration != currentAccountGeneration()) return@collectLatest
                    if (hygieneOpenGenerationFlow.value != openGeneration) return@collectLatest
                    var resolvedInitialBucket: MaskHygieneBucket? = null
                    uiState.update { state ->
                        if (!state.hygieneSheetVisible || hygieneOpenGenerationFlow.value != openGeneration) {
                            return@update state
                        }
                        val nextBucket = state.selectedHygieneBucket
                            ?: report.firstNonEmptyBucket()
                            ?: MaskHygieneBucket.PENDING
                        resolvedInitialBucket = if (state.selectedHygieneBucket == null) nextBucket else null
                        if (
                            state.hygieneReport == report &&
                            state.selectedHygieneBucket == nextBucket &&
                            !state.isHygieneReportLoading
                        ) {
                            state
                        } else {
                            state.copy(
                                hygieneReport = report,
                                selectedHygieneBucket = nextBucket,
                                isHygieneReportLoading = false,
                            )
                        }
                    }
                    resolvedInitialBucket?.let { bucket ->
                        savedStateHandle[KEY_HYGIENE_SELECTED_BUCKET] = bucket.name
                    }
                }
        }
    }

    private fun deriveListData(filtered: FilteredWithCounts, nowSec: Long): DerivedListData =
        DerivedListData(
            version = filtered.version,
            accountGeneration = filtered.accountGeneration,
            emails = filtered.emails,
            pinnedIds = filtered.pinnedIds,
            watchedIds = filtered.watchedIds,
            appliedQuery = filtered.appliedQuery,
            filteredEmails = filtered.filteredEmails,
            sections = groupMasksForSort(
                emails = filtered.filteredEmails,
                sort = filtered.sort,
                nowSec = nowSec,
                pinnedIds = filtered.pinnedIds,
                selectedFilter = filtered.selectedFilter,
            ),
            filterCounts = filtered.filterCounts,
            activeCount = filtered.activeCount,
            pinnedCount = filtered.pinnedCount,
            watchedCount = filtered.watchedCount,
        )

    private fun observeMinuteTick() {
        scope.launch {
            uiState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collectLatest { hasSubscribers ->
                    if (hasSubscribers) {
                        while (true) {
                            _minuteEpochFlow.value = currentMinuteSec()
                            refreshHygieneIfDue()
                            val nowMs = clockMillis()
                            val delayMs = (MaskedEmailListViewModel.MINUTE_MS -
                                Math.floorMod(nowMs, MaskedEmailListViewModel.MINUTE_MS)).coerceAtLeast(1L)
                            delay(delayMs)
                        }
                    }
                }
        }
    }

    private data class EmailsWithCounts(
        val version: Long,
        val accountGeneration: Long,
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val watchedIds: Set<String>,
        val accountFilterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
        val pinnedCount: Int,
        val watchedCount: Int,
    )

    private data class FilteredWithCounts(
        val version: Long,
        val accountGeneration: Long,
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val watchedIds: Set<String>,
        val filterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
        val pinnedCount: Int,
        val watchedCount: Int,
        val appliedQuery: String,
        val selectedFilter: EmailFilter,
        val sort: MaskSort,
        val filteredEmails: List<MaskedEmail>,
    )

    private data class DerivedListData(
        val version: Long,
        val accountGeneration: Long,
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val watchedIds: Set<String>,
        val appliedQuery: String,
        val filteredEmails: List<MaskedEmail>,
        val sections: List<MaskListSection>,
        val filterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
        val pinnedCount: Int,
        val watchedCount: Int,
    )

    companion object {
        internal const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_SELECTED_FILTER = "selected_filter"
        internal const val KEY_HYGIENE_SHEET_VISIBLE = "hygiene_sheet_visible"
        internal const val KEY_HYGIENE_SELECTED_BUCKET = "hygiene_selected_bucket"
        internal const val KEY_HYGIENE_REOPEN_ON_RESUME = "hygiene_reopen_on_resume"
        private const val MIN_CLOCK_RETRY_DELAY_MS = 1_000L
        internal val EMPTY_FILTER_COUNTS: Map<EmailFilter, Int> = EmailFilter.countsOf(emptyList())

        internal fun minuteFloorSec(epochMillis: Long): Long =
            (epochMillis / MaskedEmailListViewModel.MINUTE_MS) * 60L

        internal fun readInitialSearchQuery(savedStateHandle: SavedStateHandle): String =
            savedStateHandle.get<String>(KEY_SEARCH_QUERY)
                ?.take(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH)
                .orEmpty()

        internal fun readInitialSelectedFilter(savedStateHandle: SavedStateHandle): EmailFilter =
            savedStateHandle.get<String>(KEY_SELECTED_FILTER)
                ?.let { name -> runCatching { EmailFilter.valueOf(name) }.getOrNull() }
                ?: EmailFilter.ALL

        internal fun readInitialHygieneSheetVisible(savedStateHandle: SavedStateHandle): Boolean =
            savedStateHandle.get<Boolean>(KEY_HYGIENE_SHEET_VISIBLE) == true

        internal fun readInitialHygieneBucket(savedStateHandle: SavedStateHandle): MaskHygieneBucket? =
            savedStateHandle.get<String>(KEY_HYGIENE_SELECTED_BUCKET)
                ?.let { name -> runCatching { MaskHygieneBucket.valueOf(name) }.getOrNull() }

        internal fun initialUiState(
            savedStateHandle: SavedStateHandle,
            accountGeneration: Long = 0L,
        ): MaskedEmailListUiState {
            val initialQuery = readInitialSearchQuery(savedStateHandle)
            val initialFilter = readInitialSelectedFilter(savedStateHandle)
            val initialHygieneSheetVisible = readInitialHygieneSheetVisible(savedStateHandle)
            return MaskedEmailListUiState(
                selectedFilter = initialFilter,
                appliedSearchQuery = initialQuery,
                filteredEmails = emptyList(),
                sections = emptyList(),
                filterCounts = EMPTY_FILTER_COUNTS,
                hygieneReport = MaskHygieneReport.EMPTY,
                isHygieneReportLoading = initialHygieneSheetVisible,
                hygieneSummary = MaskHygieneSummary.EMPTY,
                hygieneSheetVisible = initialHygieneSheetVisible,
                selectedHygieneBucket = readInitialHygieneBucket(savedStateHandle),
                accountGeneration = accountGeneration,
            )
        }
    }
}
