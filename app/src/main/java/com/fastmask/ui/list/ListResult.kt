package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.WatchUndoSnapshot
import kotlinx.coroutines.flow.StateFlow
import java.io.Serializable
import java.util.UUID

/** Serializable so it survives process death, in the handle and in the list's `rememberSaveable`. */
sealed interface ListResult : Serializable {
    /** [delivery] makes two archives of the same mask distinct values. */
    data class Archived(
        val id: String,
        val previousState: EmailState,
        val removedWatchWatermark: Long? = null,
        val removedWatchOwner: String? = null,
        val removedWatchGeneration: Long? = null,
        val delivery: String = UUID.randomUUID().toString(),
    ) : ListResult {
        fun toWatchUndoSnapshot(): WatchUndoSnapshot? {
            val watermark = removedWatchWatermark ?: return null
            val generation = removedWatchGeneration ?: return null
            return WatchUndoSnapshot(
                owner = removedWatchOwner,
                generation = generation,
                watermarks = mapOf(id to watermark),
            )
        }
    }

    data class PermanentlyDeleted(
        val id: String,
        val delivery: String = UUID.randomUUID().toString(),
    ) : ListResult

    data class Created(
        val email: String,
        val session: Session? = null,
        val accountGeneration: Long? = null,
        val accountOwner: String? = null,
        val processNonce: String? = null,
    ) : ListResult
}

internal fun WatchUndoSnapshot?.toArchivedResult(
    id: String,
    previousState: EmailState,
): ListResult.Archived {
    val watermark = this?.watermarks?.get(id)
    return ListResult.Archived(
        id = id,
        previousState = previousState,
        removedWatchWatermark = watermark,
        removedWatchOwner = if (watermark != null) this?.owner else null,
        removedWatchGeneration = if (watermark != null) this?.generation else null,
    )
}

private const val LIST_RESULT_KEY = "list_result"

fun SavedStateHandle.postListResult(result: ListResult) {
    this[LIST_RESULT_KEY] = result
}

fun SavedStateHandle.pendingListResult(): StateFlow<ListResult?> =
    getStateFlow<ListResult?>(LIST_RESULT_KEY, null)

fun SavedStateHandle.consumeListResult(result: ListResult) {
    if (get<ListResult>(LIST_RESULT_KEY) == result) this[LIST_RESULT_KEY] = null
}

private const val PENDING_HYGIENE_AUDIT_KEY = "list_pending_hygiene_audit"

fun SavedStateHandle.postPendingHygieneAudit() {
    this[PENDING_HYGIENE_AUDIT_KEY] = true
}

fun SavedStateHandle.pendingHygieneAudit(): StateFlow<Boolean> =
    getStateFlow(PENDING_HYGIENE_AUDIT_KEY, false)

fun SavedStateHandle.consumePendingHygieneAudit() {
    if (get<Boolean>(PENDING_HYGIENE_AUDIT_KEY) == true) {
        this[PENDING_HYGIENE_AUDIT_KEY] = false
    }
}
