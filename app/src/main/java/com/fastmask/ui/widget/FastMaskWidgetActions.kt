package com.fastmask.ui.widget

import android.content.Context
import android.widget.Toast
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal val PARAM_MASK_ID: ActionParameters.Key<String> = ActionParameters.Key("mask_id")

/**
 * Copies a recent mask's address via [copyToClipboard] (which sets
 * `ClipDescription.EXTRA_IS_SENSITIVE` on Android 13+) without opening the app.
 *
 * Only the opaque [PARAM_MASK_ID] travels in the action parameters. The address
 * comes from a fresh [FastMaskWidgetStateLoader] read, so a row still drawn after
 * the list was switched off, App Lock armed or the account signed out copies nothing.
 */
class CopyMaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val maskId = parameters[PARAM_MASK_ID]?.takeIf { it.isNotBlank() } ?: return
        val entry = widgetEntryPoint(context)
        performCopyMaskAction(
            maskId = maskId,
            loadShownMask = { id -> entry.widgetStateLoader().loadShownMask(id) },
            refreshAll = { entry.widgetUpdater().refreshAll() },
            copyAddress = { email ->
                withContext(Dispatchers.Main) {
                    copyToClipboard(context, email)
                }
            },
            showToast = { messageRes ->
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        context.getString(messageRes),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            },
        )
    }
}

internal suspend fun performCopyMaskAction(
    maskId: String,
    loadShownMask: suspend (String) -> FastMaskWidgetMaskItem?,
    refreshAll: suspend () -> Unit,
    copyAddress: suspend (String) -> Boolean,
    showToast: suspend (Int) -> Unit,
) {
    val mask = loadShownMask(maskId)
    if (mask == null) {
        refreshAll()
        showToast(R.string.widget_mask_unavailable_toast)
        return
    }

    val copied = copyAddress(mask.email)
    val messageRes = if (copied) {
        R.string.widget_copied_toast
    } else {
        R.string.widget_copy_failed_toast
    }
    showToast(messageRes)
}

/**
 * Refreshes masks from the server when signed in, unlocked, and opted in, surfacing
 * inline loading and error state on the expanded widget while keeping cached masks readable.
 */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entry = widgetEntryPoint(context)
        val updater = entry.widgetUpdater()
        performRefreshWidgetAction(
            mayRefresh = {
                val locked = runSuspendCatching { entry.appLockStore().lockAtLaunch() }.getOrElse { true }
                val session = runSuspendCatching { entry.sessionRepository().current() }
                    .getOrElse { Session.SIGNED_OUT }
                val optedIn = runSuspendCatching { entry.widgetSetting().showAddresses.first() }
                    .getOrDefault(false)
                widgetMayShowAddresses(locked = locked, session = session, optedIn = optedIn)
            },
            tryBeginRefresh = updater::tryBeginRefresh,
            fetchMasks = { entry.maskedEmailRepository().getMaskedEmails() },
            finishSuccess = updater::finishRefreshSuccess,
            finishFailure = updater::finishRefreshFailure,
            finishCancelled = updater::finishRefreshCancelled,
            clearErrorAndRefresh = {
                updater.clearError()
                updater.refreshAll()
            },
        )
    }
}

internal suspend fun performRefreshWidgetAction(
    mayRefresh: suspend () -> Boolean,
    tryBeginRefresh: suspend () -> Boolean,
    fetchMasks: suspend () -> Result<*>,
    finishSuccess: suspend () -> Unit,
    finishFailure: suspend (WidgetRefreshError) -> Unit,
    finishCancelled: suspend () -> Unit,
    clearErrorAndRefresh: suspend () -> Unit,
) {
    if (!mayRefresh()) {
        clearErrorAndRefresh()
        return
    }
    if (!tryBeginRefresh()) return

    var completed = false
    try {
        val result = runSuspendCatching { fetchMasks() }
            .fold(
                onSuccess = { it },
                onFailure = { Result.failure<Any?>(it) },
            )
        if (!mayRefresh()) {
            completed = true
            finishSuccess()
            return
        }
        completed = true
        result.fold(
            onSuccess = { finishSuccess() },
            onFailure = { error -> finishFailure(classifyWidgetRefreshError(error)) },
        )
    } catch (cancel: CancellationException) {
        if (!completed) {
            withContext(NonCancellable) {
                finishCancelled()
            }
        }
        throw cancel
    }
}
