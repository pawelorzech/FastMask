package com.fastmask.ui.widget

import android.content.Context
import android.widget.Toast
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.QuickMaskHandoffNonces
import com.fastmask.quickmask.createAppLaunchIntent
import com.fastmask.quickmask.createOpenDetailLaunchIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val PARAM_MASK_ID: ActionParameters.Key<String> = ActionParameters.Key("mask_id")

/**
 * Triggers Quick Mask creation via [com.fastmask.quickmask.QuickMaskRunner] so
 * signed-out, demo, and locked sessions follow the existing handoff rules.
 */
class CreateQuickMaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val entry = widgetEntryPoint(context)
        entry.quickMaskRunner().createFromWidget()
    }
}

/**
 * Copies a recent mask's address via [copyToClipboard] (which sets
 * `ClipDescription.EXTRA_IS_SENSITIVE` on Android 13+) without opening the app.
 *
 * Only the opaque [PARAM_MASK_ID] travels in the action parameters; the address
 * is read from the encrypted offline cache after re-verifying [AppLockStore]
 * and [Session.ACCOUNT] so a stale widget can never bypass App Lock or sign-out.
 */
class CopyMaskAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val maskId = parameters[PARAM_MASK_ID]?.takeIf { it.isNotBlank() } ?: return
        val entry = widgetEntryPoint(context)

        val locked = runSuspendCatching { entry.appLockStore().lockAtLaunch() }.getOrElse { true }
        val session = runSuspendCatching { entry.sessionRepository().current() }
            .getOrElse { Session.SIGNED_OUT }
        if (locked || session != Session.ACCOUNT) {
            entry.widgetUpdater().refreshAll()
            return
        }

        val mask = runSuspendCatching {
            entry.maskedEmailRepository().cachedMaskedEmails()?.masks
                ?.firstOrNull { it.id == maskId && it.isActive }
        }.getOrNull() ?: run {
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
 * Opens [com.fastmask.MainActivity] directly to the selected mask's detail screen
 * using a one-time in-process nonce so it passes through `AppLockGate` safely.
 */
class OpenMaskDetailAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val maskId = parameters[PARAM_MASK_ID]?.takeIf { it.isNotBlank() }
        val intent = if (maskId != null) {
            val nonce = QuickMaskHandoffNonces.issue()
            createOpenDetailLaunchIntent(context, maskId, nonce)
        } else {
            createAppLaunchIntent(context)
        }
        withContext(Dispatchers.Main) {
            openExternalIntent(context, intent)
        }
    }
}

/**
 * Launches [com.fastmask.MainActivity] (through `AppLockGate` when locked, or
 * sign-in when signed out / demo).
 */
class OpenAppAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val intent = createAppLaunchIntent(context)
        withContext(Dispatchers.Main) {
            openExternalIntent(context, intent)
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
