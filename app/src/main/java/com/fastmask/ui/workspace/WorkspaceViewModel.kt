package com.fastmask.ui.workspace

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.ui.detail.RotationNotice
import com.fastmask.ui.detail.consumeRotationNotice
import com.fastmask.ui.detail.pendingRotationNotice
import com.fastmask.ui.detail.postRotationNotice
import com.fastmask.ui.list.ListResult
import com.fastmask.ui.list.consumeListResult
import com.fastmask.ui.list.pendingListResult
import com.fastmask.ui.list.postListResult
import com.fastmask.ui.list.toArchivedResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Serializable
import java.util.UUID
import javax.inject.Inject

sealed interface WorkspaceDetailPane {
    data object None : WorkspaceDetailPane
    data class Detail(val emailId: String) : WorkspaceDetailPane
    data class Create(
        val expandCustom: Boolean = false,
        val expandCustomRequestId: Int = if (expandCustom) 1 else 0,
    ) : WorkspaceDetailPane
}

sealed interface PendingWorkspaceNavigation {
    data class SelectEmail(val emailId: String) : PendingWorkspaceNavigation
    data class OpenCreate(
        val forDomain: String? = null,
        val expandCustom: Boolean = false,
    ) : PendingWorkspaceNavigation
}

/**
 * External create handoff delivered into [MasksWorkspace] through the list entry's
 * [SavedStateHandle]. Serializable so it survives process death; [delivery] makes
 * repeated identical requests distinct emissions.
 */
data class PendingWorkspaceCreate(
    val forDomain: String? = null,
    val expandCustom: Boolean = false,
    val delivery: String = UUID.randomUUID().toString(),
) : Serializable

/**
 * Persists the two-pane workspace selection (open mask detail or create form) and shared
 * list results across fold/unfold, rotation, and process death.
 */
