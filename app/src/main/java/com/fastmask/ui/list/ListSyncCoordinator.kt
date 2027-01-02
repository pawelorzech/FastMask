package com.fastmask.ui.list

import com.fastmask.R
import com.fastmask.core.SingleFlight
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.hygiene.MaskHygieneReport
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Instant

internal data class VersionedEmails(
    val version: Long,
    val emails: List<MaskedEmail>,
    val accountGeneration: Long = 0L,
)

internal class ListSyncCoordinator(
    private val scope: CoroutineScope,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val defaultDispatcher: CoroutineDispatcher,
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val clockMillis: () -> Long,
    private val onRefreshMinuteEpoch: () -> Unit = {},
    private val awaitEmailsApplied: (suspend (Long) -> Unit)? = null,
    private val currentAccountGeneration: () -> Long = { 0L },
    private val onFreshFetch: suspend (List<MaskedEmail>, Long) -> Unit = { _, _ -> },
    private val onDestroyed: (Set<String>, Long?) -> Unit = { _, _ -> },
) {
    private val _emailsFlow = MutableStateFlow(
        VersionedEmails(
            version = 0L,
            emails = emptyList(),
            accountGeneration = currentAccountGeneration(),
        ),
    )
    val emailsFlow: StateFlow<VersionedEmails> = _emailsFlow.asStateFlow()

    private class PendingDelta(
        val change: MaskedEmailChange,
        var reconciled: Boolean = false,
    )

    private var activeGeneration: Long = currentAccountGeneration()
    private var lastFetchStartedAt: Long? = null
    private var fetchInFlight = false
    private val pendingDeltas = mutableListOf<PendingDelta>()
    private var cacheSeedJob: Job? = null
    private var hasFreshFetch = false
    private var initialFetchSettled = false
    private var seededCachedAt: Instant? = null

    fun onAccountGenerationChanged(generation: Long) {
        resetForGenerationIfNeeded(generation, isLoading = false)
    }

    fun reloadForGeneration(generation: Long) {
        if (currentAccountGeneration() != generation) return
        resetForGenerationIfNeeded(generation, isLoading = true)
        uiState.update { state ->
            if (state.accountGeneration != generation || state.isLoading) {
                state
            } else {
                state.copy(isLoading = true, error = null)
            }
        }
        fetchFlight.request(true)
    }

    private fun resetForGenerationIfNeeded(
        generation: Long,
        isLoading: Boolean = false,
    ): Boolean {
        if (generation == activeGeneration) return false
        activeGeneration = generation
        lastFetchStartedAt = null
        hasFreshFetch = false
        initialFetchSettled = false
        seededCachedAt = null
        cacheSeedJob?.cancel()
        cacheSeedJob = null
        pendingDeltas.clear()
        _emailsFlow.update { current ->
            if (current.accountGeneration != generation || current.emails.isNotEmpty()) {
                VersionedEmails(
                    version = current.version + 1L,
                    emails = emptyList(),
                    accountGeneration = generation,
                )
            } else {
                current
            }
        }
        uiState.update { state ->
            if (state.accountGeneration != generation || state.emails.isNotEmpty() || state.isLoading != isLoading) {
                state.resetForGeneration(generation, isLoading = isLoading)
            } else {
                state
            }
        }
        return true
    }

    private fun clearStaleGenerationUi(staleGeneration: Long, currentGeneration: Long) {
        _emailsFlow.update { current ->
            if (current.accountGeneration == staleGeneration &&
                (current.emails.isNotEmpty() || current.accountGeneration != currentGeneration)
            ) {
                VersionedEmails(
                    version = current.version + 1L,
                    emails = emptyList(),
                    accountGeneration = currentGeneration,
                )
            } else {
                current
            }
        }
        uiState.update { state ->
            if (state.accountGeneration == staleGeneration) {
                state.resetForGeneration(currentGeneration)
            } else {
                state
            }
        }
    }

    private val fetchFlight = SingleFlight<Boolean>(
        scope = scope,
        merge = { queued, new -> queued || new },
        start = { userInitiated ->
            val fetchGeneration = currentAccountGeneration()
            resetForGenerationIfNeeded(fetchGeneration)
            val hadData = uiState.value.accountGeneration == fetchGeneration && uiState.value.emails.isNotEmpty()
            if (userInitiated || !hadData) {
                uiState.update {
                    it.copy(
                        isLoading = true,
                        error = null,
                        accountGeneration = fetchGeneration,
                    )
                }
            }
            lastFetchStartedAt = clockMillis()
            fetchInFlight = true
            pendingDeltas.clear()
            suspend { fetchOnce(userInitiated, fetchGeneration) }
        },
    )

    fun start() {
        loadMaskedEmails()
        cacheSeedJob = scope.launch {
            seedFromCache()
        }
        scope.launch {
            maskedEmailRepository.changes.collect { change ->
                applyChange(change)
            }
        }
    }

    private suspend fun seedFromCache() {
        val seedGeneration = currentAccountGeneration()
        val cached = runSuspendCatching { maskedEmailRepository.cachedMaskedEmails() }.getOrNull() ?: return
        if (cached.masks.isEmpty() || hasFreshFetch || initialFetchSettled) return
        if (currentAccountGeneration() != seedGeneration) return

        var appliedCount = 0
        var reconciled = cached.masks
        var sorted = false
        while (!sorted || appliedCount < pendingDeltas.size) {
            val deltas = if (appliedCount < pendingDeltas.size) {
                pendingDeltas.subList(appliedCount, pendingDeltas.size).toList()
            } else {
                emptyList()
            }
            appliedCount += deltas.size
            reconciled = withContext(defaultDispatcher) {
                val withDeltas = if (deltas.isEmpty()) {
                    reconciled
                } else {
                    deltas.fold(reconciled) { list, delta -> list.applyDelta(delta.change) }
                }
                withDeltas.mostRecentFirst()
            }
            sorted = true
            if (hasFreshFetch || initialFetchSettled || currentAccountGeneration() != seedGeneration) return
        }
        if (reconciled.isEmpty()) return

        seededCachedAt = cached.cachedAt
        _emailsFlow.update { current ->
            if (reconciled != current.emails || current.accountGeneration != seedGeneration) {
                VersionedEmails(
                    version = current.version + 1L,
                    emails = reconciled,
                    accountGeneration = seedGeneration,
                )
            } else {
                current
            }
        }
        if (awaitEmailsApplied == null) {
            uiState.update {
                it.copy(
                    emails = _emailsFlow.value.emails,
                    accountGeneration = seedGeneration,
                )
            }
        }
    }

    fun loadMaskedEmails() {
        val generation = currentAccountGeneration()
        resetForGenerationIfNeeded(generation)
        // A pull-to-refresh that lands while a silent refresh is in flight is only queued, and
        // the queued run raises the flag later; without this the indicator snaps back at once.
        uiState.update {
            if (it.isLoading && it.accountGeneration == generation) {
                it
            } else {
                it.copy(isLoading = true, accountGeneration = generation)
            }
        }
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

    private fun isStaleChange(change: MaskedEmailChange): Boolean =
        change.accountGeneration != null && change.accountGeneration != currentAccountGeneration()

    private suspend fun applyChange(change: MaskedEmailChange) {
        when (change) {
            is MaskedEmailChange.Upserted -> {
                if (isStaleChange(change)) return
                val generation = change.accountGeneration ?: currentAccountGeneration()
                if (fetchInFlight) pendingDeltas.add(PendingDelta(change))
                _emailsFlow.update { current ->
                    val base = if (current.accountGeneration == generation) current.emails else emptyList()
                    VersionedEmails(
                        version = current.version + 1L,
                        emails = base.upsertMostRecentFirst(change.mask),
                        accountGeneration = generation,
                    )
                }
            }
            is MaskedEmailChange.BatchUpserted -> {
                if (change.masks.isEmpty()) return
                if (isStaleChange(change)) return
                val generation = change.accountGeneration ?: currentAccountGeneration()
                val pending = if (fetchInFlight) {
                    PendingDelta(change).also { pendingDeltas.add(it) }
                } else {
                    null
                }
                while (true) {
                    val snapshot = _emailsFlow.value
                    val base = if (snapshot.accountGeneration == generation) snapshot.emails else emptyList()
                    val updatedEmails = withContext(defaultDispatcher) {
                        base.applyBatchUpsert(change.masks)
                    }
                    if (pending?.reconciled == true) break
                    if (isStaleChange(change) || currentAccountGeneration() != generation) break
                    val updated = VersionedEmails(
                        version = snapshot.version + 1L,
                        emails = updatedEmails,
                        accountGeneration = generation,
                    )
                    if (_emailsFlow.compareAndSet(snapshot, updated)) break
                }
            }
            is MaskedEmailChange.Destroyed -> {
                if (isStaleChange(change)) return
                val generation = change.accountGeneration ?: currentAccountGeneration()
                if (fetchInFlight) pendingDeltas.add(PendingDelta(change))
                _emailsFlow.update { current ->
                    if (current.accountGeneration != generation) {
                        current
                    } else {
                        val updated = current.emails.applyDelta(change)
                        if (updated === current.emails) {
                            current
                        } else {
                            VersionedEmails(
                                version = current.version + 1L,
                                emails = updated,
                                accountGeneration = generation,
                            )
                        }
                    }
                }
                onDestroyed(setOf(change.id), change.accountGeneration)
            }
            is MaskedEmailChange.BatchDestroyed -> {
                if (change.ids.isEmpty()) return
                if (isStaleChange(change)) return
                val generation = change.accountGeneration ?: currentAccountGeneration()
                if (fetchInFlight) pendingDeltas.add(PendingDelta(change))
                _emailsFlow.update { current ->
                    if (current.accountGeneration != generation) {
                        current
                    } else {
                        val updated = current.emails.applyDelta(change)
                        if (updated === current.emails) {
                            current
                        } else {
                            VersionedEmails(
                                version = current.version + 1L,
                                emails = updated,
                                accountGeneration = generation,
                            )
                        }
                    }
                }
                onDestroyed(change.ids, change.accountGeneration)
            }
            is MaskedEmailChange.FullRefresh -> {
                if (isStaleChange(change)) return
                refreshMaskedEmails()
            }
        }
    }

    private suspend fun applyFetchedEmails(
        rawEmails: List<MaskedEmail>,
        cachedAt: Instant?,
        userInitiated: Boolean,
        error: UiError? = null,
        fetchGeneration: Long = currentAccountGeneration(),
    ) {
        if (currentAccountGeneration() != fetchGeneration) return
        val reconciledDeltas = mutableListOf<PendingDelta>()
        val initialDeltas = if (pendingDeltas.isEmpty()) {
            emptyList()
        } else {
            pendingDeltas.toList().also {
                reconciledDeltas.addAll(it)
                pendingDeltas.clear()
            }
        }
        var reconciled = withContext(defaultDispatcher) {
            val withDeltas = if (initialDeltas.isEmpty()) {
                rawEmails
            } else {
                initialDeltas.fold(rawEmails) { list, delta -> list.applyDelta(delta.change) }
            }
            withDeltas.mostRecentFirst()
        }
        if (currentAccountGeneration() != fetchGeneration) return
        while (pendingDeltas.isNotEmpty()) {
            val extraDeltas = pendingDeltas.toList()
            reconciledDeltas.addAll(extraDeltas)
            pendingDeltas.clear()
            reconciled = withContext(defaultDispatcher) {
                extraDeltas.fold(reconciled) { list, delta -> list.applyDelta(delta.change) }.mostRecentFirst()
            }
            if (currentAccountGeneration() != fetchGeneration) return
        }
        if (cachedAt == null) {
            onFreshFetch(reconciled, fetchGeneration)
            if (currentAccountGeneration() != fetchGeneration) return
            while (pendingDeltas.isNotEmpty()) {
                val extraDeltas = pendingDeltas.toList()
                reconciledDeltas.addAll(extraDeltas)
                pendingDeltas.clear()
                reconciled = withContext(defaultDispatcher) {
                    extraDeltas.fold(reconciled) { list, delta -> list.applyDelta(delta.change) }.mostRecentFirst()
                }
                if (currentAccountGeneration() != fetchGeneration) return
            }
        }
        fetchInFlight = false
        if (cachedAt == null) hasFreshFetch = true
        seededCachedAt = null
        cacheSeedJob?.cancel()
        cacheSeedJob = null
        onRefreshMinuteEpoch()
        reconciledDeltas.forEach { it.reconciled = true }
        val targetVersion = _emailsFlow.updateAndGet { current ->
            if (reconciled != current.emails || current.accountGeneration != fetchGeneration) {
                VersionedEmails(
                    version = current.version + 1L,
                    emails = reconciled,
                    accountGeneration = fetchGeneration,
                )
            } else {
                current
            }
        }.version
        val awaiter = awaitEmailsApplied
        if (awaiter != null) {
            awaiter(targetVersion)
            if (currentAccountGeneration() != fetchGeneration) return
        } else {
            uiState.update {
                it.copy(
                    emails = _emailsFlow.value.emails,
                    accountGeneration = fetchGeneration,
                )
            }
        }
        uiState.update {
            it.copy(
                isLoading = false,
                cachedAt = cachedAt,
                accountGeneration = fetchGeneration,
                error = when {
                    error != null -> error
                    cachedAt != null || userInitiated || it.error?.action != UiErrorAction.NONE -> null
                    else -> it.error
                },
            )
        }
    }

    private suspend fun fetchOnce(userInitiated: Boolean, fetchGeneration: Long) {
        try {
            maskedEmailRepository.getMaskedEmails().fold(
                onSuccess = { emails ->
                    if (currentAccountGeneration() != fetchGeneration) return@fold
                    applyFetchedEmails(
                        emails,
                        cachedAt = null,
                        userInitiated = userInitiated,
                        fetchGeneration = fetchGeneration,
                    )
                },
                onFailure = { error ->
                    if (currentAccountGeneration() != fetchGeneration || error is StaleAccountException) {
                        return@fold
                    }
                    lastFetchStartedAt = null
                    val preSeededAt = seededCachedAt.also { seededCachedAt = null }
                    // The most common reason to open the app is reading back an address
                    // already created, which must not require a connection.
                    val cached = if (preSeededAt == null && _emailsFlow.value.emails.isEmpty() && uiState.value.emails.isEmpty()) {
                        maskedEmailRepository.cachedMaskedEmails()
                    } else {
                        null
                    }
                    if (currentAccountGeneration() != fetchGeneration) return@fold
                    val reconciledCached = cached?.let {
                        pendingDeltas.fold(it.masks) { list, delta -> list.applyDelta(delta.change) }
                    }
                    val current = uiState.value
                    when {
                        // Already showing the offline snapshot and the refresh failed for lack of a
                        // connection: the "Offline" banner says exactly that. A second error banner
                        // on top of it would only repeat it.
                        current.cachedAt != null && error is IOException -> {
                            uiState.update {
                                it.copy(
                                    isLoading = false,
                                    accountGeneration = fetchGeneration,
                                )
                            }
                        }
                        preSeededAt != null &&
                            _emailsFlow.value.accountGeneration == fetchGeneration &&
                            _emailsFlow.value.emails.isNotEmpty() -> {
                            val awaiter = awaitEmailsApplied
                            if (awaiter != null) {
                                awaiter(_emailsFlow.value.version)
                                if (currentAccountGeneration() != fetchGeneration) return@fold
                            } else {
                                uiState.update {
                                    it.copy(
                                        emails = _emailsFlow.value.emails,
                                        accountGeneration = fetchGeneration,
                                    )
                                }
                            }
                            val fallbackError = if (error is IOException) {
                                null
                            } else {
                                UiErrors.of(error, R.string.error_load_emails, retryable = true)
                            }
                            uiState.update {
                                it.copy(
                                    isLoading = false,
                                    cachedAt = preSeededAt,
                                    accountGeneration = fetchGeneration,
                                    error = fallbackError,
                                )
                            }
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
                                fetchGeneration = fetchGeneration,
                            )
                        }
                        userInitiated || current.emails.isEmpty() -> {
                            uiState.update {
                                it.copy(
                                    isLoading = false,
                                    accountGeneration = fetchGeneration,
                                    error = UiErrors.of(error, R.string.error_load_emails, retryable = true),
                                )
                            }
                        }
                        else -> {
                            uiState.update {
                                it.copy(
                                    isLoading = false,
                                    accountGeneration = fetchGeneration,
                                )
                            }
                        }
                    }
                },
            )
        } finally {
            fetchInFlight = false
            val currentGeneration = currentAccountGeneration()
            if (currentGeneration == fetchGeneration) {
                initialFetchSettled = true
                cacheSeedJob?.cancel()
                cacheSeedJob = null
            } else {
                clearStaleGenerationUi(
                    staleGeneration = fetchGeneration,
                    currentGeneration = currentGeneration,
                )
            }
            pendingDeltas.clear()
        }
    }
}

