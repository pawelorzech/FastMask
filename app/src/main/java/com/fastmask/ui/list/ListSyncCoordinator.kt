package com.fastmask.ui.list

import com.fastmask.R
import com.fastmask.core.SingleFlight
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

internal class ListSyncCoordinator(
    private val scope: CoroutineScope,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val defaultDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val clockMillis: () -> Long,
    private val onRefreshMinuteEpoch: () -> Unit = {},
    private val onMaskDestroyed: (String) -> Unit = {},
    private val onLiveEmailsSynced: suspend (Set<String>) -> Unit = {},
    private val awaitEmailsApplied: suspend (List<MaskedEmail>) -> Unit = { emails ->
        uiState.update { it.copy(emails = emails) }
    },
) {
    private val _emailsFlow = MutableStateFlow<List<MaskedEmail>>(emptyList())
    val emailsFlow: StateFlow<List<MaskedEmail>> = _emailsFlow.asStateFlow()

    private var lastFetchStartedAt: Long? = null
    private var fetchInFlight = false
    private val pendingDeltas = mutableListOf<MaskedEmailChange>()

    private val fetchFlight = SingleFlight<Boolean>(
        scope = scope,
        merge = { queued, new -> queued || new },
        start = { userInitiated ->
            val hadData = uiState.value.emails.isNotEmpty()
            if (userInitiated || !hadData) {
                uiState.update { it.copy(isLoading = true, error = null) }
            }
            lastFetchStartedAt = clockMillis()
            fetchInFlight = true
            pendingDeltas.clear()
            suspend { fetchOnce(userInitiated) }
        },
    )

    fun start() {
        loadMaskedEmails()
        scope.launch {
            maskedEmailRepository.changes.collect { change ->
                applyChange(change)
            }
        }
    }

    fun loadMaskedEmails() {
        // A pull-to-refresh that lands while a silent refresh is in flight is only queued, and
        // the queued run raises the flag later; without this the indicator snaps back at once.
        uiState.update { if (it.isLoading) it else it.copy(isLoading = true) }
        fetchFlight.request(true)
    }

    // Silent: a failed background refresh must not replace good data with an
    // error banner; slightly stale masks are better.
    fun refreshMaskedEmails() = fetchFlight.request(false)

    fun refreshIfStale() {
        val last = lastFetchStartedAt
        if (last == null || clockMillis() - last > MaskedEmailListViewModel.STALE_AFTER_MS) {
            refreshMaskedEmails()
        }
    }

    private fun applyChange(change: MaskedEmailChange) {
        when (change) {
            is MaskedEmailChange.Upserted -> {
                if (fetchInFlight) pendingDeltas.add(change)
                _emailsFlow.update { emails ->
                    emails.applyDelta(change).mostRecentFirst()
                }
            }
            is MaskedEmailChange.Destroyed -> {
                if (fetchInFlight) pendingDeltas.add(change)
                _emailsFlow.update { emails ->
                    emails.applyDelta(change)
                }
                onMaskDestroyed(change.id)
            }
            MaskedEmailChange.FullRefresh -> refreshMaskedEmails()
        }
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
            onLiveEmailsSynced(validIds)
        }
        onRefreshMinuteEpoch()
        if (reconciled != _emailsFlow.value) {
            _emailsFlow.value = reconciled
            awaitEmailsApplied(_emailsFlow.value)
        }
        uiState.update {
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
                    val cached = if (_emailsFlow.value.isEmpty() && uiState.value.emails.isEmpty()) {
                        maskedEmailRepository.cachedMaskedEmails()
                    } else {
                        null
                    }
                    val reconciledCached = cached?.let {
                        pendingDeltas.fold(it.masks) { list, delta -> list.applyDelta(delta) }
                    }
                    val current = uiState.value
                    when {
                        // Already showing the offline snapshot and the refresh failed for lack of a
                        // connection: the "Offline" banner says exactly that. A second error banner
                        // on top of it would only repeat it.
                        current.cachedAt != null && error is IOException -> {
                            uiState.update { it.copy(isLoading = false) }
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
                            uiState.update {
                                it.copy(
                                    isLoading = false,
                                    error = UiErrors.of(error, R.string.error_load_emails, retryable = true),
                                )
                            }
                        }
                        else -> {
                            uiState.update { it.copy(isLoading = false) }
                        }
                    }
                },
            )
        } finally {
            fetchInFlight = false
            pendingDeltas.clear()
        }
    }
}

internal fun List<MaskedEmail>.applyDelta(change: MaskedEmailChange): List<MaskedEmail> = when (change) {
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

internal fun List<MaskedEmail>.mostRecentFirst(): List<MaskedEmail> =
    sortedByDescending { mask -> mask.lastActivityAt }
