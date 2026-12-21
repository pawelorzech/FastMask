package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.DefaultDispatcher
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.core.SingleFlight
import com.fastmask.core.runSuspendCatching
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import dagger.hilt.android.lifecycle.HiltViewModel
import com.fastmask.core.QuietWriteFailure
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant
import javax.inject.Inject

@HiltViewModel
class MaskedEmailListViewModel @Inject constructor(
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    private val maskSortSetting: MaskSortSetting,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val savedStateHandle: SavedStateHandle,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val _events = Channel<MaskedEmailListEvent>(Channel.BUFFERED)
    val events: Flow<MaskedEmailListEvent> = _events.receiveAsFlow()

    fun createRandomMask() {
        if (_uiState.value.isCreatingRandom) return
        _uiState.update { it.copy(isCreatingRandom = true) }
        viewModelScope.launch {
            // finally: whatever ends this coroutine (an exception included) must release
            // the flag, or the FAB spins forever and every later tap is ignored.
            val result = try {
                maskedEmailRepository.createMaskedEmail(CreateMaskedEmailParams())
            } finally {
                _uiState.update { it.copy(isCreatingRandom = false) }
            }
            result.fold(
                onSuccess = { created ->
                    _events.send(MaskedEmailListEvent.RandomCreated(id = created.id, email = created.email))
                },
                onFailure = { error ->
                    _events.send(
                        MaskedEmailListEvent.RandomFailed(
                            UiErrors.messageRes(error, R.string.error_create_mask),
                        ),
                    )
                },
            )
        }
    }

    val session: StateFlow<Session> = sessionRepository.session

    val tutorialCompleted: StateFlow<Boolean> = sessionRepository.tutorialCompleted

    fun markTutorialCompleted() {
        viewModelScope.launch(QuietWriteFailure) {
            sessionRepository.completeTutorial()
        }
    }

    /** Undo promises the previous state: a DISABLED mask must not come back accepting mail. */
    fun restoreMask(id: String, restoreTo: EmailState) {
        clearMutationError()
        viewModelScope.launch {
            maskedEmailRepository.updateMaskedEmail(id, UpdateMaskedEmailParams(state = restoreTo))
                .onFailure { error ->
                    // Undo silently "succeeding" while the mask stays archived is worse than an error banner.
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                }
        }
    }

    fun togglePin(email: MaskedEmail) {
        if (email.state == EmailState.DELETED) return
        viewModelScope.launch(QuietWriteFailure) {
            pinnedMasksRepository.togglePinned(email.id)
        }
    }

    fun toggleMaskState(email: MaskedEmail) {
        if (email.state == EmailState.DELETED) return
        val next = if (email.state.isActive) EmailState.DISABLED else EmailState.ENABLED
        clearMutationError()
        viewModelScope.launch {
            maskedEmailRepository.updateMaskedEmail(email.id, UpdateMaskedEmailParams(state = next))
                .onFailure { error ->
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                }
        }
    }

    fun archiveMask(email: MaskedEmail) {
        if (email.state == EmailState.DELETED) return
        clearMutationError()
        viewModelScope.launch {
            maskedEmailRepository.archiveMaskedEmail(email.id).fold(
                onSuccess = {
                    _events.send(MaskedEmailListEvent.MaskArchived(id = email.id, previousState = email.state))
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.email_detail_error_delete, retryable = false))
                    }
                },
            )
        }
    }

    // Bumped on every selection session start/exit so an in-flight bulk result only
    // updates selectedIds or closes selection mode for the session that launched it.
    private var selectionSessionId: Long = 0L

    fun enterSelectionMode(initialId: String? = null) {
        if (!_uiState.value.isSelectionMode) {
            selectionSessionId++
        }
        _uiState.update { state ->
            val baseSelected = if (state.isSelectionMode) state.selectedIds else emptySet()
            val nextSelected = if (initialId != null && state.emails.any { it.id == initialId }) {
                baseSelected + initialId
            } else {
                baseSelected
            }
            state.copy(isSelectionMode = true, selectedIds = nextSelected)
        }
    }

    fun toggleSelection(id: String) {
        val snapshot = _uiState.value
        if (snapshot.emails.none { it.id == id }) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        _uiState.update { state ->
            if (state.emails.none { it.id == id }) return@update state
            val baseSelected = if (state.isSelectionMode) state.selectedIds else emptySet()
            val nextSelected = if (id in baseSelected) {
                baseSelected - id
            } else {
                baseSelected + id
            }
            state.copy(isSelectionMode = true, selectedIds = nextSelected)
        }
    }

    fun toggleSelectAllVisible() {
        val snapshot = _uiState.value
        if (snapshot.filteredEmails.isEmpty()) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        _uiState.update { state ->
            val visibleIds = state.filteredEmails.map { it.id }
            if (visibleIds.isEmpty()) return@update state
            val baseSelected = if (state.isSelectionMode) state.selectedIds else emptySet()
            val allSelected = visibleIds.all { it in baseSelected }
            val nextSelected = if (allSelected) {
                baseSelected - visibleIds.toSet()
            } else {
                baseSelected + visibleIds
            }
            state.copy(isSelectionMode = true, selectedIds = nextSelected)
        }
    }

    fun exitSelectionMode() {
        if (_uiState.value.isSelectionMode || _uiState.value.selectedIds.isNotEmpty()) {
            selectionSessionId++
        }
        _uiState.update { state ->
            if (!state.isSelectionMode && state.selectedIds.isEmpty()) {
                state
            } else {
                state.copy(isSelectionMode = false, selectedIds = emptySet())
            }
        }
    }

    fun bulkEnableSelected() {
        val targets = _uiState.value.selectedEmails.filter { !it.state.isActive }
        runBulkStateUpdate(
            targets = targets,
            targetState = EmailState.ENABLED,
            fallbackErrorRes = R.string.error_update_mask,
        )
    }

    fun bulkDisableSelected() {
        val targets = _uiState.value.selectedEmails.filter { it.state.isActive }
        runBulkStateUpdate(
            targets = targets,
            targetState = EmailState.DISABLED,
            fallbackErrorRes = R.string.error_update_mask,
        )
    }

    fun bulkArchiveSelected() {
        val snapshot = _uiState.value
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            _uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val targets = snapshot.selectedEmails.filter { it.state != EmailState.DELETED }
        if (targets.isEmpty()) return
        val requestSessionId = selectionSessionId
        val previousStates = targets.associate { it.id to it.state }
        clearMutationError()
        _uiState.update { it.copy(isBulkUpdating = true) }
        viewModelScope.launch {
            val result = try {
                maskedEmailRepository.archiveMaskedEmails(targets.map { it.id })
            } finally {
                _uiState.update { it.copy(isBulkUpdating = false) }
            }
            result.fold(
                onSuccess = { batch ->
                    val archivedPrevious = previousStates.filterKeys { it in batch.succeededIds }
                    if (archivedPrevious.isNotEmpty()) {
                        _events.send(MaskedEmailListEvent.MasksBulkArchived(archivedPrevious))
                    }
                    applyBulkOutcome(batch, requestSessionId)
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.email_detail_error_delete, retryable = false))
                    }
                },
            )
        }
    }

    fun restoreMasks(previousStates: Map<String, EmailState>) {
        if (previousStates.isEmpty()) return
        if (_uiState.value.cachedAt != null) {
            _uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        clearMutationError()
        val updates = previousStates.mapValues { (_, state) -> UpdateMaskedEmailParams(state = state) }
        viewModelScope.launch {
            maskedEmailRepository.updateMaskedEmails(updates).fold(
                onSuccess = { batch ->
                    if (batch.hasFailures) {
                        _uiState.update {
                            it.copy(
                                error = UiError(
                                    message = R.string.list_bulk_partial_error,
                                    action = UiErrorAction.NONE,
                                    formatArgs = listOf(batch.failedIds.size),
                                ),
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                },
            )
        }
    }

    private fun runBulkStateUpdate(
        targets: List<MaskedEmail>,
        targetState: EmailState,
        @StringRes fallbackErrorRes: Int,
    ) {
        val snapshot = _uiState.value
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            _uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        if (targets.isEmpty()) return
        val requestSessionId = selectionSessionId
        clearMutationError()
        _uiState.update { it.copy(isBulkUpdating = true) }
        val patch = UpdateMaskedEmailParams(state = targetState)
        val updates = targets.associate { it.id to patch }
        viewModelScope.launch {
            val result = try {
                maskedEmailRepository.updateMaskedEmails(updates)
            } finally {
                _uiState.update { it.copy(isBulkUpdating = false) }
            }
            result.fold(
                onSuccess = { batch -> applyBulkOutcome(batch, requestSessionId) },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, fallbackErrorRes, retryable = false))
                    }
                },
            )
        }
    }

    private fun applyBulkOutcome(batch: BatchMutationResult, requestSessionId: Long) {
        val sameSession = selectionSessionId == requestSessionId
        if (batch.hasFailures) {
            _uiState.update { state ->
                val nextSelected = if (sameSession && state.isSelectionMode) {
                    val validIds = state.emails.mapTo(HashSet(state.emails.size)) { it.id }
                    batch.failedIds.filterTo(LinkedHashSet()) { it in validIds }
                } else {
                    state.selectedIds
                }
                state.copy(
                    selectedIds = nextSelected,
                    error = UiError(
                        message = R.string.list_bulk_partial_error,
                        action = UiErrorAction.NONE,
                        formatArgs = listOf(batch.failedIds.size),
                    ),
                )
            }
        } else if (sameSession && _uiState.value.isSelectionMode) {
            exitSelectionMode()
        }
    }

    /** The banner's dismiss: a failed mutation has no retry, so without this its error would stay until the next successful load. */
    fun dismissError() = clearMutationError()

    private fun clearMutationError() {
        _uiState.update { if (it.error == null) it else it.copy(error = null) }
    }

    internal var clockMillis: () -> Long = System::currentTimeMillis

    private fun currentMinuteSec(): Long = (clockMillis() / MINUTE_MS) * 60L

    private val initialSearchQuery = savedStateHandle.get<String>(KEY_SEARCH_QUERY)
        ?.take(MAX_SEARCH_QUERY_LENGTH)
        .orEmpty()
    private val initialSelectedFilter = savedStateHandle.get<String>(KEY_SELECTED_FILTER)
        ?.let { name -> runCatching { EmailFilter.valueOf(name) }.getOrNull() }
        ?: EmailFilter.ALL

    private val _uiState = MutableStateFlow(
        MaskedEmailListUiState(
            searchQuery = initialSearchQuery,
            selectedFilter = initialSelectedFilter,
            appliedSearchQuery = initialSearchQuery,
            filteredEmails = emptyList(),
            sections = emptyList(),
            filterCounts = EMPTY_FILTER_COUNTS,
        ),
    )
    val uiState: StateFlow<MaskedEmailListUiState> = _uiState.asStateFlow()

    private val emailsFlow = MutableStateFlow<List<MaskedEmail>>(emptyList())
    private val searchQueryFlow = MutableStateFlow(initialSearchQuery)
    private val selectedFilterFlow = MutableStateFlow(initialSelectedFilter)
    private val sortFlow = MutableStateFlow(MaskSort.DEFAULT)
    private val minuteEpochFlow = MutableStateFlow(currentMinuteSec())

    private var lastFetchStartedAt: Long? = null
    private var fetchInFlight = false
    private val pendingDeltas = mutableListOf<MaskedEmailChange>()

    private val fetchFlight = SingleFlight<Boolean>(
        scope = viewModelScope,
        merge = { queued, new -> queued || new },
        start = { userInitiated ->
            val hadData = _uiState.value.emails.isNotEmpty()
            if (userInitiated || !hadData) {
                _uiState.update { it.copy(isLoading = true, error = null) }
            }
            lastFetchStartedAt = clockMillis()
            fetchInFlight = true
            pendingDeltas.clear()
            suspend { fetchOnce(userInitiated) }
        },
    )

    init {
        observeDerivedState()
        observeMinuteTick()
        loadMaskedEmails()
        viewModelScope.launch {
            maskedEmailRepository.changes.collect { change ->
                applyChange(change)
            }
        }
        viewModelScope.launch {
            maskSortSetting.sort.collect { sort ->
                _uiState.update { if (it.sort == sort) it else it.copy(sort = sort) }
                sortFlow.value = sort
            }
        }
    }

    private fun applyChange(change: MaskedEmailChange) {
        when (change) {
            is MaskedEmailChange.Upserted -> {
                if (fetchInFlight) pendingDeltas.add(change)
                emailsFlow.update { emails ->
                    emails.applyDelta(change).mostRecentFirst()
                }
            }
            is MaskedEmailChange.Destroyed -> {
                if (fetchInFlight) pendingDeltas.add(change)
                emailsFlow.update { emails ->
                    emails.applyDelta(change)
                }
                viewModelScope.launch(QuietWriteFailure) {
                    pinnedMasksRepository.setPinned(change.id, pinned = false)
                }
            }
            MaskedEmailChange.FullRefresh -> refreshMaskedEmails()
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeDerivedState() {
        var isFirstQuery = true
        val debouncedQueryFlow = searchQueryFlow
            .debounce { query ->
                if (isFirstQuery || query.isBlank()) {
                    isFirstQuery = false
                    0L
                } else {
                    SEARCH_DEBOUNCE_MS
                }
            }
            .distinctUntilChanged()

        val emailsWithCountsFlow = combine(
            emailsFlow,
            pinnedMasksRepository.pinnedIds,
        ) { emails, pinnedIds ->
            withContext(defaultDispatcher) {
                val accountCounts = EmailFilter.countsOf(emails, pinnedIds = pinnedIds)
                EmailsWithCounts(
                    emails = emails,
                    pinnedIds = pinnedIds,
                    accountFilterCounts = accountCounts,
                    activeCount = accountCounts[EmailFilter.ENABLED] ?: 0,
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
                val filterCounts = if (query.isBlank()) {
                    emailsWithCounts.accountFilterCounts
                } else {
                    EmailFilter.countsOf(emailsWithCounts.emails, query, emailsWithCounts.pinnedIds)
                }
                FilteredWithCounts(
                    emails = emailsWithCounts.emails,
                    pinnedIds = emailsWithCounts.pinnedIds,
                    filterCounts = filterCounts,
                    activeCount = emailsWithCounts.activeCount,
                    appliedQuery = query,
                    selectedFilter = filter,
                    sort = sort,
                    filteredEmails = filterMasks(emailsWithCounts.emails, query, filter, emailsWithCounts.pinnedIds)
                        .sortedWith(sort.comparator()),
                )
            }
        }

        val derivedFlow = combine(
            filteredFlow,
            minuteEpochFlow,
        ) { filtered, nowSec ->
            withContext(defaultDispatcher) {
                DerivedListData(
                    emails = filtered.emails,
                    pinnedIds = filtered.pinnedIds,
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
                )
            }
        }

        viewModelScope.launch {
            derivedFlow.collect { derived ->
                _uiState.update { state ->
                    val prunedSelectedIds = if (state.selectedIds.isEmpty()) {
                        state.selectedIds
                    } else {
                        val validIds = derived.emails.mapTo(HashSet(derived.emails.size)) { it.id }
                        state.selectedIds.filterTo(LinkedHashSet()) { it in validIds }
                    }
                    state.copy(
                        emails = derived.emails,
                        pinnedIds = derived.pinnedIds,
                        appliedSearchQuery = derived.appliedQuery,
                        filteredEmails = derived.filteredEmails,
                        sections = derived.sections,
                        filterCounts = derived.filterCounts,
                        selectedIds = prunedSelectedIds,
                        activeCount = derived.activeCount,
                    )
                }
            }
        }
    }

    private fun observeMinuteTick() {
        viewModelScope.launch {
            _uiState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collectLatest { hasSubscribers ->
                    if (hasSubscribers) {
                        while (true) {
                            minuteEpochFlow.value = currentMinuteSec()
                            val nowMs = clockMillis()
                            val delayMs = (MINUTE_MS - Math.floorMod(nowMs, MINUTE_MS)).coerceAtLeast(1L)
                            delay(delayMs)
                        }
                    }
                }
        }
    }

    fun loadMaskedEmails() {
        // A pull-to-refresh that lands while a silent refresh is in flight is only queued, and
        // the queued run raises the flag later; without this the indicator snaps back at once.
        _uiState.update { if (it.isLoading) it else it.copy(isLoading = true) }
        fetchFlight.request(true)
    }

    // Silent: a failed background refresh must not replace good data with an
    // error banner; slightly stale masks are better.
    fun refreshMaskedEmails() = fetchFlight.request(false)

    fun refreshIfStale() {
        val last = lastFetchStartedAt
        if (last == null || clockMillis() - last > STALE_AFTER_MS) refreshMaskedEmails()
    }

    private suspend fun applyFetchedEmails(
        rawEmails: List<MaskedEmail>,
        cachedAt: Instant?,
        userInitiated: Boolean,
        error: UiError? = null,
    ) {
        val sorted = withContext(defaultDispatcher) { rawEmails.mostRecentFirst() }
        val reconciled = if (pendingDeltas.isEmpty()) {
            sorted
        } else {
            pendingDeltas.fold(sorted) { list, delta -> list.applyDelta(delta) }.mostRecentFirst()
        }
        fetchInFlight = false
        pendingDeltas.clear()
        if (cachedAt == null) {
            val validIds = reconciled.mapTo(HashSet(reconciled.size)) { it.id }
            runSuspendCatching { pinnedMasksRepository.prune(validIds) }
        }
        minuteEpochFlow.value = currentMinuteSec()
        if (reconciled != emailsFlow.value) {
            emailsFlow.value = reconciled
            _uiState.first { it.emails === emailsFlow.value }
        }
        _uiState.update {
            it.copy(
                isLoading = false,
                cachedAt = cachedAt,
                error = when {
                    error != null -> error
                    cachedAt != null || userInitiated || it.error?.action != UiErrorAction.NONE -> null
                    else -> it.error
                },
            )
        }
    }

    private suspend fun fetchOnce(userInitiated: Boolean) {
        try {
            maskedEmailRepository.getMaskedEmails().fold(
                onSuccess = { emails ->
                    applyFetchedEmails(emails, cachedAt = null, userInitiated = userInitiated)
                },
                onFailure = { error ->
                    lastFetchStartedAt = null
                    // The most common reason to open the app is reading back an address
                    // already created, which must not require a connection.
                    val cached = if (emailsFlow.value.isEmpty() && _uiState.value.emails.isEmpty()) {
                        maskedEmailRepository.cachedMaskedEmails()
                    } else {
                        null
                    }
                    val reconciledCached = cached?.let {
                        pendingDeltas.fold(it.masks) { list, delta -> list.applyDelta(delta) }
                    }
                    val current = _uiState.value
                    when {
                        // Already showing the offline snapshot and the refresh failed for lack of a
                        // connection: the "Offline" banner says exactly that. A second error banner
                        // on top of it would only repeat it.
                        current.cachedAt != null && error is IOException -> {
                            _uiState.update { it.copy(isLoading = false) }
                        }
                        cached != null && reconciledCached != null && reconciledCached.isNotEmpty() -> {
                            // Shown, never hidden: presenting stale masks as current
                            // would be a quiet lie about which addresses still exist.
                            // Only network failures fall back silently to the Offline banner;
                            // non-network errors (e.g. revoked token, server error) still surface
                            // via InlineErrorBanner so the user sees the sign-in or retry action.
                            val fallbackError = if (error is IOException) {
                                null
                            } else {
                                UiErrors.of(error, R.string.error_load_emails, retryable = true)
                            }
                            applyFetchedEmails(
                                cached.masks,
                                cachedAt = cached.cachedAt,
                                userInitiated = userInitiated,
                                error = fallbackError,
                            )
                        }
                        userInitiated || current.emails.isEmpty() -> {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    error = UiErrors.of(error, R.string.error_load_emails, retryable = true),
                                )
                            }
                        }
                        else -> {
                            _uiState.update { it.copy(isLoading = false) }
                        }
                    }
                },
            )
        } finally {
            fetchInFlight = false
            pendingDeltas.clear()
        }
    }

    fun onSearchQueryChange(query: String) {
        // A hardware keyboard / IME paste bypasses any custom paste action, and
        // comparing an unbounded document on every keystroke makes typing lag.
        val boundedQuery = query.take(MAX_SEARCH_QUERY_LENGTH)
        savedStateHandle[KEY_SEARCH_QUERY] = boundedQuery
        _uiState.update { it.copy(searchQuery = boundedQuery) }
        searchQueryFlow.value = boundedQuery
    }

    fun onFilterChange(filter: EmailFilter) {
        savedStateHandle[KEY_SELECTED_FILTER] = filter.name
        _uiState.update { it.copy(selectedFilter = filter) }
        selectedFilterFlow.value = filter
    }

    fun onSortFieldChange(field: MaskSortField) {
        updateSort(_uiState.value.sort.withField(field))
    }

    fun onSortDirectionChange(direction: SortDirection) {
        updateSort(_uiState.value.sort.copy(direction = direction))
    }

    private fun updateSort(sort: MaskSort) {
        if (_uiState.value.sort == sort) return
        _uiState.update { it.copy(sort = sort) }
        sortFlow.value = sort
        viewModelScope.launch(QuietWriteFailure) {
            maskSortSetting.setSort(sort)
        }
    }

    private data class EmailsWithCounts(
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val accountFilterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
    )

    private data class FilteredWithCounts(
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val filterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
        val appliedQuery: String,
        val selectedFilter: EmailFilter,
        val sort: MaskSort,
        val filteredEmails: List<MaskedEmail>,
    )

    private data class DerivedListData(
        val emails: List<MaskedEmail>,
        val pinnedIds: Set<String>,
        val appliedQuery: String,
        val filteredEmails: List<MaskedEmail>,
        val sections: List<MaskListSection>,
        val filterCounts: Map<EmailFilter, Int>,
        val activeCount: Int,
    )

    companion object {
        internal const val MAX_SEARCH_QUERY_LENGTH = 256
        internal const val STALE_AFTER_MS = 30_000L
        internal const val SEARCH_DEBOUNCE_MS = 150L
        internal const val MINUTE_MS = 60_000L
        private const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_SELECTED_FILTER = "selected_filter"
        private val EMPTY_FILTER_COUNTS: Map<EmailFilter, Int> = EmailFilter.countsOf(emptyList())
    }
}

