package com.fastmask.ui.detail

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import kotlinx.coroutines.flow.StateFlow
import java.io.Serializable
import java.util.UUID

/**
 * Post-rotation handoff delivered to the newly opened replacement mask detail screen
 * (across compact navigation or expanded workspace pane switch). Serializable so it
 * survives process death inside [SavedStateHandle].
 */
data class RotationNotice(
    val newEmailId: String,
    val newEmailAddress: String,
    val oldEmailId: String,
    val oldPreviousState: EmailState,
    val oldMaskPaused: Boolean,
    val oldMaskPauseFailed: Boolean,
    val copied: Boolean,
    val delivery: String = UUID.randomUUID().toString(),
    val oldWasWatched: Boolean = false,
) : Serializable

private const val ROTATION_NOTICE_KEY = "detail_rotation_notice"

fun SavedStateHandle.postRotationNotice(notice: RotationNotice) {
    this[ROTATION_NOTICE_KEY] = notice
}

fun SavedStateHandle.pendingRotationNotice(): StateFlow<RotationNotice?> =
    getStateFlow<RotationNotice?>(ROTATION_NOTICE_KEY, null)

fun SavedStateHandle.consumeRotationNotice(notice: RotationNotice) {
    if (get<RotationNotice>(ROTATION_NOTICE_KEY) == notice) {
        this[ROTATION_NOTICE_KEY] = null
    }
}
