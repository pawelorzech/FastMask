package com.fastmask.quickmask

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.fastmask.R
import com.fastmask.core.platform.canPostNotification
import com.fastmask.domain.repository.QuickMaskNotificationCleaner
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Longer than OkHttp's connect and read timeouts together. */
internal const val CREATING_TIMEOUT_MS = 90_000L

/**
 * [UNCONFIRMED]: the 8s window ran out before the server answered, so the mask
 * may well be gone already; it must not be reported as a plain failure.
 */
enum class UndoOutcome { DONE, FAILED, UNCONFIRMED }

/**
 * [UNCONFIRMED]: the 8s window ran out before the server answered, so the label
 * update may still have landed on Fastmail.
 */
enum class LabelOutcome { SAVED, FAILED, UNCONFIRMED }

/**
 * Recovery action offered on a Quick Mask failure notification alongside tapping
 * the notification body (which always opens FastMask behind AppLockGate).
 */
enum class FailureRecovery { RETRY, SIGN_IN, OPEN_APP }

private const val UNDO_TIMEOUT_MS = 10 * 60 * 1000L

@Singleton
class QuickMaskNotifier internal constructor(
    private val context: Context,
    private val nonceStore: QuickMaskNonceStore,
    private val processNonce: String = QuickMaskProcessSession.nonce,
) : QuickMaskNotificationCleaner {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        nonceStore: QuickMaskNonceStore,
    ) : this(
        context = context,
        nonceStore = nonceStore,
        processNonce = QuickMaskProcessSession.nonce,
    )

    internal constructor(
        context: Context,
    ) : this(
        context = context,
        nonceStore = QuickMaskHandoffNonces,
        processNonce = QuickMaskProcessSession.nonce,
    )

    // Posted from the runner's IO scope and from Main; the stale-channel cleanup is idempotent, so a benign double run is fine.
    @Volatile
    private var channelReady = false

    private data class CreatedNotificationOwner(
        val accountGeneration: Long,
        val processNonce: String,
    )

    private val activeCreatedIdsLock = Any()
    private val activeCreatedNotifications = mutableMapOf<Int, CreatedNotificationOwner>()

    private fun trackCreatedNotification(notificationId: Int, accountGeneration: Long) {
        synchronized(activeCreatedIdsLock) {
            activeCreatedNotifications[notificationId] = CreatedNotificationOwner(
                accountGeneration = accountGeneration,
                processNonce = processNonce,
            )
        }
    }

    private fun untrackCreatedNotificationId(notificationId: Int) {
        synchronized(activeCreatedIdsLock) {
            activeCreatedNotifications.remove(notificationId)
        }
    }

    /**
     * @param copied whether the address actually reached the clipboard. The
     *   notification (and its Toast fallback) only claims "copied" when it did;
     *   otherwise it says just that the mask exists, so it never lies about
     *   where the address went.
     * @param accountGeneration generation of the account that created this mask,
     *   attached to background Undo and Label intents so stale actions after an
     *   account switch fail closed.
     * @param allowBackgroundActions false when App Lock is armed; omits direct
     *   background Label and Undo actions and keeps only Open behind `AppLockGate`.
     */
    fun showCreated(
        id: String,
        copied: Boolean,
        accountGeneration: Long = 0L,
        allowBackgroundActions: Boolean = true,
    ): Boolean {
        // Same neutral wording as the notification, and for the same reason: a
        // Toast is drawn over whatever is on screen, so spelling the address out
        // there would undo the decision to keep it off the display entirely. The
        // address is on the clipboard — that is where the user picks it up.
        val title = context.getString(R.string.quick_mask_created_title)
        val body = if (copied) context.getString(R.string.quick_mask_created_body) else null
        val notificationId = createdNotificationId(id)
        trackCreatedNotification(notificationId, accountGeneration)
        val posted = postOrToast(notificationId, fallbackMessage = body ?: title) {
            val openPendingIntent = createOpenDetailPendingIntent(context, id, nonceStore.issue())
            val builder = notification(title = title, text = body, contentIntent = openPendingIntent)
                // Undo destroys the mask for good, so it must not stay reachable once the mask may be in use.
                .setTimeoutAfter(UNDO_TIMEOUT_MS)
            if (allowBackgroundActions) {
                builder.addAction(
                    labelAction(id = id, copied = copied, accountGeneration = accountGeneration),
                )
            }
            builder.addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.quick_mask_open),
                openPendingIntent,
            )
            if (allowBackgroundActions) {
                builder.addAction(
                    R.drawable.ic_quick_mask,
                    context.getString(R.string.quick_mask_undo),
                    createUndoPendingIntent(
                        context = context,
                        maskId = id,
                        accountGeneration = accountGeneration,
                        processNonce = processNonce,
                    ),
                )
            }
            builder.build()
        }
        if (!posted) {
            untrackCreatedNotificationId(notificationId)
        }
        return posted
    }

    /**
     * Replaces this mask's notification after an inline label attempt so
     * SystemUI clears the `RemoteInput` progress spinner and reports the
     * outcome without ever exposing the masked email address.
     */
    fun showLabelResult(
        id: String,
        outcome: LabelOutcome,
        copied: Boolean,
        accountGeneration: Long = 0L,
        allowBackgroundActions: Boolean = true,
    ) {
        val title = when (outcome) {
            LabelOutcome.SAVED -> context.getString(R.string.quick_mask_label_saved_title)
            LabelOutcome.FAILED,
            LabelOutcome.UNCONFIRMED -> context.getString(R.string.quick_mask_created_title)
        }
        val body = context.getString(
            when (outcome) {
                LabelOutcome.SAVED -> R.string.quick_mask_label_saved_body
                LabelOutcome.FAILED -> R.string.quick_mask_label_failed
                LabelOutcome.UNCONFIRMED -> R.string.quick_mask_label_unconfirmed
            },
        )
        val notificationId = createdNotificationId(id)
        trackCreatedNotification(notificationId, accountGeneration)
        val posted = postOrToast(notificationId, fallbackMessage = body) {
            val openPendingIntent = createOpenDetailPendingIntent(context, id, nonceStore.issue())
            val builder = notification(title = title, text = body, contentIntent = openPendingIntent)
                // Undo destroys the mask for good, so it must not stay reachable once the mask may be in use.
                .setTimeoutAfter(UNDO_TIMEOUT_MS)
            if (allowBackgroundActions) {
                builder.addAction(
                    labelAction(id = id, copied = copied, accountGeneration = accountGeneration),
                )
            }
            builder.addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.quick_mask_open),
                openPendingIntent,
            )
            if (allowBackgroundActions) {
                builder.addAction(
                    R.drawable.ic_quick_mask,
                    context.getString(R.string.quick_mask_undo),
                    createUndoPendingIntent(
                        context = context,
                        maskId = id,
                        accountGeneration = accountGeneration,
                        processNonce = processNonce,
                    ),
                )
            }
            builder.build()
        }
        if (!posted) {
            untrackCreatedNotificationId(notificationId)
        }
    }

    private fun labelAction(
        id: String,
        copied: Boolean,
        accountGeneration: Long,
    ): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(KEY_QUICK_MASK_LABEL_TEXT)
            .setLabel(context.getString(R.string.quick_mask_label_hint))
            .build()
        return NotificationCompat.Action.Builder(
            R.drawable.ic_quick_mask,
            context.getString(R.string.quick_mask_label),
            createLabelPendingIntent(
                context = context,
                maskId = id,
                copied = copied,
                accountGeneration = accountGeneration,
                processNonce = processNonce,
            ),
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(false)
            .build()
    }

    /**
     * Posts a silent, ongoing, indeterminate progress notification on its own
     * slot while background Quick Mask creation is in flight. When notifications
     * are unavailable and [fallbackToToast] is true (shortcut / widget launches),
     * displays a short progress toast so the tap still gives visible feedback.
     */
    @android.annotation.SuppressLint("MissingPermission") // guarded by canPostNotification()
    fun showCreating(fallbackToToast: Boolean = false): Boolean {
        val title = context.getString(R.string.quick_mask_creating_title)
        val manager = NotificationManagerCompat.from(context)
        if (!canPostNotification(context, manager)) {
            if (fallbackToToast) {
                showToast(title)
            }
            return false
        }

        ensureChannel()
        val progressNotification = notification(title = title, text = null)
            .setAutoCancel(false)
            .setOngoing(true)
            // The process can die mid-request; an ongoing notification cannot be swiped away.
            .setTimeoutAfter(CREATING_TIMEOUT_MS)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setProgress(0, 0, true)
            .build()
        manager.notify(QuickMaskSlot.CREATING.notificationId, progressNotification)
        return true
    }

    /** Clears the in-flight progress notification once creation settles or cancels. */
    fun cancelCreating() {
        NotificationManagerCompat.from(context).cancel(QuickMaskSlot.CREATING.notificationId)
    }

    fun showFailure(
        @StringRes messageRes: Int,
        recovery: FailureRecovery = FailureRecovery.OPEN_APP,
    ) {
        val message = context.getString(messageRes)
        postOrToast(QuickMaskSlot.FAILURE.notificationId, fallbackMessage = message) {
            val openPendingIntent = when (recovery) {
                FailureRecovery.SIGN_IN -> createOpenSignInPendingIntent(
                    context = context,
                    slot = QuickMaskSlot.FAILURE,
                    nonce = nonceStore.issue(),
                )
                FailureRecovery.RETRY,
                FailureRecovery.OPEN_APP -> createAppPendingIntent(context, QuickMaskSlot.FAILURE)
            }
            val builder = notification(
                title = context.getString(R.string.app_name),
                text = message,
                contentIntent = openPendingIntent,
            )
            when (recovery) {
                FailureRecovery.RETRY -> builder.addAction(
                    R.drawable.ic_quick_mask,
                    context.getString(R.string.error_retry),
                    createRetryPendingIntent(context),
                )
                FailureRecovery.SIGN_IN -> builder.addAction(
                    R.drawable.ic_quick_mask,
                    context.getString(R.string.quick_mask_sign_in),
                    openPendingIntent,
                )
                FailureRecovery.OPEN_APP -> builder.addAction(
                    R.drawable.ic_quick_mask,
                    context.getString(R.string.quick_mask_open),
                    openPendingIntent,
                )
            }
            builder.build()
        }
    }

    /** Dismisses the active failure notification (e.g. when the user taps Retry). */
    internal fun cancelFailure() {
        NotificationManagerCompat.from(context).cancel(QuickMaskSlot.FAILURE.notificationId)
    }

    /** Dismisses only this mask's "Mask created" notification. */
    internal fun cancelCreated(maskId: String) {
        val notificationId = createdNotificationId(maskId)
        untrackCreatedNotificationId(notificationId)
        NotificationManagerCompat.from(context).cancel(notificationId)
    }

    /**
     * Dismisses [maskId]'s notification only if it is currently owned by the exact
     * ([accountGeneration], [processNonce]) pair. Prevents a stale broadcast from
     * dismissing a newer account's notification when mask IDs (or hashes) recycle.
     */
    internal fun cancelCreatedIfOwned(
        maskId: String,
        accountGeneration: Long,
        processNonce: String,
    ): Boolean {
        val notificationId = createdNotificationId(maskId)
        val expectedOwner = CreatedNotificationOwner(
            accountGeneration = accountGeneration,
            processNonce = processNonce,
        )
        val owned = synchronized(activeCreatedIdsLock) {
            if (activeCreatedNotifications[notificationId] == expectedOwner) {
                activeCreatedNotifications.remove(notificationId)
                true
            } else {
                false
            }
        }
        if (owned) {
            NotificationManagerCompat.from(context).cancel(notificationId)
        }
        return owned
    }

    /**
     * Dismisses all active Quick Mask notifications (tracked per-mask notifications,
     * fixed progress/failure/undo-result slots, and any active notifications on Quick
     * Mask channels or created-id range that survived a process restart).
     */
    override fun cancelAll() {
        val compatManager = NotificationManagerCompat.from(context)
        val trackedIds = synchronized(activeCreatedIdsLock) {
            val snapshot = activeCreatedNotifications.keys.toList()
            activeCreatedNotifications.clear()
            snapshot
        }
        trackedIds.forEach { compatManager.cancel(it) }
        compatManager.cancel(QuickMaskSlot.CREATING.notificationId)
        compatManager.cancel(QuickMaskSlot.FAILURE.notificationId)
        compatManager.cancel(QuickMaskSlot.UNDO_RESULT.notificationId)

        val systemManager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = runCatching { systemManager.activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            val channelId = sbn.notification?.channelId
            val isQuickMaskChannel = channelId == QuickMaskChannel.id || channelId in QuickMaskChannel.staleIds
            val isCreatedIdRange = sbn.id in CREATED_ID_BASE until (CREATED_ID_BASE + CREATED_ID_SPAN)
            if (isQuickMaskChannel || isCreatedIdRange) {
                compatManager.cancel(sbn.tag, sbn.id)
            }
        }
    }

    /**
     * A notification is visible wherever the user is looking, so it is the
     * default for BOTH outcomes; a Toast is drawn UNDER the notification
     * shade's blur — exactly where the user stands when they tap Undo — and
     * survives only as the fallback for a user who has denied notifications.
     */
    fun showUndoResult(outcome: UndoOutcome) {
        val message = context.getString(
            when (outcome) {
                UndoOutcome.DONE -> R.string.quick_mask_undone
                UndoOutcome.FAILED -> R.string.quick_mask_undo_failed
                UndoOutcome.UNCONFIRMED -> R.string.quick_mask_undo_unconfirmed
            },
        )
        postOrToast(QuickMaskSlot.UNDO_RESULT.notificationId, fallbackMessage = message) {
            // The failure text tells the user to open FastMask and try again;
            // without a contentIntent, tapping the notification that says so did
            // nothing. Both outcomes get it — after a successful undo the app is
            // still where the mask list is — and it opens the launcher intent, so
            // the biometric gate stays in the path.
            notification(
                title = context.getString(R.string.app_name),
                text = message,
                contentIntent = createAppPendingIntent(context, QuickMaskSlot.UNDO_RESULT),
            ).build()
        }
    }

    /**
     * Release builds mark the app FLAG_SECURE; showing the masked address on the
     * lock screen would punch a privacy hole straight through that. Two
     * independent measures, because either one alone leaks:
     *
     * - The address is NOT in any notification. VISIBILITY_PRIVATE does not
     *   redact by default — SystemUI only redacts once the user has turned off
     *   "Show sensitive content on the lock screen"
     *   (Settings.Secure LOCK_SCREEN_ALLOW_PRIVATE_NOTIFICATIONS, which defaults
     *   to 1), so on a stock device the text would simply be readable by anyone
     *   standing next to the phone.
     * - VISIBILITY_SECRET (mirrored on the channel) keeps the notification off
     *   the lock screen entirely.
     *
     * The address is on the clipboard, and the app itself — behind FLAG_SECURE
     * and the biometric gate — is where it can be read.
     */
    private fun notification(
        title: String,
        text: String?,
        contentIntent: PendingIntent? = null,
    ): NotificationCompat.Builder =
        NotificationCompat.Builder(context, QuickMaskChannel.id)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(title)
            .setContentText(text)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)

    // POST_NOTIFICATIONS may genuinely be missing on Android 13+, or notifications
    // switched off for the app; the user then gets the message via Toast.
    @android.annotation.SuppressLint("MissingPermission") // guarded by canPostNotification()
    private fun postOrToast(
        notificationId: Int,
        fallbackMessage: String,
        buildNotification: () -> Notification,
    ): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!canPostNotification(context, manager)) {
            showToast(fallbackMessage)
            return false
        }

        ensureChannel()
        manager.notify(notificationId, buildNotification())
        return true
    }

    private fun ensureChannel() {
        val deleteStale = !channelReady
        ensureQuickMaskNotificationChannel(context, deleteStale = deleteStale)
        channelReady = true
    }

    private fun showToast(message: String) {
        val handler = Handler(Looper.getMainLooper())
        handler.post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}

// createNotificationChannel is a no-op for an id the system already knows:
// importance, lockscreenVisibility and description are read once at creation,
// then owned by the user.
internal fun ensureQuickMaskNotificationChannel(
    context: Context,
    deleteStale: Boolean = true,
) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (deleteStale) {
        // Deleting an id the system does not know does nothing.
        QuickMaskChannel.staleIds
            .forEach { manager.deleteNotificationChannel(it) }
    }
    // Importance and lock-screen visibility are INDEPENDENT fields: a
    // heads-up banner is what the user sees on an unlocked phone, and
    // VISIBILITY_SECRET keeps the same notification off the lock screen.
    // At IMPORTANCE_DEFAULT the "Mask created" notification, and the Undo
    // that is the only way back from a mistaken mask, would never show.
    val channel = NotificationChannel(
        QuickMaskChannel.id,
        context.getString(R.string.quick_mask_channel_name),
        NotificationManager.IMPORTANCE_HIGH,
    ).apply {
        description = context.getString(R.string.quick_mask_channel_description)
        // Caps every notification on this channel, whatever the builder
        // asks for: nothing from quick-create reaches the lock screen.
        lockscreenVisibility = Notification.VISIBILITY_SECRET
    }
    manager.createNotificationChannel(channel)
}
