package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fastmask.R
import com.fastmask.core.DefaultDispatcher
import com.fastmask.core.QuietWriteFailure
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.hygiene.MaskHygieneReport
import com.fastmask.domain.hygiene.MaskHygieneSummary
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskSortSetting
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.NoOpRecentSearchesRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.RecentSearchesRepository
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.quickmask.QuickMaskProcessSession
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrors
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    private val recentSearchesRepository: RecentSearchesRepository = NoOpRecentSearchesRepository,
) : ViewModel() {

    private data class AccountStampedListEvent(
        val event: MaskedEmailListEvent,
        val generation: Long,
    )

    private val _events = Channel<AccountStampedListEvent>(Channel.BUFFERED)
    val events: Flow<MaskedEmailListEvent> = _events.receiveAsFlow()
        .filter { it.generation == sessionRepository.accountGeneration }
        .map { it.event }

    private suspend fun sendEvent(event: MaskedEmailListEvent, generation: Long) {
        if (sessionRepository.accountGeneration == generation) {
            _events.send(AccountStampedListEvent(event, generation))
        }
    }

    val session: StateFlow<Session> = sessionRepository.session

    val accountGeneration: StateFlow<Long> = sessionRepository.accountGenerationFlow

    val tutorialCompleted: StateFlow<Boolean> = sessionRepository.tutorialCompleted

    val accountOnboarding: StateFlow<AccountOnboardingState> = sessionRepository.accountOnboarding

    internal fun currentAccountGeneration(): Long = sessionRepository.accountGeneration

    internal fun currentAccountOwner(): String? = sessionRepository.accountOwner

    internal fun isDemoSession(): Boolean = sessionRepository.session.value == Session.DEMO

    internal fun matchesCurrentAccountBinding(
        expectedSession: Session,
        expectedGeneration: Long,
        expectedOwner: String?,
    ): Boolean = sessionRepository.session.value == expectedSession &&
        sessionRepository.accountGeneration == expectedGeneration &&
        sessionRepository.accountOwner == expectedOwner

    internal suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean = sessionRepository.runIfCurrentAccount(expectedGeneration, action)

    internal suspend fun runIfNotAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean = sessionRepository.runIfNotAccount(expectedGeneration) {
        action()
    } != null

    internal var clockMillis: () -> Long = System::currentTimeMillis

    internal var processNonceProvider: () -> String = { QuickMaskProcessSession.nonce }

    private val initialAccountGeneration: Long = sessionRepository.accountGeneration
    private var lastObservedGeneration: Long = initialAccountGeneration
    private var pendingGenerationReloadJob: Job? = null

    private val _uiState = MutableStateFlow(
        ListDerivationPipeline.initialUiState(
            savedStateHandle = savedStateHandle,
            accountGeneration = initialAccountGeneration,
        ),
    )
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
        currentAccountGeneration = { sessionRepository.accountGeneration },
        onFreshFetch = { emails, fetchGeneration ->
            if (sessionRepository.accountGeneration != fetchGeneration) return@ListSyncCoordinator
            val validIds = emails.mapTo(HashSet(emails.size)) { it.id }
            val nonArchivedIds = emails.filter { it.state != EmailState.DELETED }
                .mapTo(HashSet(emails.size)) { it.id }
            runSuspendCatching {
                pinnedMasksRepository.prune(
                    validIds = validIds,
                    expectedGeneration = fetchGeneration,
                )
            }
            if (sessionRepository.accountGeneration != fetchGeneration) return@ListSyncCoordinator
            runSuspendCatching {
                watchedMasksRepository.prune(
                    validIds = nonArchivedIds,
                    expectedGeneration = fetchGeneration,
                )
            }
        },
        onDestroyed = { ids, eventGeneration ->
            if (ids.isEmpty()) return@ListSyncCoordinator
            val generation = eventGeneration ?: sessionRepository.accountGeneration
            if (sessionRepository.accountGeneration != generation) return@ListSyncCoordinator
            viewModelScope.launch(QuietWriteFailure) {
                if (sessionRepository.accountGeneration != generation) return@launch
                pinnedMasksRepository.setPinned(
                    ids = ids,
                    pinned = false,
                    expectedGeneration = generation,
                )
                watchedMasksRepository.unwatchAll(
                    ids = ids,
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
        currentAccountGeneration = { sessionRepository.accountGeneration },
        onSelectionPruned = { count, generation -> sendEvent(MaskedEmailListEvent.SelectionPruned(count), generation) },
    )

    private val pendingMutations = PendingMutationLock(_uiState) { sessionRepository.accountGeneration }

    val searchQuery: StateFlow<String> = derivationPipeline.searchQueryFlow

    val nowSec: StateFlow<Long> = derivationPipeline.minuteEpochFlow

    private val selectionBulkCoordinator = ListSelectionBulkCoordinator(
        scope = viewModelScope,
        maskedEmailRepository = maskedEmailRepository,
        pinnedMasksRepository = pinnedMasksRepository,
        watchedMasksRepository = watchedMasksRepository,
        uiState = _uiState,
        pendingMutations = pendingMutations,
        currentAccountGeneration = { sessionRepository.accountGeneration },
        emitEvent = ::sendEvent,
        clearMutationError = ::clearMutationError,
        onHandoffRestore = { id, restore, expectedGeneration ->
            runRestoreMutation(id, restore, expectedGeneration)
        },
    )

    init {
        derivationPipeline.start()
        syncCoordinator.start()
        observeAccountGeneration()
        observeSwipeActions()
        observeRecentSearches()
    }

    private fun observeRecentSearches() {
        viewModelScope.launch {
            recentSearchesRepository.recentSearches.collect { queries ->
                _uiState.update { state ->
                    if (state.recentSearches == queries) state else state.copy(recentSearches = queries)
                }
            }
        }
    }

    private fun observeAccountGeneration() {
        viewModelScope.launch {
            sessionRepository.accountGenerationFlow.collect { generation ->
                syncAccountGenerationIfNeeded(generation)
            }
        }
    }

    internal fun syncAccountGenerationIfNeeded(
        generation: Long = sessionRepository.accountGeneration,
    ) {
        if (generation == lastObservedGeneration || generation != sessionRepository.accountGeneration) return
        lastObservedGeneration = generation
        derivationPipeline.clearSearchQuery()
        derivationPipeline.setHygieneSheetVisible(false)
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SHEET_VISIBLE] = false
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME] = false
        savedStateHandle.remove<String>(ListDerivationPipeline.KEY_HYGIENE_SELECTED_BUCKET)
        pendingMutations.invalidateStaleGenerations(generation)
        selectionBulkCoordinator.resetForAccountSwitch()
        syncCoordinator.onAccountGenerationChanged(generation = generation)
        pendingGenerationReloadJob?.cancel()
        pendingGenerationReloadJob = viewModelScope.launch {
            val snapshot = sessionRepository.currentSnapshot()
            if (snapshot.accountGeneration != generation ||
                sessionRepository.accountGeneration != generation ||
                snapshot.session == Session.SIGNED_OUT
            ) {
                return@launch
            }
            syncCoordinator.reloadForGeneration(generation)
        }
    }

    private fun observeSwipeActions() {
        viewModelScope.launch {
            swipeActionSetting.rowTapAction.collect { action ->
                _uiState.update { if (it.rowTapAction == action) it else it.copy(rowTapAction = action) }
            }
        }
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
        val entrySession = sessionRepository.session.value
        val entryGeneration = sessionRepository.accountGeneration
        val entryOwner = sessionRepository.accountOwner
        val entryProcessNonce = processNonceProvider()
        if (entrySession == Session.SIGNED_OUT) return

        _uiState.update { it.copy(isCreatingRandom = true) }
        viewModelScope.launch {
            var originSession = entrySession
            var originGeneration = entryGeneration
            var originOwner = entryOwner
            var originProcessNonce = entryProcessNonce
            // finally: whatever ends this coroutine (an exception included) must release
            // the flag, or the FAB spins forever and every later tap is ignored.
            val result = try {
                val snapshot = sessionRepository.currentSnapshot()
                originSession = snapshot.session
                originGeneration = snapshot.accountGeneration
                originOwner = sessionRepository.accountOwner
                originProcessNonce = processNonceProvider()
                if (originSession == Session.SIGNED_OUT ||
                    originSession != entrySession ||
                    originGeneration != entryGeneration ||
                    originOwner != entryOwner ||
                    originProcessNonce != entryProcessNonce ||
                    sessionRepository.accountGeneration != originGeneration ||
                    sessionRepository.session.value != originSession ||
                    sessionRepository.accountOwner != originOwner
                ) {
                    return@launch
                }
                maskedEmailRepository.createMaskedEmail(
                    params = CreateMaskedEmailParams(),
                    expectedGeneration = originGeneration,
                )
            } finally {
                _uiState.update { state ->
                    if (state.accountGeneration == entryGeneration &&
                        sessionRepository.accountGeneration == entryGeneration
                    ) {
                        state.copy(isCreatingRandom = false)
                    } else {
                        state
                    }
                }
            }
            result.fold(
                onSuccess = { created ->
                    if (sessionRepository.accountGeneration != originGeneration ||
                        sessionRepository.session.value != originSession ||
                        sessionRepository.accountOwner != originOwner ||
                        processNonceProvider() != originProcessNonce
                    ) {
                        return@fold
                    }
                    sendEvent(
                        MaskedEmailListEvent.RandomCreated(
                            id = created.id,
                            email = created.email,
                            session = originSession,
                            accountGeneration = originGeneration,
                            accountOwner = originOwner,
                            processNonce = originProcessNonce,
                        ),
                        originGeneration,
                    )
                },
                onFailure = { error ->
                    if (error is StaleAccountException) return@fold
                    if (sessionRepository.accountGeneration != originGeneration ||
                        sessionRepository.session.value != originSession ||
                        sessionRepository.accountOwner != originOwner ||
                        processNonceProvider() != originProcessNonce
                    ) {
                        return@fold
                    }
                    sendEvent(
                        MaskedEmailListEvent.RandomFailed(
                            UiErrors.messageRes(error, R.string.error_create_mask),
                        ),
                        originGeneration,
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

    fun markQuickAccessPromptShown() {
        val generation = sessionRepository.accountGeneration
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch(QuietWriteFailure) {
            sessionRepository.markQuickAccessPromptShown(expectedGeneration = generation)
        }
    }

    fun recordQuickAccessPromptForegroundImpression() {
        val generation = sessionRepository.accountGeneration
        if (sessionRepository.session.value != Session.ACCOUNT) return
        viewModelScope.launch(QuietWriteFailure) {
            sessionRepository.recordQuickAccessPromptForegroundImpression(expectedGeneration = generation)
        }
    }

    fun dismissHygieneBanner(
        flaggedCount: Int,
        expectedGeneration: Long = sessionRepository.accountGeneration,
    ) {
        if (flaggedCount <= 0) return
        if (sessionRepository.session.value == Session.SIGNED_OUT) return
        if (sessionRepository.accountGeneration != expectedGeneration) return
        if (_uiState.value.accountGeneration != expectedGeneration) return
        if (_uiState.value.isSelectionMode) return
        if (searchQuery.value.isNotBlank() || _uiState.value.appliedSearchQuery.isNotBlank()) return
        val effectiveFlaggedCount = minOf(
            flaggedCount,
            _uiState.value.hygieneSummary.totalFlaggedCount,
        )
        if (effectiveFlaggedCount <= 0) return
        val dismissedAtMillis = clockMillis()
        viewModelScope.launch(QuietWriteFailure) {
            sessionRepository.dismissHygieneBanner(
                flaggedCount = effectiveFlaggedCount,
                dismissedAtMillis = dismissedAtMillis,
                expectedGeneration = expectedGeneration,
            )
        }
    }

    /** Undo promises the previous state: a DISABLED mask must not come back accepting mail. */
    fun restoreMask(
        id: String,
        restoreTo: EmailState,
        removedWatch: WatchUndoSnapshot? = null,
    ) {
        val generation = sessionRepository.accountGeneration
        if (_uiState.value.accountGeneration != generation) return
        val request = QueuedRestore(
            targetState = restoreTo,
            removedWatch = if (restoreTo != EmailState.DELETED) removedWatch?.forId(id) else null,
        )
        if (!pendingMutations.tryAcquireOrQueueRestore(id, request, generation)) return
        clearMutationError()
        viewModelScope.launch {
            runRestoreMutation(id, request, generation)
        }
    }

    /** Holds [id]'s mutation lock until cancelled, waiting first for any mutation already running on it. */
    suspend fun holdWhile(id: String): Nothing {
        val generation = sessionRepository.accountGeneration
        var acquired = false
        while (sessionRepository.accountGeneration == generation) {
            if (pendingMutations.tryAcquire(id, generation)) {
                acquired = true
                break
            }
            uiState.first {
                id !in it.pendingMutationIds || sessionRepository.accountGeneration != generation
            }
        }
        try {
            awaitCancellation()
        } finally {
            if (acquired) {
                val restore = pendingMutations.finishOrHandoff(id, generation) { true }
                if (restore != null && sessionRepository.accountGeneration == generation) {
                    viewModelScope.launch { runRestoreMutation(id, restore, generation) }
                } else if (restore != null) {
                    pendingMutations.clear(id, generation)
                }
            }
        }
    }

    fun togglePin(email: MaskedEmail) {
        if (email.state == EmailState.DELETED) return
        val generation = sessionRepository.accountGeneration
        if (_uiState.value.accountGeneration != generation) return
        viewModelScope.launch(QuietWriteFailure) {
            if (sessionRepository.accountGeneration != generation) return@launch
            pinnedMasksRepository.togglePinned(email.id, expectedGeneration = generation)
        }
    }

    fun toggleMaskState(email: MaskedEmail) {
        val next = if (email.state.isActive) EmailState.DISABLED else EmailState.ENABLED
        runSingleMaskMutation(
            email = email,
            targetState = next,
            fallbackErrorRes = R.string.error_update_mask,
            mutate = { generation ->
                maskedEmailRepository.updateMaskedEmail(
                    id = email.id,
                    params = UpdateMaskedEmailParams(state = next),
                    expectedGeneration = generation,
                )
            },
            onSuccess = { generation ->
                sendEvent(
                    MaskedEmailListEvent.MaskStateUpdated(
                        id = email.id,
                        targetState = next,
                        previousState = email.state,
                    ),
                    generation,
                )
            },
        )
    }

    private suspend fun runRestoreMutation(
        id: String,
        initialRestore: QueuedRestore,
        expectedGeneration: Long,
    ): Boolean {
        var currentRestore: QueuedRestore? = initialRestore
        var pendingWatch: WatchUndoSnapshot? = initialRestore.removedWatch
        var isArchived = true
        while (currentRestore != null) {
            val generation = expectedGeneration
            if (sessionRepository.accountGeneration != generation) {
                pendingMutations.clear(id, generation)
                return !isArchived
            }
            val target = currentRestore.targetState
            val activeWatch = pendingWatch
            clearMutationError()
            var nextRestore: QueuedRestore? = null
            var finished = false
            val result = try {
                val callResult = runSuspendCatching {
                    maskedEmailRepository.updateMaskedEmail(
                        id = id,
                        params = UpdateMaskedEmailParams(state = target),
                        expectedGeneration = generation,
                    )
                }.fold(
                    onSuccess = { it },
                    onFailure = { Result.failure(it) },
                )
                if (callResult.isSuccess && sessionRepository.accountGeneration == generation) {
                    if (target == EmailState.DELETED) {
                        // A queued Undo can rearchive after an intermediate watch restore.
                        // Remove the watch before handing off/releasing this mask's lock.
                        runSuspendCatching {
                            watchedMasksRepository.unwatchAll(setOf(id), expectedGeneration = generation)
                        }
                        pendingWatch = null
                    } else if (activeWatch != null) {
                        val toRestore = activeWatch.watermarks.filterKeys { it == id }
                        if (toRestore.isNotEmpty()) {
                            runSuspendCatching {
                                watchedMasksRepository.restoreWatched(
                                    watermarks = toRestore,
                                    expectedOwner = activeWatch.owner,
                                    expectedGeneration = activeWatch.generation,
                                )
                            }
                        }
                        pendingWatch = null
                    }
                }
                nextRestore = pendingMutations.finishOrHandoff(id, generation) { queued ->
                    queued.targetState != target ||
                        (queued.removedWatch != null && queued.removedWatch != activeWatch)
                }
                finished = true
                callResult
            } finally {
                if (!finished) {
                    pendingMutations.clear(id, generation)
                }
            }
            if (sessionRepository.accountGeneration != generation) {
                if (nextRestore != null) {
                    pendingMutations.clear(id, generation)
                }
                return !isArchived
            }
            if (result.isSuccess) {
                isArchived = target == EmailState.DELETED
            }
            if (nextRestore == null) {
                result.onFailure { error ->
                    if (error is StaleAccountException) return@onFailure
                    // Undo silently "succeeding" while the mask stays archived is worse than an error banner.
                    _uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                }
            } else {
                pendingWatch = if (nextRestore.targetState != EmailState.DELETED) {
                    nextRestore.removedWatch ?: pendingWatch
                } else {
                    null
                }
            }
            currentRestore = nextRestore
        }
        return !isArchived
    }

    fun archiveMask(email: MaskedEmail) {
        runSingleMaskMutation(
            email = email,
            targetState = EmailState.DELETED,
            fallbackErrorRes = R.string.email_detail_error_delete,
            mutate = { generation ->
                maskedEmailRepository.archiveMaskedEmail(
                    id = email.id,
                    expectedGeneration = generation,
                )
            },
            onSuccess = { generation ->
                val removedWatch = runSuspendCatching {
                    watchedMasksRepository.unwatchAll(
                        ids = setOf(email.id),
                        expectedGeneration = generation,
                    )
                }.getOrNull()
                if (sessionRepository.accountGeneration == generation) {
                    sendEvent(
                        MaskedEmailListEvent.MaskArchived(
                            id = email.id,
                            previousState = email.state,
                            removedWatch = removedWatch,
                        ),
                        generation,
                    )
                }
            },
            onSettledWithoutEvent = { generation ->
                viewModelScope.launch(QuietWriteFailure) {
                    if (sessionRepository.accountGeneration != generation) return@launch
                    watchedMasksRepository.setWatched(
                        id = email.id,
                        watched = false,
                        expectedGeneration = generation,
                    )
                }
            },
        )
    }

    private fun runSingleMaskMutation(
        email: MaskedEmail,
        targetState: EmailState,
        @StringRes fallbackErrorRes: Int,
        mutate: suspend (Long) -> Result<MaskedEmail?>,
        onSuccess: suspend (Long) -> Unit,
        onSettledWithoutEvent: (Long) -> Unit = {},
    ) {
        if (email.state == EmailState.DELETED) return
        val generation = sessionRepository.accountGeneration
        if (_uiState.value.accountGeneration != generation) return
        if (!pendingMutations.tryAcquire(email.id, generation)) return
        clearMutationError()
        viewModelScope.launch {
            var handoffRestore: QueuedRestore? = null
            var consumedByQueuedRestore = false
            var result: Result<MaskedEmail?>? = null
            var finished = false
            try {
                result = mutate(generation)
                handoffRestore = pendingMutations.finishOrHandoff(email.id, generation) { queued ->
                    consumedByQueuedRestore = true
                    !(result.isSuccess && targetState == queued.targetState && queued.removedWatch == null)
                }
                finished = true
            } finally {
                if (!finished) {
                    pendingMutations.clear(email.id, generation)
                }
            }
            if (sessionRepository.accountGeneration != generation) {
                if (handoffRestore != null) {
                    pendingMutations.clear(email.id, generation)
                }
                return@launch
            }
            val restore = handoffRestore
            if (restore != null) {
                val restored = runRestoreMutation(email.id, restore, generation)
                if (result?.isSuccess == true && !restored && sessionRepository.accountGeneration == generation) {
                    onSettledWithoutEvent(generation)
                }
            } else if (!consumedByQueuedRestore) {
                result?.fold(
                    onSuccess = { onSuccess(generation) },
                    onFailure = { error ->
                        if (error is StaleAccountException) return@fold
                        _uiState.update {
                            it.copy(error = UiErrors.of(error, fallbackErrorRes, retryable = false))
                        }
                    },
                )
            } else if (result?.isSuccess == true) {
                onSettledWithoutEvent(generation)
            }
        }
    }

    fun enterSelectionMode(initialId: String? = null) {
        dismissHygieneSheet()
        selectionBulkCoordinator.enterSelectionMode(initialId)
    }

    fun toggleSelection(id: String) {
        dismissHygieneSheet()
        selectionBulkCoordinator.toggleSelection(id)
    }

    fun toggleSelectAllVisible() {
        dismissHygieneSheet()
        selectionBulkCoordinator.toggleSelectAllVisible()
    }

    fun exitSelectionMode() = selectionBulkCoordinator.exitSelectionMode()

    fun bulkEnableSelected() = selectionBulkCoordinator.bulkEnableSelected()

    fun bulkDisableSelected() = selectionBulkCoordinator.bulkDisableSelected()

    fun bulkDisableMasks(ids: Set<String>) {
        if (_uiState.value.hygieneSheetVisible && _uiState.value.isHygieneReportLoading) return
        selectionBulkCoordinator.bulkDisableMasks(ids)
    }

    fun bulkArchiveSelected() = selectionBulkCoordinator.bulkArchiveSelected()

    fun bulkArchiveMasks(ids: Set<String>) {
        if (_uiState.value.hygieneSheetVisible && _uiState.value.isHygieneReportLoading) return
        selectionBulkCoordinator.bulkArchiveMasks(ids)
    }

    fun bulkDestroyMasks(ids: Set<String>) {
        if (_uiState.value.hygieneSheetVisible && _uiState.value.isHygieneReportLoading) return
        selectionBulkCoordinator.bulkDestroyMasks(ids)
    }

    fun bulkPinSelected() = selectionBulkCoordinator.bulkPinSelected()

    fun bulkUnpinSelected() = selectionBulkCoordinator.bulkUnpinSelected()

    fun restoreMasks(
        previousStates: Map<String, EmailState>,
        removedWatches: WatchUndoSnapshot? = null,
    ) = selectionBulkCoordinator.restoreMasks(previousStates, removedWatches)

    fun restorePinned(ids: Set<String>, pinned: Boolean) = selectionBulkCoordinator.restorePinned(ids, pinned)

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

    fun openHygieneSheet(expectedGeneration: Long = sessionRepository.accountGeneration) {
        if (sessionRepository.accountGeneration != expectedGeneration) return
        if (_uiState.value.accountGeneration != expectedGeneration) return
        refreshHygieneIfDue()
        if (_uiState.value.isSelectionMode) return
        val report = _uiState.value.hygieneReport
        val summary = _uiState.value.hygieneSummary
        val bucket = _uiState.value.selectedHygieneBucket?.takeIf {
            summary.countOf(it) > 0 || report.countOf(it) > 0
        }
            ?: summary.firstNonEmptyBucket()
            ?: report.firstNonEmptyBucket()
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SHEET_VISIBLE] = true
        if (bucket != null) {
            savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SELECTED_BUCKET] = bucket.name
        }
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME] = false
        _uiState.update { state ->
            if (state.hygieneSheetVisible) {
                state
            } else {
                state.copy(
                    hygieneSheetVisible = true,
                    hygieneReport = MaskHygieneReport.EMPTY,
                    isHygieneReportLoading = true,
                    selectedHygieneBucket = bucket ?: state.selectedHygieneBucket,
                )
            }
        }
        derivationPipeline.setHygieneSheetVisible(true)
        refreshHygieneIfDue()
    }

    fun dismissHygieneSheet() {
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SHEET_VISIBLE] = false
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME] = false
        derivationPipeline.setHygieneSheetVisible(false)
        _uiState.update { state ->
            if (!state.hygieneSheetVisible &&
                state.hygieneReport == MaskHygieneReport.EMPTY &&
                !state.isHygieneReportLoading
            ) {
                state
            } else {
                state.copy(
                    hygieneSheetVisible = false,
                    hygieneReport = MaskHygieneReport.EMPTY,
                    isHygieneReportLoading = false,
                )
            }
        }
    }

    fun selectHygieneBucket(bucket: MaskHygieneBucket) {
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SELECTED_BUCKET] = bucket.name
        _uiState.update { state ->
            if (state.selectedHygieneBucket == bucket) state else state.copy(selectedHygieneBucket = bucket)
        }
    }

    fun openMaskFromHygiene(inPane: Boolean) {
        val bucket = _uiState.value.selectedHygieneBucket
            ?: _uiState.value.hygieneSummary.firstNonEmptyBucket()
            ?: _uiState.value.hygieneReport.firstNonEmptyBucket()
            ?: MaskHygieneBucket.PENDING
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SELECTED_BUCKET] = bucket.name
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SHEET_VISIBLE] = false
        savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME] = !inPane
        derivationPipeline.setHygieneSheetVisible(false)
        _uiState.update { state ->
            state.copy(
                hygieneSheetVisible = false,
                hygieneReport = MaskHygieneReport.EMPTY,
                isHygieneReportLoading = false,
                selectedHygieneBucket = bucket,
            )
        }
    }

    fun onScreenResumed() {
        val currentGeneration = sessionRepository.accountGeneration
        if (currentGeneration != lastObservedGeneration || _uiState.value.accountGeneration != currentGeneration) {
            syncAccountGenerationIfNeeded(currentGeneration)
            return
        }
        derivationPipeline.refreshMinuteEpoch()
        if (savedStateHandle.get<Boolean>(ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME) == true) {
            savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_REOPEN_ON_RESUME] = false
            if (!_uiState.value.isSelectionMode) {
                savedStateHandle[ListDerivationPipeline.KEY_HYGIENE_SHEET_VISIBLE] = true
                _uiState.update { state ->
                    if (state.hygieneSheetVisible) {
                        state
                    } else {
                        state.copy(
                            hygieneSheetVisible = true,
                            hygieneReport = MaskHygieneReport.EMPTY,
                            isHygieneReportLoading = true,
                        )
                    }
                }
                derivationPipeline.setHygieneSheetVisible(true)
            }
        }
    }

    fun onSearchQueryChange(query: String) = derivationPipeline.onSearchQueryChange(query)

    fun recordRecentSearch(
        query: String = searchQuery.value,
        expectedGeneration: Long = sessionRepository.accountGeneration,
    ) {
        val trimmed = query.trim().take(MAX_SEARCH_QUERY_LENGTH)
        if (trimmed.isEmpty()) return
        viewModelScope.launch(QuietWriteFailure) {
            recentSearchesRepository.record(trimmed, expectedGeneration = expectedGeneration)
        }
    }

    fun selectRecentSearch(query: String) {
        val trimmed = query.trim().take(MAX_SEARCH_QUERY_LENGTH)
        if (trimmed.isEmpty()) return
        derivationPipeline.onSearchQueryChange(trimmed)
        recordRecentSearch(trimmed)
    }

    fun removeRecentSearch(query: String) {
        val generation = sessionRepository.accountGeneration
        viewModelScope.launch(QuietWriteFailure) {
            recentSearchesRepository.remove(query, expectedGeneration = generation)
        }
    }

    fun clearRecentSearches() {
        val generation = sessionRepository.accountGeneration
        viewModelScope.launch(QuietWriteFailure) {
            recentSearchesRepository.clear(expectedGeneration = generation)
        }
    }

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
    val pendingMutationIds: Set<String> = emptySet(),
    val selectedIds: Set<String> = emptySet(),
    val isSelectionMode: Boolean = false,
    val isBulkUpdating: Boolean = false,
    val pinnedIds: Set<String> = emptySet(),
    val watchedIds: Set<String> = emptySet(),
    val rowTapAction: RowTapAction = RowTapAction.DEFAULT,
    val swipeStartToEnd: SwipeAction = SwipeAction.DEFAULT_START_TO_END,
    val swipeEndToStart: SwipeAction = SwipeAction.DEFAULT_END_TO_START,
    val appliedSearchQuery: String = "",
    val recentSearches: List<String> = emptyList(),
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
    val pinnedCount: Int = emails.count { EmailFilter.PINNED.matches(it, pinnedIds) },
    val watchedCount: Int = emails.count { EmailFilter.WATCHED.matches(it, pinnedIds, watchedIds) },
    val hygieneReport: MaskHygieneReport = MaskHygieneAnalyzer.analyze(emails, Instant.now()),
    val isHygieneReportLoading: Boolean = false,
    val hygieneSummary: MaskHygieneSummary = hygieneReport.summary,
    val hygieneSheetVisible: Boolean = false,
    val selectedHygieneBucket: MaskHygieneBucket? = null,
    val accountGeneration: Long = 0L,
) {
    val inlineError: UiError?
        get() = error?.takeIf { emails.isNotEmpty() }

    val showQueryControls: Boolean
        get() = emails.isNotEmpty() || appliedSearchQuery.isNotBlank() || selectedFilter != EmailFilter.ALL

    val selectedEmails: List<MaskedEmail> by lazy(LazyThreadSafetyMode.NONE) {
        if (selectedIds.isEmpty()) emptyList() else filteredEmails.filter { it.id in selectedIds }
    }

    val allVisibleSelected: Boolean
        get() = filteredEmails.isNotEmpty() && filteredEmails.all { it.id in selectedIds }

    val canBulkPin: Boolean
        get() = selectedEmails.any { it.state != EmailState.DELETED && it.id !in pinnedIds }

    val canBulkUnpin: Boolean
        get() = selectedEmails.any { it.state != EmailState.DELETED && it.id in pinnedIds }

    val canBulkEnable: Boolean
        get() = selectedEmails.any { !it.state.isActive } &&
            selectedEmails.none { !it.state.isActive && it.id in pendingMutationIds }

    val canBulkDisable: Boolean
        get() = selectedEmails.any { it.state.isActive } &&
            selectedEmails.none { it.state.isActive && it.id in pendingMutationIds }

    val canBulkArchive: Boolean
        get() = selectedEmails.any { it.state != EmailState.DELETED } &&
            selectedEmails.none { it.state != EmailState.DELETED && it.id in pendingMutationIds }
}

