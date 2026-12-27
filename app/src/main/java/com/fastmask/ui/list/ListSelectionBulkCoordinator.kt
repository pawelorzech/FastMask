package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.core.QuietWriteFailure
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.common.UiErrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class ListSelectionBulkCoordinator(
    private val scope: CoroutineScope,
    private val maskedEmailRepository: MaskedEmailRepository,
    private val pinnedMasksRepository: PinnedMasksRepository,
    private val watchedMasksRepository: WatchedMasksRepository,
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val emitEvent: suspend (MaskedEmailListEvent, Long) -> Unit,
    private val clearMutationError: () -> Unit,
    pendingMutations: PendingMutationLock? = null,
    private val currentAccountGeneration: () -> Long = { 0L },
    private val onHandoffRestore: suspend (id: String, restore: QueuedRestore, expectedGeneration: Long) -> Boolean = { _, _, _ -> true },
) {
    private val pendingMutations: PendingMutationLock =
        pendingMutations ?: PendingMutationLock(uiState, currentAccountGeneration)
    // Bumped on every selection session start/exit so an in-flight bulk result only
    // updates selectedIds or closes selection mode for the session that launched it.
    private var selectionSessionId: Long = 0L

    fun resetForAccountSwitch() {
        selectionSessionId++
    }

    fun enterSelectionMode(initialId: String? = null) {
        val generation = currentAccountGeneration()
        if (uiState.value.accountGeneration != generation) return
        if (!uiState.value.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
            if (state.accountGeneration != generation) return@update state
            val baseSelected = if (state.isSelectionMode) state.selectedIds else emptySet()
            val nextSelected = if (initialId != null && state.filteredEmails.any { it.id == initialId }) {
                baseSelected + initialId
            } else {
                baseSelected
            }
            state.copy(isSelectionMode = true, selectedIds = nextSelected)
        }
    }

    fun toggleSelection(id: String) {
        val generation = currentAccountGeneration()
        val snapshot = uiState.value
        if (snapshot.accountGeneration != generation) return
        if (snapshot.filteredEmails.none { it.id == id }) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
            if (state.accountGeneration != generation) return@update state
            if (state.filteredEmails.none { it.id == id }) return@update state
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
        val generation = currentAccountGeneration()
        val snapshot = uiState.value
        if (snapshot.accountGeneration != generation) return
        if (snapshot.filteredEmails.isEmpty()) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
            if (state.accountGeneration != generation) return@update state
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
        if (uiState.value.isSelectionMode || uiState.value.selectedIds.isNotEmpty()) {
            selectionSessionId++
        }
        uiState.update { state ->
            if (!state.isSelectionMode && state.selectedIds.isEmpty()) {
                state
            } else {
                state.copy(isSelectionMode = false, selectedIds = emptySet())
            }
        }
    }

    fun bulkEnableSelected() {
        runBulkStateUpdate(
            targetPredicate = { !it.state.isActive },
            targetState = EmailState.ENABLED,
        )
    }

    fun bulkDisableSelected() {
        runBulkStateUpdate(
            targetPredicate = { it.state.isActive },
            targetState = EmailState.DISABLED,
        )
    }

    fun bulkDisableMasks(ids: Set<String>) {
        if (ids.isEmpty()) return
        runBulkStateUpdate(
            targetIds = ids,
            targetPredicate = { it.state.isActive },
            targetState = EmailState.DISABLED,
        )
    }

    private fun runBulkStateUpdate(
        targetIds: Set<String>? = null,
        targetPredicate: (MaskedEmail) -> Boolean,
        targetState: EmailState,
    ) {
        val generation = currentAccountGeneration()
        runBulkMutation(
            targetIds = targetIds,
            targetPredicate = targetPredicate,
            targetState = targetState,
            fallbackErrorRes = R.string.error_update_mask,
            accountGeneration = generation,
            mutate = { targets ->
                val patch = UpdateMaskedEmailParams(state = targetState)
                maskedEmailRepository.updateMaskedEmails(
                    updates = targets.associate { it.id to patch },
                    expectedGeneration = generation,
                )
            },
            onSuccess = { targets, batch ->
                val updatedPrevious = targets
                    .asSequence()
                    .filter { it.id in batch.succeededIds }
                    .associate { it.id to it.state }
                if (updatedPrevious.isNotEmpty()) {
                    emitEvent(
                        MaskedEmailListEvent.MasksBulkStateUpdated(
                            targetState = targetState,
                            previousStates = updatedPrevious,
                        ),
                        generation,
                    )
                }
            },
        )
    }

    fun bulkArchiveSelected() {
        runBulkArchive(targetIds = null)
    }

    fun bulkArchiveMasks(ids: Set<String>) {
        if (ids.isEmpty()) return
        runBulkArchive(targetIds = ids)
    }

    fun bulkDestroyMasks(ids: Set<String>) {
        if (ids.isEmpty()) return
        val generation = currentAccountGeneration()
        val snapshot = uiState.value
        if (snapshot.accountGeneration != generation) return
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val targets = snapshot.emails.filter { it.id in ids && it.lastMessageAt == null }
        if (targets.isEmpty()) return
        val acquiredIds = targets.mapTo(LinkedHashSet(targets.size)) { it.id }
        if (!pendingMutations.tryAcquireAll(acquiredIds, generation)) return
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        scope.launch {
            val result = try {
                maskedEmailRepository.destroyMaskedEmails(
                    ids = acquiredIds,
                    expectedGeneration = generation,
                )
            } finally {
                pendingMutations.clearAll(acquiredIds, generation)
                uiState.update { state ->
                    if (state.accountGeneration == generation && currentAccountGeneration() == generation) {
                        state.copy(isBulkUpdating = false)
                    } else {
                        state
                    }
                }
            }
            if (currentAccountGeneration() != generation) return@launch
            result.fold(
                onSuccess = { batch ->
                    unwatchMasks(batch.succeededIds, generation)
                    if (batch.succeededIds.isNotEmpty()) {
                        scope.launch(QuietWriteFailure) {
                            if (currentAccountGeneration() != generation) return@launch
                            pinnedMasksRepository.setPinned(
                                ids = batch.succeededIds,
                                pinned = false,
                                expectedGeneration = generation,
                            )
                        }
                        emitEvent(
                            MaskedEmailListEvent.MasksBulkDestroyed(
                                ids = batch.succeededIds,
                                failedCount = batch.failedIds.size,
                            ),
                            generation,
                        )
                        if (currentAccountGeneration() != generation) return@fold
                    }
                    when {
                        batch.hasUnknowns -> {
                            uiState.update {
                                it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE))
                            }
                        }
                        batch.hasFailures -> {
                            uiState.update {
                                it.copy(
                                    error = UiError(
                                        message = R.string.list_bulk_destroy_partial_error,
                                        action = UiErrorAction.NONE,
                                        formatArgs = listOf(batch.failedIds.size),
                                    ),
                                )
                            }
                        }
                    }
                },
                onFailure = { error ->
                    if (error is StaleAccountException) return@fold
                    uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.email_detail_error_destroy, retryable = false))
                    }
                },
            )
        }
    }

    private fun runBulkArchive(targetIds: Set<String>?) {
        val generation = currentAccountGeneration()
        runBulkMutation(
            targetIds = targetIds,
            targetPredicate = { it.state != EmailState.DELETED },
            targetState = EmailState.DELETED,
            fallbackErrorRes = R.string.email_detail_error_delete,
            accountGeneration = generation,
            mutate = { targets ->
                maskedEmailRepository.archiveMaskedEmails(
                    ids = targets.map { it.id },
                    expectedGeneration = generation,
                )
            },
            onSuccess = { targets, batch ->
                val removedWatches = if (batch.succeededIds.isNotEmpty()) {
                    runSuspendCatching {
                        watchedMasksRepository.unwatchAll(
                            ids = batch.succeededIds,
                            expectedGeneration = generation,
                        )
                    }.getOrNull()
                } else {
                    null
                }
                if (currentAccountGeneration() != generation) return@runBulkMutation
                val archivedPrevious = targets
                    .asSequence()
                    .filter { it.id in batch.succeededIds }
                    .associate { it.id to it.state }
                if (archivedPrevious.isNotEmpty()) {
                    emitEvent(
                        MaskedEmailListEvent.MasksBulkArchived(
                            previousStates = archivedPrevious,
                            removedWatches = removedWatches,
                        ),
                        generation,
                    )
                }
            },
        )
    }

    private fun unwatchMasks(ids: Collection<String>, expectedGeneration: Long) {
        if (ids.isEmpty()) return
        val idSet = if (ids is Set<String>) ids else ids.toSet()
        scope.launch(QuietWriteFailure) {
            if (currentAccountGeneration() != expectedGeneration) return@launch
            runSuspendCatching {
                watchedMasksRepository.unwatchAll(
                    ids = idSet,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
    }

    private fun launchHandoffRestores(
        restores: Map<String, QueuedRestore>,
        unwatchOnFailureIds: Set<String> = emptySet(),
        expectedGeneration: Long,
    ) {
        restores.forEach { (id, restore) ->
            val unwatchOnFailure = id in unwatchOnFailureIds
            scope.launch {
                if (currentAccountGeneration() != expectedGeneration) {
                    pendingMutations.clear(id, expectedGeneration)
                    return@launch
                }
                val restored = runSuspendCatching {
                    onHandoffRestore(id, restore, expectedGeneration)
                }.getOrDefault(false)
                if (unwatchOnFailure && !restored && currentAccountGeneration() == expectedGeneration) {
                    unwatchMasks(setOf(id), expectedGeneration)
                }
            }
        }
    }

    fun bulkPinSelected() {
        runBulkPinUpdate(pinned = true)
    }

    fun bulkUnpinSelected() {
        runBulkPinUpdate(pinned = false)
    }

    private fun runBulkPinUpdate(pinned: Boolean) {
        val generation = currentAccountGeneration()
        val snapshot = uiState.value
        if (snapshot.accountGeneration != generation) return
        if (snapshot.isBulkUpdating) return
        val targetIds = snapshot.selectedEmails
            .asSequence()
            .filter { email ->
                email.state != EmailState.DELETED &&
                    if (pinned) email.id !in snapshot.pinnedIds else email.id in snapshot.pinnedIds
            }
            .mapTo(LinkedHashSet()) { it.id }
        if (targetIds.isEmpty()) return
        val requestSessionId = selectionSessionId
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        scope.launch {
            val result = try {
                runSuspendCatching {
                    pinnedMasksRepository.setPinned(targetIds, pinned = pinned, expectedGeneration = generation)
                }
            } finally {
                uiState.update { state ->
                    if (state.accountGeneration == generation && currentAccountGeneration() == generation) {
                        state.copy(isBulkUpdating = false)
                    } else {
                        state
                    }
                }
            }
            if (currentAccountGeneration() != generation) return@launch
            result.fold(
                onSuccess = {
                    emitEvent(
                        MaskedEmailListEvent.MasksBulkPinUpdated(
                            ids = targetIds,
                            pinned = pinned,
                        ),
                        generation,
                    )
                    if (currentAccountGeneration() == generation &&
                        selectionSessionId == requestSessionId &&
                        uiState.value.isSelectionMode
                    ) {
                        exitSelectionMode()
                    }
                },
                onFailure = { error ->
                    uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                },
            )
        }
    }

    fun restorePinned(ids: Set<String>, pinned: Boolean) {
        if (ids.isEmpty()) return
        val generation = currentAccountGeneration()
        if (uiState.value.accountGeneration != generation) return
        clearMutationError()
        scope.launch {
            if (currentAccountGeneration() != generation) return@launch
            runSuspendCatching {
                pinnedMasksRepository.setPinned(ids, pinned = pinned, expectedGeneration = generation)
            }.onFailure { error ->
                if (currentAccountGeneration() != generation) return@onFailure
                uiState.update {
                    it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                }
            }
        }
    }

    fun restoreMasks(
        previousStates: Map<String, EmailState>,
        removedWatches: WatchUndoSnapshot? = null,
    ) {
        if (previousStates.isEmpty()) return
        val generation = currentAccountGeneration()
        if (uiState.value.accountGeneration != generation) return
        if (uiState.value.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val requests = previousStates.mapValues { (id, state) ->
            QueuedRestore(
                targetState = state,
                removedWatch = if (state != EmailState.DELETED) removedWatches?.forId(id) else null,
            )
        }
        val acquired = pendingMutations.acquireOrQueueRestores(requests, generation)
        if (acquired.isEmpty()) return
        clearMutationError()
        val updates = acquired.mapValues { (_, restore) -> UpdateMaskedEmailParams(state = restore.targetState) }
        scope.launch {
            var handoffRestores: Map<String, QueuedRestore> = emptyMap()
            var restoredWatchIds: Set<String> = emptySet()
            var finished = false
            val result = try {
                maskedEmailRepository.updateMaskedEmails(
                    updates = updates,
                    expectedGeneration = generation,
                ).also { outcome ->
                    val batch = outcome.getOrNull()
                    val archivedIds = batch?.succeededIds.orEmpty()
                        .filterTo(LinkedHashSet()) { acquired[it]?.targetState == EmailState.DELETED }
                    if (archivedIds.isNotEmpty() && currentAccountGeneration() == generation) {
                        runSuspendCatching {
                            watchedMasksRepository.unwatchAll(archivedIds, expectedGeneration = generation)
                        }
                    }
                    if (removedWatches != null && batch != null && batch.succeededIds.isNotEmpty() &&
                        currentAccountGeneration() == generation
                    ) {
                        val toRestore = removedWatches.watermarks.filterKeys { id ->
                            id in batch.succeededIds &&
                                acquired[id]?.targetState != EmailState.DELETED
                        }
                        if (toRestore.isNotEmpty()) {
                            val watchResult = runSuspendCatching {
                                watchedMasksRepository.restoreWatched(
                                    watermarks = toRestore,
                                    expectedOwner = removedWatches.owner,
                                    expectedGeneration = removedWatches.generation,
                                )
                            }
                            if (watchResult.isSuccess) {
                                restoredWatchIds = toRestore.keys
                            }
                        }
                    }
                    handoffRestores = pendingMutations.finishOrHandoffAll(acquired.keys, generation) { id, queued ->
                        val active = acquired[id]
                        queued.targetState != active?.targetState ||
                            (queued.removedWatch != null && queued.removedWatch != active?.removedWatch)
                    }
                    finished = true
                }
            } finally {
                if (!finished) {
                    pendingMutations.clearAll(acquired.keys, generation)
                }
            }
            if (currentAccountGeneration() != generation) {
                if (handoffRestores.isNotEmpty()) {
                    pendingMutations.clearAll(handoffRestores.keys, generation)
                }
                return@launch
            }
            if (handoffRestores.isNotEmpty()) {
                val mergedHandoffs = handoffRestores.mapValues { (id, queued) ->
                    if (queued.targetState != EmailState.DELETED && queued.removedWatch == null && id !in restoredWatchIds) {
                        queued.copy(removedWatch = acquired[id]?.removedWatch)
                    } else {
                        queued
                    }
                }
                launchHandoffRestores(mergedHandoffs, expectedGeneration = generation)
            }
            result.fold(
                onSuccess = { batch ->
                    if (batch.hasFailures) {
                        uiState.update {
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
                    if (error is StaleAccountException) return@fold
                    uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                },
            )
        }
    }

    private fun runBulkMutation(
        targetIds: Set<String>? = null,
        targetPredicate: (MaskedEmail) -> Boolean,
        targetState: EmailState,
        @StringRes fallbackErrorRes: Int,
        accountGeneration: Long = currentAccountGeneration(),
        mutate: suspend (List<MaskedEmail>) -> Result<BatchMutationResult>,
        onSuccess: suspend (List<MaskedEmail>, BatchMutationResult) -> Unit = { _, _ -> },
    ) {
        val snapshot = uiState.value
        if (snapshot.accountGeneration != accountGeneration) return
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val fromSelectionMode = targetIds == null
        val candidates = if (targetIds == null) {
            snapshot.selectedEmails
        } else {
            snapshot.emails.filter { it.id in targetIds }
        }
        val targets = candidates.filter(targetPredicate)
        if (targets.isEmpty()) return
        val acquiredIds = targets.mapTo(LinkedHashSet(targets.size)) { it.id }
        if (!pendingMutations.tryAcquireAll(acquiredIds, accountGeneration)) return
        val requestSessionId = selectionSessionId
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        scope.launch {
            var handoffRestores: Map<String, QueuedRestore> = emptyMap()
            var finished = false
            val result = try {
                mutate(targets).also { outcome ->
                    val succeededIds = outcome.getOrNull()?.succeededIds.orEmpty()
                    handoffRestores = pendingMutations.finishOrHandoffAll(acquiredIds, accountGeneration) { id, queued ->
                        !(id in succeededIds && targetState == queued.targetState && queued.removedWatch == null)
                    }
                    finished = true
                }
            } finally {
                if (!finished) {
                    pendingMutations.clearAll(acquiredIds, accountGeneration)
                }
                uiState.update { state ->
                    if (state.accountGeneration == accountGeneration && currentAccountGeneration() == accountGeneration) {
                        state.copy(isBulkUpdating = false)
                    } else {
                        state
                    }
                }
            }
            if (currentAccountGeneration() != accountGeneration) {
                if (handoffRestores.isNotEmpty()) {
                    pendingMutations.clearAll(handoffRestores.keys, accountGeneration)
                }
                return@launch
            }
            if (handoffRestores.isNotEmpty()) {
                val archivedHandoffIds = if (targetState == EmailState.DELETED) {
                    val succeededIds = result.getOrNull()?.succeededIds.orEmpty()
                    handoffRestores.keys.filterTo(HashSet()) { it in succeededIds }
                } else {
                    emptySet()
                }
                launchHandoffRestores(
                    restores = handoffRestores,
                    unwatchOnFailureIds = archivedHandoffIds,
                    expectedGeneration = accountGeneration,
                )
            }
            result.fold(
                onSuccess = { batch ->
                    val filteredBatch = if (handoffRestores.isEmpty()) {
                        batch
                    } else {
                        batch.copy(succeededIds = batch.succeededIds - handoffRestores.keys)
                    }
                    onSuccess(targets, filteredBatch)
                    if (currentAccountGeneration() != accountGeneration) return@fold
                    applyBulkOutcome(batch, requestSessionId, fromSelectionMode)
                },
                onFailure = { error ->
                    if (error is StaleAccountException) return@fold
                    uiState.update {
                        it.copy(error = UiErrors.of(error, fallbackErrorRes, retryable = false))
                    }
                },
            )
        }
    }

    private fun applyBulkOutcome(
        batch: BatchMutationResult,
        requestSessionId: Long,
        fromSelectionMode: Boolean,
    ) {
        val sameSession = fromSelectionMode && selectionSessionId == requestSessionId
        if (batch.hasFailures) {
            var exitedSelection = false
            uiState.update { state ->
                val inSameActiveSession = sameSession && state.isSelectionMode
                val nextSelected = if (inSameActiveSession) {
                    val validIds = state.filteredEmails.mapTo(HashSet(state.filteredEmails.size)) { it.id }
                    batch.failedIds.filterTo(LinkedHashSet()) { it in validIds }
                } else {
                    state.selectedIds
                }
                val nextIsSelectionMode = if (inSameActiveSession && nextSelected.isEmpty()) {
                    false
                } else {
                    state.isSelectionMode
                }
                exitedSelection = inSameActiveSession && !nextIsSelectionMode
                state.copy(
                    isSelectionMode = nextIsSelectionMode,
                    selectedIds = nextSelected,
                    error = UiError(
                        message = R.string.list_bulk_partial_error,
                        action = UiErrorAction.NONE,
                        formatArgs = listOf(batch.failedIds.size),
                    ),
                )
            }
            if (exitedSelection) {
                selectionSessionId++
            }
        } else if (sameSession && uiState.value.isSelectionMode) {
            exitSelectionMode()
        }
    }
}
