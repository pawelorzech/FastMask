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
        val targets = uiState.value.selectedEmails.filter { !it.state.isActive }
        runBulkStateUpdate(
            targets = targets,
            targetState = EmailState.ENABLED,
            fallbackErrorRes = R.string.error_update_mask,
        )
    }

    fun bulkDisableSelected() {
        val targets = uiState.value.selectedEmails.filter { it.state.isActive }
        runBulkStateUpdate(
            targets = targets,
            targetState = EmailState.DISABLED,
            fallbackErrorRes = R.string.error_update_mask,
        )
    }

    fun bulkArchiveSelected() {
        val snapshot = uiState.value
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        val targets = snapshot.selectedEmails.filter { it.state != EmailState.DELETED }
        if (targets.isEmpty()) return
        val requestSessionId = selectionSessionId
        val previousStates = targets.associate { it.id to it.state }
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        scope.launch {
            val result = try {
                maskedEmailRepository.archiveMaskedEmails(targets.map { it.id })
            } finally {
                uiState.update { it.copy(isBulkUpdating = false) }
            }
            result.fold(
                onSuccess = { batch ->
                    val archivedPrevious = previousStates.filterKeys { it in batch.succeededIds }
                    if (archivedPrevious.isNotEmpty()) {
                        emitEvent(MaskedEmailListEvent.MasksBulkArchived(archivedPrevious))
                    }
                    applyBulkOutcome(batch, requestSessionId)
                },
                onFailure = { error ->
                    uiState.update {
                        it.copy(error = UiErrors.of(error, R.string.email_detail_error_delete, retryable = false))
                    }
                },
            )
        }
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

    private fun runBulkStateUpdate(
        targets: List<MaskedEmail>,
        targetState: EmailState,
        @StringRes fallbackErrorRes: Int,
    ) {
        val snapshot = uiState.value
        if (snapshot.isBulkUpdating) return
        if (snapshot.cachedAt != null) {
            uiState.update { it.copy(error = UiError(R.string.error_network, UiErrorAction.NONE)) }
            return
        }
        if (targets.isEmpty()) return
        val requestSessionId = selectionSessionId
        clearMutationError()
        uiState.update { it.copy(isBulkUpdating = true) }
        val patch = UpdateMaskedEmailParams(state = targetState)
        val updates = targets.associate { it.id to patch }
        scope.launch {
            val result = try {
                maskedEmailRepository.updateMaskedEmails(updates)
            } finally {
                uiState.update { it.copy(isBulkUpdating = false) }
            }
            result.fold(
                onSuccess = { batch -> applyBulkOutcome(batch, requestSessionId) },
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