internal fun MaskedEmailListUiState.resetForGeneration(
    generation: Long,
    isLoading: Boolean = false,
): MaskedEmailListUiState = copy(
    isLoading = isLoading,
    emails = emptyList(),
    cachedAt = null,
    error = null,
    isCreatingRandom = false,
    selectedIds = emptySet(),
    isSelectionMode = false,
    isBulkUpdating = false,
    pinnedIds = emptySet(),
    watchedIds = emptySet(),
    appliedSearchQuery = "",
    recentSearches = emptyList(),
    filteredEmails = emptyList(),
    sections = emptyList(),
    filterCounts = ListDerivationPipeline.EMPTY_FILTER_COUNTS,
    activeCount = 0,
    pinnedCount = 0,
    watchedCount = 0,
    hygieneReport = MaskHygieneReport.EMPTY,
    isHygieneReportLoading = false,
    hygieneSummary = MaskHygieneSummary.EMPTY,
    hygieneSheetVisible = false,
    selectedHygieneBucket = null,
    accountGeneration = generation,
)

internal fun List<MaskedEmail>.applyDelta(change: MaskedEmailChange): List<MaskedEmail> = when (change) {
    is MaskedEmailChange.Upserted -> {
        val index = indexOfFirst { it.id == change.mask.id }
        if (index >= 0) {
            toMutableList().apply { set(index, change.mask) }
        } else {
            listOf(change.mask) + this
        }
    }
    is MaskedEmailChange.BatchUpserted -> {
        if (change.masks.isEmpty()) {
            this
        } else {
            val byId = LinkedHashMap<String, MaskedEmail>(change.masks.size)
            for (mask in change.masks) {
                byId[mask.id] = mask
            }
            val replaced = HashSet<String>(byId.size)
            val updated = ArrayList<MaskedEmail>(size + byId.size)
            for (existing in this) {
                val replacement = byId[existing.id]
                if (replacement != null) {
                    replaced.add(existing.id)
                    updated.add(replacement)
                } else {
                    updated.add(existing)
                }
            }
            if (replaced.size == byId.size) {
                updated
            } else {
                val inserted = ArrayList<MaskedEmail>(byId.size - replaced.size)
                for ((id, mask) in byId) {
                    if (id !in replaced) inserted.add(mask)
                }
                inserted + updated
            }
        }
    }
    is MaskedEmailChange.Destroyed -> {
        val updated = filterNot { it.id == change.id }
        if (updated.size == size) this else updated
    }
    is MaskedEmailChange.BatchDestroyed -> {
        if (change.ids.isEmpty()) {
            this
        } else {
            val updated = filterNot { it.id in change.ids }
            if (updated.size == size) this else updated
        }
    }
    is MaskedEmailChange.FullRefresh -> this
}