@HiltViewModel
class WorkspaceViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val _detailPane = MutableStateFlow(restoreDetailPane(savedStateHandle))
    val detailPane: StateFlow<WorkspaceDetailPane> = _detailPane.asStateFlow()

    val pendingListResult: StateFlow<ListResult?> = savedStateHandle.pendingListResult()

    val pendingRotationNotice: StateFlow<RotationNotice?> = savedStateHandle.pendingRotationNotice()

    val selectedEmailId: String?
        get() = (_detailPane.value as? WorkspaceDetailPane.Detail)?.emailId

    /**
     * A pane switch the user asked for while the active pane held unsaved edits. Non-null means
     * the workspace shows the discard-changes dialog; the active pane has not moved yet.
     */
    private val _pendingNavigation = MutableStateFlow(restorePendingNavigation(savedStateHandle))
    val pendingNavigation: StateFlow<PendingWorkspaceNavigation?> = _pendingNavigation.asStateFlow()

    /**
     * Selects [emailId] unless the active pane holds unsaved edits ([hasUnsavedChanges]),
     * in which case the switch waits for [confirmPendingNavigation] or [dismissPendingNavigation].
     */
    fun requestSelectEmail(emailId: String, hasUnsavedChanges: Boolean) {
        if (emailId == selectedEmailId) return
        if (hasUnsavedChanges && _detailPane.value != WorkspaceDetailPane.None) {
            setPendingNavigation(PendingWorkspaceNavigation.SelectEmail(emailId))
        } else {
            selectEmail(emailId)
        }
    }

    /**
     * Opens the create pane unless the active pane holds unsaved edits ([hasUnsavedChanges]),
     * in which case the switch waits for [confirmPendingNavigation] or [dismissPendingNavigation].
     *
     * When [forDomain] is non-null, requesting create while the create pane is already open
     * still checks [hasUnsavedChanges] so a dirty draft is never silently overwritten.
     *
     * @return `true` if create opened immediately, `false` if navigation was queued or ignored.
     */
    fun requestOpenCreate(
        hasUnsavedChanges: Boolean,
        forDomain: String? = null,
        expandCustom: Boolean = false,
    ): Boolean {
        val currentPane = _detailPane.value
        if (currentPane is WorkspaceDetailPane.Create && forDomain == null) {
            if (expandCustom) {
                openCreate(expandCustom = true)
                return true
            }
            return false
        }
        if (hasUnsavedChanges && currentPane != WorkspaceDetailPane.None) {
            setPendingNavigation(
                PendingWorkspaceNavigation.OpenCreate(
                    forDomain = forDomain,
                    expandCustom = expandCustom,
                ),
            )
            return false
        }
        openCreate(expandCustom = expandCustom)
        return true
    }

    /** Completes the pending pane switch after the caller has cleared any discarded draft. */
    fun confirmPendingNavigation() {
        when (val target = _pendingNavigation.value) {
            null -> return
            is PendingWorkspaceNavigation.SelectEmail -> selectEmail(target.emailId)
            is PendingWorkspaceNavigation.OpenCreate -> openCreate(expandCustom = target.expandCustom)
        }
    }

    fun dismissPendingNavigation() {
        setPendingNavigation(null)
    }

    fun selectEmail(emailId: String) {
        setPendingNavigation(null)
        savedStateHandle[KEY_MODE] = MODE_DETAIL
        savedStateHandle[KEY_EMAIL_ID] = emailId
        savedStateHandle.remove<Boolean>(KEY_EXPAND_CUSTOM)
        savedStateHandle.remove<Int>(KEY_EXPAND_CUSTOM_REQUEST_ID)
        _detailPane.value = WorkspaceDetailPane.Detail(emailId)
    }

    fun openCreate(expandCustom: Boolean = false) {
        setPendingNavigation(null)
        val currentCreate = _detailPane.value as? WorkspaceDetailPane.Create
        val expandCustomRequestId = if (expandCustom) {
            (currentCreate?.expandCustomRequestId ?: 0) + 1
        } else {
            0
        }
        savedStateHandle[KEY_MODE] = MODE_CREATE
        savedStateHandle[KEY_EXPAND_CUSTOM] = expandCustom
        savedStateHandle[KEY_EXPAND_CUSTOM_REQUEST_ID] = expandCustomRequestId
        savedStateHandle.remove<String>(KEY_EMAIL_ID)
        _detailPane.value = WorkspaceDetailPane.Create(
            expandCustom = expandCustom,
            expandCustomRequestId = expandCustomRequestId,
        )
    }

    fun clearDetail() {
        setPendingNavigation(null)
        savedStateHandle[KEY_MODE] = MODE_NONE
        savedStateHandle.remove<String>(KEY_EMAIL_ID)
        savedStateHandle.remove<Boolean>(KEY_EXPAND_CUSTOM)
        savedStateHandle.remove<Int>(KEY_EXPAND_CUSTOM_REQUEST_ID)
        _detailPane.value = WorkspaceDetailPane.None
    }

    private fun setPendingNavigation(target: PendingWorkspaceNavigation?) {
        when (target) {
            null -> {
                savedStateHandle.remove<String>(KEY_PENDING_MODE)
                savedStateHandle.remove<String>(KEY_PENDING_EMAIL_ID)
                savedStateHandle.remove<String>(KEY_PENDING_FOR_DOMAIN)
                savedStateHandle.remove<Boolean>(KEY_PENDING_EXPAND_CUSTOM)
            }
            is PendingWorkspaceNavigation.SelectEmail -> {
                savedStateHandle[KEY_PENDING_MODE] = MODE_DETAIL
                savedStateHandle[KEY_PENDING_EMAIL_ID] = target.emailId
                savedStateHandle.remove<String>(KEY_PENDING_FOR_DOMAIN)
                savedStateHandle.remove<Boolean>(KEY_PENDING_EXPAND_CUSTOM)
            }
            is PendingWorkspaceNavigation.OpenCreate -> {
                savedStateHandle[KEY_PENDING_MODE] = MODE_CREATE
                savedStateHandle.remove<String>(KEY_PENDING_EMAIL_ID)
                if (target.forDomain != null) {
                    savedStateHandle[KEY_PENDING_FOR_DOMAIN] = target.forDomain
                } else {
                    savedStateHandle.remove<String>(KEY_PENDING_FOR_DOMAIN)
                }
                savedStateHandle[KEY_PENDING_EXPAND_CUSTOM] = target.expandCustom
            }
        }
        _pendingNavigation.value = target
    }

    fun onMaskCreated(
        id: String,
        email: String,
        session: Session? = null,
        accountGeneration: Long? = null,
        accountOwner: String? = null,
        processNonce: String? = null,
    ) {
        savedStateHandle.postListResult(
            ListResult.Created(
                email = email,
                session = session,
                accountGeneration = accountGeneration,
                accountOwner = accountOwner,
                processNonce = processNonce,
            ),
        )
        if (id.isNotBlank()) {
            selectEmail(id)
        } else {
            clearDetail()
        }
    }

    fun onMaskArchived(
        id: String,
        previousState: EmailState,
        removedWatch: WatchUndoSnapshot? = null,
    ) {
        savedStateHandle.postListResult(removedWatch.toArchivedResult(id, previousState))
        if (selectedEmailId == id) {
            clearDetail()
        }
    }

    fun onMaskPermanentlyDeleted(id: String) {
        savedStateHandle.postListResult(ListResult.PermanentlyDeleted(id))
        if (selectedEmailId == id) {
            clearDetail()
        }
    }

    fun onMaskRotated(notice: RotationNotice) {
        savedStateHandle.postRotationNotice(notice)
        selectEmail(notice.newEmailId)
    }

    fun consumeRotationNotice(notice: RotationNotice) {
        savedStateHandle.consumeRotationNotice(notice)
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
        const val KEY_EXPAND_CUSTOM = "ws_detail_expand_custom"
        const val KEY_EXPAND_CUSTOM_REQUEST_ID = "ws_detail_expand_custom_request_id"
        const val KEY_PENDING_MODE = "ws_pending_nav_mode"
        const val KEY_PENDING_EMAIL_ID = "ws_pending_nav_email_id"
        const val KEY_PENDING_FOR_DOMAIN = "ws_pending_nav_for_domain"
        const val KEY_PENDING_EXPAND_CUSTOM = "ws_pending_nav_expand_custom"

        const val MODE_NONE = "none"
        const val MODE_DETAIL = "detail"
        const val MODE_CREATE = "create"

        fun restoreDetailPane(handle: SavedStateHandle): WorkspaceDetailPane =
            when (handle.get<String>(KEY_MODE)) {
                MODE_DETAIL -> handle.get<String>(KEY_EMAIL_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { WorkspaceDetailPane.Detail(it) }
                    ?: WorkspaceDetailPane.None
                MODE_CREATE -> {
                    val expandCustom = handle.get<Boolean>(KEY_EXPAND_CUSTOM) == true
                    val expandCustomRequestId = handle.get<Int>(KEY_EXPAND_CUSTOM_REQUEST_ID)
                        ?: if (expandCustom) 1 else 0
                    WorkspaceDetailPane.Create(
                        expandCustom = expandCustom,
                        expandCustomRequestId = expandCustomRequestId,
                    )
                }
                else -> WorkspaceDetailPane.None
            }

        fun restorePendingNavigation(handle: SavedStateHandle): PendingWorkspaceNavigation? =
            when (handle.get<String>(KEY_PENDING_MODE)) {
                MODE_DETAIL -> handle.get<String>(KEY_PENDING_EMAIL_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { PendingWorkspaceNavigation.SelectEmail(it) }
                MODE_CREATE -> PendingWorkspaceNavigation.OpenCreate(
                    forDomain = handle.get<String>(KEY_PENDING_FOR_DOMAIN),
                    expandCustom = handle.get<Boolean>(KEY_PENDING_EXPAND_CUSTOM) == true,
                )
                else -> null
            }
    }
}

private const val PENDING_WORKSPACE_DETAIL_ID_KEY = "ws_pending_external_detail_id"
private const val PENDING_WORKSPACE_CREATE_KEY = "ws_pending_external_create"

internal fun SavedStateHandle.postPendingWorkspaceDetail(maskId: String) {
    this[PENDING_WORKSPACE_DETAIL_ID_KEY] = maskId
}

internal fun SavedStateHandle.pendingWorkspaceDetail(): StateFlow<String?> =
    getStateFlow<String?>(PENDING_WORKSPACE_DETAIL_ID_KEY, null)

internal fun SavedStateHandle.consumePendingWorkspaceDetail(maskId: String) {
    if (get<String>(PENDING_WORKSPACE_DETAIL_ID_KEY) == maskId) {
        this[PENDING_WORKSPACE_DETAIL_ID_KEY] = null
    }
}

internal fun SavedStateHandle.postPendingWorkspaceCreate(
    forDomain: String? = null,
    expandCustom: Boolean = false,
) {
    this[PENDING_WORKSPACE_CREATE_KEY] = PendingWorkspaceCreate(
        forDomain = forDomain,
        expandCustom = expandCustom,
    )
}

internal fun SavedStateHandle.pendingWorkspaceCreate(): StateFlow<PendingWorkspaceCreate?> =
    getStateFlow<PendingWorkspaceCreate?>(PENDING_WORKSPACE_CREATE_KEY, null)

internal fun SavedStateHandle.consumePendingWorkspaceCreate(request: PendingWorkspaceCreate) {
    if (get<PendingWorkspaceCreate>(PENDING_WORKSPACE_CREATE_KEY) == request) {
        this[PENDING_WORKSPACE_CREATE_KEY] = null
    }
}
