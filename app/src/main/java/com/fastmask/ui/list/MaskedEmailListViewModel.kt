package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.core.SingleFlight
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import dagger.hilt.android.lifecycle.HiltViewModel
import com.fastmask.core.QuietWriteFailure
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

@HiltViewModel
class MaskedEmailListViewModel @Inject constructor(
    private val maskedEmailRepository: MaskedEmailRepository,
    private val sessionRepository: SessionRepository,
    private val savedStateHandle: SavedStateHandle,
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

    private val _uiState = MutableStateFlow(
        MaskedEmailListUiState(
            searchQuery = savedStateHandle.get<String>(KEY_SEARCH_QUERY)
                ?.take(MAX_SEARCH_QUERY_LENGTH)
                .orEmpty(),
            selectedFilter = savedStateHandle.get<String>(KEY_SELECTED_FILTER)
                ?.let { name -> runCatching { EmailFilter.valueOf(name) }.getOrNull() }
                ?: EmailFilter.ALL,
        ),
    )
    val uiState: StateFlow<MaskedEmailListUiState> = _uiState.asStateFlow()

    internal var clockMillis: () -> Long = System::currentTimeMillis

    private var lastFetchStartedAt: Long? = null

    private val fetchFlight = SingleFlight<Boolean>(
        scope = viewModelScope,
        merge = { queued, new -> queued || new },
        start = { userInitiated ->
            val hadData = _uiState.value.emails.isNotEmpty()
            if (userInitiated || !hadData) {
                _uiState.update { it.copy(isLoading = true, error = null) }
            }
            lastFetchStartedAt = clockMillis()
            suspend { fetchOnce(userInitiated) }
        },
    )

    init {
        loadMaskedEmails()
        viewModelScope.launch { maskedEmailRepository.changes.collect { refreshMaskedEmails() } }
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

    private suspend fun fetchOnce(userInitiated: Boolean) {
        maskedEmailRepository.getMaskedEmails().fold(
            onSuccess = { emails ->
                val sorted = emails.mostRecentFirst()
                val validIds = sorted.mapTo(HashSet(sorted.size)) { it.id }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        emails = sorted,
                        cachedAt = null,
                        error = if (userInitiated || it.error?.action != UiErrorAction.NONE) null else it.error,
                        selectedIds = it.selectedIds.filterTo(LinkedHashSet()) { id -> id in validIds },
                    )
                }
            },
            onFailure = { error ->
                lastFetchStartedAt = null
                // The most common reason to open the app is reading back an address
                // already created, which must not require a connection.
                val cached = if (_uiState.value.emails.isEmpty()) {
                    maskedEmailRepository.cachedMaskedEmails()
                } else {
                    null
                }
                _uiState.update {
                    when {
                        // Already showing the offline snapshot and the refresh failed for lack of a
                        // connection: the "Offline" banner says exactly that. A second error banner
                        // on top of it would only repeat it.
                        it.cachedAt != null && error is IOException -> it.copy(isLoading = false)
                        cached != null && cached.masks.isNotEmpty() -> {
                            val sortedCached = cached.masks.mostRecentFirst()
                            val validCachedIds = sortedCached.mapTo(HashSet(sortedCached.size)) { mask -> mask.id }
                            it.copy(
                                isLoading = false,
                                emails = sortedCached,
                                // Shown, never hidden: presenting stale masks as current
                                // would be a quiet lie about which addresses still exist.
                                cachedAt = cached.cachedAt,
                                error = null,
                                selectedIds = it.selectedIds.filterTo(LinkedHashSet()) { id -> id in validCachedIds },
                            )
                        }
                        userInitiated || it.emails.isEmpty() -> it.copy(
                            isLoading = false,
                            error = UiErrors.of(error, R.string.error_load_emails, retryable = true),
                        )
                        else -> it.copy(isLoading = false)
                    }
                }
            },
        )
    }

    fun onSearchQueryChange(query: String) {
        // A hardware keyboard / IME paste bypasses any custom paste action, and
        // comparing an unbounded document on every keystroke makes typing lag.
        val boundedQuery = query.take(MAX_SEARCH_QUERY_LENGTH)
        savedStateHandle[KEY_SEARCH_QUERY] = boundedQuery
        _uiState.update { it.copy(searchQuery = boundedQuery) }
    }

    fun onFilterChange(filter: EmailFilter) {
        savedStateHandle[KEY_SELECTED_FILTER] = filter.name
        _uiState.update { it.copy(selectedFilter = filter) }
    }

    companion object {
        internal const val MAX_SEARCH_QUERY_LENGTH = 256
        internal const val STALE_AFTER_MS = 30_000L
        private const val KEY_SEARCH_QUERY = "search_query"
        private const val KEY_SELECTED_FILTER = "selected_filter"
    }
}

data class MaskedEmailListUiState(
    val isLoading: Boolean = false,
    val emails: List<MaskedEmail> = emptyList(),
    val searchQuery: String = "",
    val cachedAt: java.time.Instant? = null,
    val selectedFilter: EmailFilter = EmailFilter.ALL,
    val error: UiError? = null,
    val isCreatingRandom: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val isSelectionMode: Boolean = false,
    val isBulkUpdating: Boolean = false,
) {
    val inlineError: UiError?
        get() = error?.takeIf { emails.isNotEmpty() }

    val filteredEmails: List<MaskedEmail> by lazy(LazyThreadSafetyMode.NONE) {
        filterMasks(emails, searchQuery, selectedFilter)
    }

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

private fun List<MaskedEmail>.mostRecentFirst(): List<MaskedEmail> =
    sortedByDescending { mask -> mask.lastActivityAt }

sealed interface MaskedEmailListEvent {
    data class RandomCreated(val email: String, val id: String = "") : MaskedEmailListEvent
    data class RandomFailed(@StringRes val messageRes: Int) : MaskedEmailListEvent
    data class MaskArchived(val id: String, val previousState: EmailState) : MaskedEmailListEvent
    data class MasksBulkArchived(val previousStates: Map<String, EmailState>) : MaskedEmailListEvent
}