data class MaskedEmailListUiState(
    val isLoading: Boolean = false,
    val emails: List<MaskedEmail> = emptyList(),
    val searchQuery: String = "",
    val cachedAt: Instant? = null,
    val selectedFilter: EmailFilter = EmailFilter.ALL,
    val sort: MaskSort = MaskSort.DEFAULT,
    val error: UiError? = null,
    val isCreatingRandom: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val isSelectionMode: Boolean = false,
    val isBulkUpdating: Boolean = false,
    val pinnedIds: Set<String> = emptySet(),
    val appliedSearchQuery: String = searchQuery,
    val filteredEmails: List<MaskedEmail> = filterMasks(emails, appliedSearchQuery, selectedFilter, pinnedIds)
        .sortedWith(sort.comparator()),
    val sections: List<MaskListSection> = groupMasksForSort(
        emails = filteredEmails,
        sort = sort,
        nowSec = Instant.now().epochSecond,
        pinnedIds = pinnedIds,
        selectedFilter = selectedFilter,
    ),
    val filterCounts: Map<EmailFilter, Int> = EmailFilter.countsOf(emails, appliedSearchQuery, pinnedIds),
    val activeCount: Int = emails.count(EmailFilter.ENABLED::matches),
) {
    val inlineError: UiError?
        get() = error?.takeIf { emails.isNotEmpty() }

    val selectedEmails: List<MaskedEmail> by lazy(LazyThreadSafetyMode.NONE) {
        if (selectedIds.isEmpty()) emptyList() else emails.filter { it.id in selectedIds }
    }

    val allVisibleSelected: Boolean
        get() = filteredEmails.isNotEmpty() && filteredEmails.all { it.id in selectedIds }

    val canBulkEnable: Boolean
        get() = selectedEmails.any { !it.state.isActive }

    val canBulkDisable: Boolean
        get() = selectedEmails.any { it.state.isActive }

    val canBulkArchive: Boolean
        get() = selectedEmails.any { it.state != EmailState.DELETED }
}

private fun List<MaskedEmail>.applyDelta(change: MaskedEmailChange): List<MaskedEmail> = when (change) {
    is MaskedEmailChange.Upserted -> {
        val index = indexOfFirst { it.id == change.mask.id }
        if (index >= 0) {
            toMutableList().apply { set(index, change.mask) }
        } else {
            listOf(change.mask) + this
        }
    }
    is MaskedEmailChange.Destroyed -> {
        val updated = filterNot { it.id == change.id }
        if (updated.size == size) this else updated
    }
    MaskedEmailChange.FullRefresh -> this
}

private fun List<MaskedEmail>.mostRecentFirst(): List<MaskedEmail> =
    sortedByDescending { mask -> mask.lastActivityAt }

sealed interface MaskedEmailListEvent {
    data class RandomCreated(val email: String, val id: String = "") : MaskedEmailListEvent
    data class RandomFailed(@StringRes val messageRes: Int) : MaskedEmailListEvent
    data class MaskArchived(val id: String, val previousState: EmailState) : MaskedEmailListEvent
    data class MasksBulkArchived(val previousStates: Map<String, EmailState>) : MaskedEmailListEvent
}