internal data class QueuedRestore(
    val targetState: EmailState,
    val removedWatch: WatchUndoSnapshot? = null,
)

internal fun WatchUndoSnapshot.forId(id: String): WatchUndoSnapshot? {
    val watermark = watermarks[id] ?: return null
    return WatchUndoSnapshot(
        owner = owner,
        generation = generation,
        watermarks = mapOf(id to watermark),
    )
}

/**
 * Central per-mask-ID lock coordinating single-row toggles, archives, bulk actions, and Undo
 * restores so no two server state mutations for the same mask ID can overlap.
 */
internal class PendingMutationLock(
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val currentAccountGeneration: () -> Long = { uiState.value.accountGeneration },
) {
    private data class ActiveLock(
        val generation: Long,
        val restore: QueuedRestore? = null,
    )

    private data class QueuedEntry(
        val generation: Long,
        val restore: QueuedRestore,
    )

    private val lock = Any()
    private val activeLocks = mutableMapOf<String, ActiveLock>()
    private val queuedRestores = mutableMapOf<String, QueuedEntry>()

    private fun syncPendingMutationIdsLocked() {
        val activeIds = activeLocks.keys.toSet()
        uiState.update { state ->
            if (state.pendingMutationIds == activeIds) {
                state
            } else {
                state.copy(pendingMutationIds = activeIds)
            }
        }
    }

    private fun pruneStaleLocked(liveGeneration: Long) {
        val removedActive = activeLocks.entries.removeAll { it.value.generation != liveGeneration }
        queuedRestores.entries.removeAll { it.value.generation != liveGeneration }
        if (removedActive) {
            syncPendingMutationIdsLocked()
        }
    }

    fun invalidateStaleGenerations(activeGeneration: Long = currentAccountGeneration()) {
        synchronized(lock) {
            activeLocks.entries.removeAll { it.value.generation != activeGeneration }
            queuedRestores.entries.removeAll { it.value.generation != activeGeneration }
            syncPendingMutationIdsLocked()
        }
    }

    fun tryAcquire(
        id: String,
        generation: Long = currentAccountGeneration(),
    ): Boolean = tryAcquireAll(setOf(id), generation)

    fun tryAcquireAll(
        ids: Set<String>,
        generation: Long = currentAccountGeneration(),
    ): Boolean = synchronized(lock) {
        val liveGeneration = currentAccountGeneration()
        if (ids.isEmpty() || generation != liveGeneration) {
            return@synchronized false
        }
        pruneStaleLocked(liveGeneration)
        if (ids.any { it in activeLocks }) {
            false
        } else {
            for (id in ids) {
                activeLocks[id] = ActiveLock(generation = generation)
            }
            syncPendingMutationIdsLocked()
            true
        }
    }

    fun tryAcquireOrQueueRestore(
        id: String,
        restore: QueuedRestore,
        expectedGeneration: Long = currentAccountGeneration(),
    ): Boolean = synchronized(lock) {
        val liveGeneration = currentAccountGeneration()
        if (expectedGeneration != liveGeneration) {
            return@synchronized false
        }
        pruneStaleLocked(liveGeneration)
        val active = activeLocks[id]
        if (active != null) {
            if (active.restore != restore) {
                val existingQueued = queuedRestores[id]?.takeIf { it.generation == expectedGeneration }?.restore
                val mergedWatch = if (restore.targetState != EmailState.DELETED) {
                    restore.removedWatch ?: existingQueued?.removedWatch
                } else {
                    null
                }
                queuedRestores[id] = QueuedEntry(
                    generation = expectedGeneration,
                    restore = restore.copy(removedWatch = mergedWatch),
                )
            }
            false
        } else {
            activeLocks[id] = ActiveLock(generation = expectedGeneration, restore = restore)
            syncPendingMutationIdsLocked()
            true
        }
    }

    fun acquireOrQueueRestores(
        requests: Map<String, QueuedRestore>,
        expectedGeneration: Long = currentAccountGeneration(),
    ): Map<String, QueuedRestore> =
        synchronized(lock) {
            val liveGeneration = currentAccountGeneration()
            if (requests.isEmpty() || expectedGeneration != liveGeneration) {
                return@synchronized emptyMap()
            }
            pruneStaleLocked(liveGeneration)
            val acquired = LinkedHashMap<String, QueuedRestore>()
            for ((id, restore) in requests) {
                val active = activeLocks[id]
                if (active != null) {
                    if (active.restore != restore) {
                        val existingQueued = queuedRestores[id]?.takeIf { it.generation == expectedGeneration }?.restore
                        val mergedWatch = if (restore.targetState != EmailState.DELETED) {
                            restore.removedWatch ?: existingQueued?.removedWatch
                        } else {
                            null
                        }
                        queuedRestores[id] = QueuedEntry(
                            generation = expectedGeneration,
                            restore = restore.copy(removedWatch = mergedWatch),
                        )
                    }
                } else {
                    activeLocks[id] = ActiveLock(generation = expectedGeneration, restore = restore)
                    acquired[id] = restore
                }
            }
            if (acquired.isNotEmpty()) {
                syncPendingMutationIdsLocked()
            }
            acquired
        }

    fun finishOrHandoff(
        id: String,
        generation: Long = currentAccountGeneration(),
        shouldRunQueued: (QueuedRestore) -> Boolean,
    ): QueuedRestore? = synchronized(lock) {
        val active = activeLocks[id] ?: return@synchronized null
        if (active.generation != generation) return@synchronized null
        val liveGeneration = currentAccountGeneration()
        val queued = queuedRestores[id]?.takeIf { it.generation == generation }
        if (queued != null) {
            queuedRestores.remove(id)
        }
        if (queued != null && liveGeneration == generation && shouldRunQueued(queued.restore)) {
            activeLocks[id] = ActiveLock(generation = generation, restore = queued.restore)
            queued.restore
        } else {
            activeLocks.remove(id)
            syncPendingMutationIdsLocked()
            null
        }
    }

    fun finishOrHandoffAll(
        ids: Set<String>,
        generation: Long = currentAccountGeneration(),
        shouldRunQueued: (id: String, queued: QueuedRestore) -> Boolean,
    ): Map<String, QueuedRestore> = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized emptyMap()
        val handoff = LinkedHashMap<String, QueuedRestore>()
        var releasedAny = false
        val liveGeneration = currentAccountGeneration()
        for (id in ids) {
            val active = activeLocks[id] ?: continue
            if (active.generation != generation) continue
            val queued = queuedRestores[id]?.takeIf { it.generation == generation }
            if (queued != null) {
                queuedRestores.remove(id)
            }
            if (queued != null && liveGeneration == generation && shouldRunQueued(id, queued.restore)) {
                activeLocks[id] = ActiveLock(generation = generation, restore = queued.restore)
                handoff[id] = queued.restore
            } else {
                activeLocks.remove(id)
                releasedAny = true
            }
        }
        if (releasedAny) {
            syncPendingMutationIdsLocked()
        }
        handoff
    }

    fun clear(
        id: String,
        generation: Long = currentAccountGeneration(),
    ) = clearAll(setOf(id), generation)

    fun clearAll(
        ids: Set<String>,
        generation: Long = currentAccountGeneration(),
    ) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            var removedActive = false
            for (id in ids) {
                if (activeLocks[id]?.generation == generation) {
                    activeLocks.remove(id)
                    removedActive = true
                }
                if (queuedRestores[id]?.generation == generation) {
                    queuedRestores.remove(id)
                }
            }
            if (removedActive) {
                syncPendingMutationIdsLocked()
            }
        }
    }
}