internal fun List<MaskedEmail>.applyBatchUpsert(masks: List<MaskedEmail>): List<MaskedEmail> {
    if (masks.isEmpty()) return this
    val byId = LinkedHashMap<String, MaskedEmail>(masks.size)
    for (mask in masks) {
        byId[mask.id] = mask
    }
    var needsResort = false
    val matchedIds = HashSet<String>(byId.size)
    val updated = ArrayList<MaskedEmail>(size + byId.size)
    for (existing in this) {
        val replacement = byId[existing.id]
        if (replacement != null) {
            matchedIds.add(existing.id)
            if (replacement.lastActivityAt != existing.lastActivityAt) {
                needsResort = true
            }
            updated.add(replacement)
        } else {
            updated.add(existing)
        }
    }
    if (matchedIds.size < byId.size) {
        needsResort = true
        for ((id, mask) in byId) {
            if (id !in matchedIds) {
                updated.add(mask)
            }
        }
    }
    return if (needsResort) updated.mostRecentFirst() else updated
}

internal fun List<MaskedEmail>.upsertMostRecentFirst(mask: MaskedEmail): List<MaskedEmail> {
    val existingIndex = indexOfFirst { it.id == mask.id }
    if (existingIndex >= 0 && this[existingIndex].lastActivityAt == mask.lastActivityAt) {
        return toMutableList().apply { set(existingIndex, mask) }
    }
    val result = ArrayList<MaskedEmail>(if (existingIndex >= 0) size else size + 1)
    var inserted = false
    for (i in indices) {
        if (i == existingIndex) continue
        val current = this[i]
        if (!inserted && compareValues(mask.lastActivityAt, current.lastActivityAt) >= 0) {
            result.add(mask)
            inserted = true
        }
        result.add(current)
    }
    if (!inserted) {
        result.add(mask)
    }
    return result
}

internal fun List<MaskedEmail>.mostRecentFirst(): List<MaskedEmail> =
    sortedByDescending { mask -> mask.lastActivityAt }
