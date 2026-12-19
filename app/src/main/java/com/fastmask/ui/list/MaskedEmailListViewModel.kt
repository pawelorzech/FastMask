package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.core.SingleFlight
import com.fastmask.ui.common.UiError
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
        loadMaskedEmails()
        viewModelScope.launch {
            maskedEmailRepository.changes.collect { change ->
                applyChange(change)
            }
        }
    }

    private fun applyChange(change: MaskedEmailChange) {
        when (change) {
            is MaskedEmailChange.Upserted -> {
                if (fetchInFlight) pendingDeltas.add(change)
                _uiState.update { state ->
                    state.copy(emails = state.emails.applyDelta(change).mostRecentFirst())
                }
            }
            is MaskedEmailChange.Destroyed -> {
                if (fetchInFlight) pendingDeltas.add(change)
                _uiState.update { state ->
                    val updated = state.emails.applyDelta(change)
                    if (updated === state.emails) state else state.copy(emails = updated)
                }
            }
            MaskedEmailChange.FullRefresh -> refreshMaskedEmails()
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

    private suspend fun fetchOnce(userInitiated: Boolean) {
        try {
            maskedEmailRepository.getMaskedEmails().fold(
                onSuccess = { emails ->
                    val reconciled = pendingDeltas.fold(emails) { list, delta -> list.applyDelta(delta) }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            emails = reconciled.mostRecentFirst(),
                            cachedAt = null,
                            error = null,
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
                    val reconciledCached = cached?.let {
                        pendingDeltas.fold(it.masks) { list, delta -> list.applyDelta(delta) }
                    }
                    _uiState.update {
                        when {
                            // Already showing the offline snapshot and the refresh failed for lack of a
                            // connection: the "Offline" banner says exactly that. A second error banner
                            // on top of it would only repeat it.
                            it.cachedAt != null && error is IOException -> it.copy(isLoading = false)
                            cached != null && reconciledCached != null && reconciledCached.isNotEmpty() -> it.copy(
                                isLoading = false,
                                emails = reconciledCached.mostRecentFirst(),
                                // Shown, never hidden: presenting stale masks as current
                                // would be a quiet lie about which addresses still exist.
                                cachedAt = cached.cachedAt,
                                error = null,
                            )
                            userInitiated || it.emails.isEmpty() -> it.copy(
                                isLoading = false,
                                error = UiErrors.of(error, R.string.error_load_emails, retryable = true),
                            )
                            else -> it.copy(isLoading = false)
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
) {
    val inlineError: UiError?
        get() = error?.takeIf { emails.isNotEmpty() }

    val filteredEmails: List<MaskedEmail> by lazy(LazyThreadSafetyMode.NONE) {
        filterMasks(emails, searchQuery, selectedFilter)
    }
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
}