sealed interface MaskedEmailListEvent {
    data class RandomCreated(
        val email: String,
        val id: String = "",
        val session: Session? = null,
        val accountGeneration: Long? = null,
        val accountOwner: String? = null,
        val processNonce: String? = null,
    ) : MaskedEmailListEvent
    data class RandomFailed(@StringRes val messageRes: Int) : MaskedEmailListEvent
    data class MaskArchived(
        val id: String,
        val previousState: EmailState,
        val removedWatch: WatchUndoSnapshot? = null,
    ) : MaskedEmailListEvent
    data class MaskStateUpdated(
        val id: String,
        val targetState: EmailState,
        val previousState: EmailState,
    ) : MaskedEmailListEvent
    data class MasksBulkArchived(
        val previousStates: Map<String, EmailState>,
        val removedWatches: WatchUndoSnapshot? = null,
    ) : MaskedEmailListEvent
    data class MasksBulkDestroyed(
        val ids: Set<String>,
        val failedCount: Int = 0,
    ) : MaskedEmailListEvent
    data class MasksBulkStateUpdated(
        val targetState: EmailState,
        val previousStates: Map<String, EmailState>,
    ) : MaskedEmailListEvent
    data class MasksBulkPinUpdated(
        val ids: Set<String>,
        val pinned: Boolean,
    ) : MaskedEmailListEvent
    data class SelectionPruned(val count: Int) : MaskedEmailListEvent
}
