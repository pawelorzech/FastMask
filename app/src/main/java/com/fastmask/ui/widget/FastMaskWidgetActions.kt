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
import kotlinx.coroutines.Dispatchers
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

        val state = entry.widgetStateLoader().loadState()
        val mask = (state as? FastMaskWidgetState.Populated)?.masks?.firstOrNull { it.id == maskId }
        if (mask == null) {
            entry.widgetUpdater().refreshAll()
            return
        }

        val copied = withContext(Dispatchers.Main) {
            copyToClipboard(context, mask.email)
        }
        if (copied) {
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    context,
                    context.getString(R.string.widget_copied_toast),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
}

/**
 * Refreshes masks from the server when signed in and unlocked, then updates all
 * widget instances (falling back cleanly to the offline cache when offline).
 */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entry = widgetEntryPoint(context)
        val locked = runSuspendCatching { entry.appLockStore().lockAtLaunch() }.getOrElse { true }
        val session = runSuspendCatching { entry.sessionRepository().current() }
            .getOrElse { Session.SIGNED_OUT }
        if (!locked && session == Session.ACCOUNT) {
            runSuspendCatching { entry.maskedEmailRepository().getMaskedEmails() }
        }
        entry.widgetUpdater().refreshAll()
    }
}
