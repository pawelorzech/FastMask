package com.fastmask.ui.adaptive

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.list.ListResult
import com.fastmask.ui.list.consumeListResult
import com.fastmask.ui.list.pendingListResult
import com.fastmask.ui.list.postListResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

sealed interface WorkspaceDetailPane {
    data object None : WorkspaceDetailPane

    data class Detail(
        val emailId: String,
    ) : WorkspaceDetailPane

    data object Create : WorkspaceDetailPane
}

/**
 * Persists the two-pane workspace selection (open mask detail or create form) and shared
 * list results across fold/unfold, rotation, and process death.
 */
@HiltViewModel
class WorkspaceViewModel
    @Inject
    constructor(
        private val savedStateHandle: SavedStateHandle,
    ) : ViewModel() {
        private val _detailPane = MutableStateFlow(restoreDetailPane(savedStateHandle))
        val detailPane: StateFlow<WorkspaceDetailPane> = _detailPane.asStateFlow()

        val pendingListResult: StateFlow<ListResult?> = savedStateHandle.pendingListResult()

        val selectedEmailId: String?
            get() = (_detailPane.value as? WorkspaceDetailPane.Detail)?.emailId

        /**
         * A mask the user asked for while the open detail had unsaved edits. Non-null means the
         * workspace shows the discard-changes dialog; the selection itself has not moved yet.
         */
        val pendingSelection: StateFlow<String?> = savedStateHandle.getStateFlow<String?>(KEY_PENDING, null)

        /**
         * Selects [emailId] unless the open detail holds unsaved edits ([detailHasUnsavedEdits]),
         * in which case the switch waits for [confirmPendingSelection] or [dismissPendingSelection].
         */
        fun requestSelectEmail(
            emailId: String,
            detailHasUnsavedEdits: Boolean,
        ) {
            if (emailId == selectedEmailId) return
            if (detailHasUnsavedEdits && _detailPane.value is WorkspaceDetailPane.Detail) {
                savedStateHandle[KEY_PENDING] = emailId
            } else {
                selectEmail(emailId)
            }
        }

        /** Discards the draft by switching: the detail ViewModel resets its edits in openEmail. */
        fun confirmPendingSelection() {
            val target = savedStateHandle.get<String>(KEY_PENDING) ?: return
            selectEmail(target)
        }

        fun dismissPendingSelection() {
            savedStateHandle[KEY_PENDING] = null
        }

        fun selectEmail(emailId: String) {
            savedStateHandle[KEY_PENDING] = null
            savedStateHandle[KEY_MODE] = MODE_DETAIL
            savedStateHandle[KEY_EMAIL_ID] = emailId
            _detailPane.value = WorkspaceDetailPane.Detail(emailId)
        }

        fun openCreate() {
            savedStateHandle[KEY_PENDING] = null
            savedStateHandle[KEY_MODE] = MODE_CREATE
            savedStateHandle.remove<String>(KEY_EMAIL_ID)
            _detailPane.value = WorkspaceDetailPane.Create
        }

        fun clearDetail() {
            savedStateHandle[KEY_PENDING] = null
            savedStateHandle[KEY_MODE] = MODE_NONE
            savedStateHandle.remove<String>(KEY_EMAIL_ID)
            _detailPane.value = WorkspaceDetailPane.None
        }

        fun onMaskCreated(
            id: String,
            email: String,
        ) {
            savedStateHandle.postListResult(ListResult.Created(email))
            if (id.isNotBlank()) {
                selectEmail(id)
            } else {
                clearDetail()
            }
        }

        fun onMaskArchived(
            id: String,
            previousState: EmailState,
        ) {
            savedStateHandle.postListResult(ListResult.Archived(id, previousState))
            if (selectedEmailId == id) {
                clearDetail()
            }
        }

        fun postListResult(result: ListResult) {
            savedStateHandle.postListResult(result)
        }

        fun consumeListResult(result: ListResult) {
            savedStateHandle.consumeListResult(result)
        }

        private companion object {
            const val KEY_MODE = "ws_detail_mode"
            const val KEY_EMAIL_ID = "ws_detail_email_id"
            const val KEY_PENDING = "ws_pending_selection"

            const val MODE_NONE = "none"
            const val MODE_DETAIL = "detail"
            const val MODE_CREATE = "create"

            fun restoreDetailPane(handle: SavedStateHandle): WorkspaceDetailPane =
                when (handle.get<String>(KEY_MODE)) {
                    MODE_DETAIL ->
                        handle
                            .get<String>(KEY_EMAIL_ID)
                            ?.takeIf { it.isNotBlank() }
                            ?.let { WorkspaceDetailPane.Detail(it) }
                            ?: WorkspaceDetailPane.None
                    MODE_CREATE -> WorkspaceDetailPane.Create
                    else -> WorkspaceDetailPane.None
                }
        }
    }
