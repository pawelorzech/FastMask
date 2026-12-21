package com.fastmask.ui.list

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailRepository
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
    private val uiState: MutableStateFlow<MaskedEmailListUiState>,
    private val emitEvent: suspend (MaskedEmailListEvent) -> Unit,
    private val clearMutationError: () -> Unit,
) {
    // Bumped on every selection session start/exit so an in-flight bulk result only
    // updates selectedIds or closes selection mode for the session that launched it.
    private var selectionSessionId: Long = 0L

    fun enterSelectionMode(initialId: String? = null) {
        if (!uiState.value.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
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
        val snapshot = uiState.value
        if (snapshot.emails.none { it.id == id }) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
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
        val snapshot = uiState.value
        if (snapshot.filteredEmails.isEmpty()) return
        if (!snapshot.isSelectionMode) {
            selectionSessionId++
        }
        uiState.update { state ->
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
        runBulkMutation(
            targetPredicate = { !it.state.isActive },
            fallbackErrorRes = R.string.error_update_mask,
            mutate = { targets ->
                val patch = UpdateMaskedEmailParams(state = EmailState.ENABLED)
                maskedEmailRepository.updateMaskedEmails(targets.associate { it.id to patch })
            },
        )
    }

    fun bulkDisableSelected() {
        runBulkMutation(
            targetPredicate = { it.state.isActive },
            fallbackErrorRes = R.string.error_update_mask,
            mutate = { targets ->
                val patch = UpdateMaskedEmailParams(state = EmailState.DISABLED)
                maskedEmailRepository.updateMaskedEmails(targets.associate { it.id to patch })
            },
        )
    }

    fun bulkArchiveSelected() {
        runBulkMutation(
            targetPredicate = { it.state != EmailState.DELETED },
            fallbackErrorRes = R.string.email_detail_error_delete,
            mutate = { targets -> maskedEmailRepository.archiveMaskedEmails(targets.map { it.id }) },
            onSuccess = { targets, batch ->
                val archivedPrevious = targets
                    .asSequence()
                    .filter { it.id in batch.succeededIds }
                    .associate { it.id to it.state }
                if (archivedPrevious.isNotEmpty()) {
                    emitEvent(MaskedEmailListEvent.MasksBulkArchived(archivedPrevious))
                }
            },
        )
    }

    fun restoreMasks(previousStates: Map<String, EmailState>) {
        if (previousStates.isEmpty()) return
        if (uiState.value.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        clearMutationError()
        val updates = previousStates.mapValues { (_, state) -> UpdateMaskedEmailParams(state = state) }
        scope.launch {
            maskedEmailRepository.updateMaskedEmails(updates).fold(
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
                    uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.error_update_mask, retryable = false))
                    }
                },
            )
        }
    }

    private fun runBulkMutation(
        targetPredicate: (MaskedEmail) -> Boolean,
        @StringRes fallbackErrorRes: Int,
        mutate: suspend (List<MaskedEmail>) -> Result<BatchMutationResult>,
        onSuccess: suspend (List<MaskedEmail>, BatchMutationResult) -> Unit = { _, _ -> },
    ) {
        val snapshot = uiState.value
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val targets = snapshot.selectedEmails.filter(targetPredicate)
        if (targets.isEmpty()) return
        val requestSessionId = selectionSessionId
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        scope.launch {
            val result = try {
                mutate(targets)
            } finally {
                uiState.update { it.copy(isBulkUpdating = false) }
            }
            result.fold(
                onSuccess = { batch ->
                    onSuccess(targets, batch)
                    applyBulkOutcome(batch, requestSessionId)
                },
                onFailure = { error ->
                    uiState.update {
                        it.copy(error = UiErrors.of(error, fallbackErrorRes, retryable = false))
                    }
                },
            )
        }
    }

    private fun applyBulkOutcome(batch: BatchMutationResult, requestSessionId: Long) {
        val sameSession = selectionSessionId == requestSessionId
        if (batch.hasFailures) {
            uiState.update { state ->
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
        } else if (sameSession && uiState.value.isSelectionMode) {
            exitSelectionMode()
        }
    }
}
