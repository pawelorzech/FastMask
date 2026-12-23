package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.DefaultDispatcher
import com.fastmask.core.QuietWriteFailure
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.hygiene.MaskHygieneReport
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

@HiltViewModel
class MaskedEmailListViewModel @Inject constructor(
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    private val maskSortSetting: MaskSortSetting,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val swipeActionSetting: SwipeActionSetting,
    private val savedStateHandle: SavedStateHandle,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {

    private val _events = Channel<MaskedEmailListEvent>(Channel.BUFFERED)
    val events: Flow<MaskedEmailListEvent> = _events.receiveAsFlow()

    val session: StateFlow<Session> = sessionRepository.session

    val tutorialCompleted: StateFlow<Boolean> = sessionRepository.tutorialCompleted

    internal var clockMillis: () -> Long = System::currentTimeMillis

    private val _uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(savedStateHandle))
    val uiState: StateFlow<MaskedEmailListUiState> = _uiState.asStateFlow()

    private val syncCoordinator: ListSyncCoordinator = ListSyncCoordinator(
        scope = viewModelScope,
        maskedEmailRepository = maskedEmailRepository,
        defaultDispatcher = defaultDispatcher,
        uiState = _uiState,
        clockMillis = { clockMillis() },
        onRefreshMinuteEpoch = { derivationPipeline.refreshMinuteEpoch() },
        awaitEmailsApplied = { targetVersion ->
            derivationPipeline.appliedEmailsVersion.first { it >= targetVersion }
        },
        onFreshFetch = { emails ->
            val validIds = emails.mapTo(HashSet(emails.size)) { it.id }
            val nonArchivedIds = emails.filter { it.state != EmailState.DELETED }
                .mapTo(HashSet(emails.size)) { it.id }
            runSuspendCatching { pinnedMasksRepository.prune(validIds) }
            runSuspendCatching { watchedMasksRepository.prune(nonArchivedIds) }
        },
        onDestroyed = { id ->
            val generation = sessionRepository.accountGeneration
            viewModelScope.launch(QuietWriteFailure) {
                pinnedMasksRepository.setPinned(id, pinned = false)
                watchedMasksRepository.setWatched(
                    id = id,
                    watched = false,
                    expectedGeneration = generation,
                )
            }
        },
    )

    private val derivationPipeline: ListDerivationPipeline = ListDerivationPipeline(
        scope = viewModelScope,
        emailsFlow = syncCoordinator.emailsFlow,
        uiState = _uiState,
        maskSortSetting = maskSortSetting,
        savedStateHandle = savedStateHandle,
        defaultDispatcher = defaultDispatcher,
        clockMillis = { clockMillis() },
        pinnedIdsFlow = pinnedMasksRepository.pinnedIds,
        watchedIdsFlow = watchedMasksRepository.watchedIds,
    )

    val searchQuery: StateFlow<String> = derivationPipeline.searchQueryFlow

    val nowSec: StateFlow<Long> = derivationPipeline.minuteEpochFlow

    private val selectionBulkCoordinator = ListSelectionBulkCoordinator(
        scope = viewModelScope,
        maskedEmailRepository = maskedEmailRepository,
        uiState = _uiState,
        emitEvent = _events::send,
        clearMutationError = ::clearMutationError,
    )

    init {
        derivationPipeline.start()
        syncCoordinator.start()
        observeSwipeActions()
    }

    private fun observeSwipeActions() {
        viewModelScope.launch {
            swipeActionSetting.swipeStartToEnd.collect { action ->
                _uiState.update { if (it.swipeStartToEnd == action) it else it.copy(swipeStartToEnd = action) }
            }
        }
        viewModelScope.launch {
            swipeActionSetting.swipeEndToStart.collect { action ->
                _uiState.update { if (it.swipeEndToStart == action) it else it.copy(swipeEndToStart = action) }
            }
        }
    }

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
        val generation = sessionRepository.accountGeneration
        clearMutationError()
        viewModelScope.launch {
            maskedEmailRepository.archiveMaskedEmail(email.id).fold(
                onSuccess = {
                    viewModelScope.launch(QuietWriteFailure) {
                        watchedMasksRepository.setWatched(
                            id = email.id,
                            watched = false,
                            expectedGeneration = generation,
                        )
                    }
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

    fun enterSelectionMode(initialId: String? = null) = selectionBulkCoordinator.enterSelectionMode(initialId)

    fun toggleSelection(id: String) = selectionBulkCoordinator.toggleSelection(id)

    fun toggleSelectAllVisible() = selectionBulkCoordinator.toggleSelectAllVisible()

    fun exitSelectionMode() = selectionBulkCoordinator.exitSelectionMode()

    fun bulkEnableSelected() = selectionBulkCoordinator.bulkEnableSelected()

    fun bulkDisableSelected() = selectionBulkCoordinator.bulkDisableSelected()

    fun bulkDisableMasks(ids: Set<String>) = selectionBulkCoordinator.bulkDisableMasks(ids)

    fun bulkArchiveSelected() = selectionBulkCoordinator.bulkArchiveSelected()

    fun bulkArchiveMasks(ids: Set<String>) = selectionBulkCoordinator.bulkArchiveMasks(ids)

    fun restoreMasks(previousStates: Map<String, EmailState>) = selectionBulkCoordinator.restoreMasks(previousStates)

    /** The banner's dismiss: a failed mutation has no retry, so without this its error would stay until the next successful load. */
    fun dismissError() = clearMutationError()

    private fun clearMutationError() {
        _uiState.update { if (it.error == null) it else it.copy(error = null) }
    }

    fun loadMaskedEmails() = syncCoordinator.loadMaskedEmails()

    fun refreshMaskedEmails() = syncCoordinator.refreshMaskedEmails()

    fun refreshIfStale() {
        derivationPipeline.refreshHygieneIfDue()
        syncCoordinator.refreshIfStale()
    }

    fun refreshHygieneIfDue() = derivationPipeline.refreshHygieneIfDue()

    fun onSearchQueryChange(query: String) = derivationPipeline.onSearchQueryChange(query)

    fun onFilterChange(filter: EmailFilter) = derivationPipeline.onFilterChange(filter)

    fun onSortFieldChange(field: MaskSortField) = derivationPipeline.onSortFieldChange(field)

    fun onSortDirectionChange(direction: SortDirection) = derivationPipeline.onSortDirectionChange(direction)

    companion object {
        internal const val MAX_SEARCH_QUERY_LENGTH = 256
        internal const val STALE_AFTER_MS = 30_000L
        internal const val SEARCH_DEBOUNCE_MS = 150L
        internal const val MINUTE_MS = 60_000L
    }
}

data class MaskedEmailListUiState(
    val isLoading: Boolean = false,
    val emails: List<MaskedEmail> = emptyList(),
    val cachedAt: Instant? = null,
    val selectedFilter: EmailFilter = EmailFilter.ALL,
    val sort: MaskSort = MaskSort.DEFAULT,
    val error: UiError? = null,
    val isCreatingRandom: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val isSelectionMode: Boolean = false,
    val isBulkUpdating: Boolean = false,
    val pinnedIds: Set<String> = emptySet(),
    val watchedIds: Set<String> = emptySet(),
    val swipeStartToEnd: SwipeAction = SwipeAction.DEFAULT_START_TO_END,
    val swipeEndToStart: SwipeAction = SwipeAction.DEFAULT_END_TO_START,
    val appliedSearchQuery: String = "",
    val filteredEmails: List<MaskedEmail> = filterMasks(emails, appliedSearchQuery, selectedFilter, pinnedIds, watchedIds)
        .sortedWith(sort.comparator()),
    val sections: List<MaskListSection> = groupMasksForSort(
        emails = filteredEmails,
        sort = sort,
        nowSec = Instant.now().epochSecond,
        pinnedIds = pinnedIds,
        selectedFilter = selectedFilter,
    ),
    val filterCounts: Map<EmailFilter, Int> = EmailFilter.countsOf(emails, appliedSearchQuery, pinnedIds, watchedIds),
    val activeCount: Int = emails.count(EmailFilter.ENABLED::matches),
    val hygieneReport: MaskHygieneReport = MaskHygieneAnalyzer.analyze(emails, Instant.now()),
) {
    val hygieneSummary: MaskHygieneSummary
        get() = hygieneReport.summary

    val inlineError: UiError?
        get() = error?.takeIf { emails.isNotEmpty() }

    val selectedEmails: List<MaskedEmail> by lazy(LazyThreadSafetyMode.NONE) {
        if (selectedIds.isEmpty()) emptyList() else filteredEmails.filter { it.id in selectedIds }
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

sealed interface MaskedEmailListEvent {
    data class RandomCreated(val email: String, val id: String = "") : MaskedEmailListEvent
    data class RandomFailed(@StringRes val messageRes: Int) : MaskedEmailListEvent
    data class MaskArchived(val id: String, val previousState: EmailState) : MaskedEmailListEvent
    data class MasksBulkArchived(val previousStates: Map<String, EmailState>) : MaskedEmailListEvent
    data class MasksBulkStateUpdated(
        val targetState: EmailState,
        val previousStates: Map<String, EmailState>,
    ) : MaskedEmailListEvent
}
