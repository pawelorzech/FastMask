package com.fastmask.watch

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.QuickMaskPolicy
import com.fastmask.quickmask.createOpenDetailPendingIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

internal const val WATCH_ACTIVITY_CHANNEL_ID: String = "watched_mask_activity"
internal const val EXTRA_WATCH_MASK_ID: String = "com.fastmask.extra.WATCH_MASK_ID"
internal const val EXTRA_WATCH_OWNER: String = "com.fastmask.extra.WATCH_OWNER"
internal const val EXTRA_WATCH_DISABLE_NONCE: String = "com.fastmask.extra.WATCH_DISABLE_NONCE"

/**
 * Returns `false` when the dedicated watch activity channel exists and has been muted
 * (`IMPORTANCE_NONE`) by the user. A not-yet-created channel is treated as enabled so
 * fresh installs are not flagged as muted before the first alert creates the channel.
 */
internal fun isWatchChannelEnabled(context: Context): Boolean {
    val systemManager = context.getSystemService(NotificationManager::class.java) ?: return true
    val channel = systemManager.getNotificationChannel(WATCH_ACTIVITY_CHANNEL_ID) ?: return true
    return channel.importance != NotificationManager.IMPORTANCE_NONE
}

private const val WATCH_NOTIFICATION_ID_BASE: Int = 2_100_000_000
private const val WATCH_DISABLE_REQUEST_CODE_BASE: Int = 2_120_000_000
private const val WATCH_ID_SPAN: Int = 20_000_000
private const val DISABLE_PENDING_TIMEOUT_MS: Long = 30_000L

internal fun watchNotificationId(maskId: String): Int =
    WATCH_NOTIFICATION_ID_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % WATCH_ID_SPAN

internal fun watchDisableRequestCode(maskId: String, accountOwner: String? = null): Int {
    val key = if (accountOwner.isNullOrBlank()) maskId else "$accountOwner:$maskId"
    return WATCH_DISABLE_REQUEST_CODE_BASE + (key.hashCode() and 0x3FFF_FFFF) % WATCH_ID_SPAN
}

/**
 * Posts privacy-safe local activity alerts for watched masks on the dedicated
 * [WATCH_ACTIVITY_CHANNEL_ID] channel.
 *
 * Raw masked email addresses are never placed in notification copy or lock-screen previews.
 * When App Lock is enabled, only generic copy is shown, direct background actions are omitted,
 * and tapping opens FastMask behind `AppLockGate` via the existing nonce-verified detail handoff.
 */
@Singleton
class WatchedMaskNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val nonceStore: QuickMaskNonceStore,
    private val disableTokenStore: WatchDisableTokenStore,
) : WatchedMaskAlertNotifier {

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showActivityAlert(
        mask: MaskedEmail,
        appLockEnabled: Boolean,
        accountOwner: String?,
    ): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!canPost(manager)) return false

        ensureChannel()

        val title = context.getString(R.string.watch_alert_title)
        val body = notificationBody(mask = mask, appLockEnabled = appLockEnabled)
        val openIntent = createOpenDetailPendingIntent(context, mask.id, nonceStore.issue())

        val builder = NotificationCompat.Builder(context, WATCH_ACTIVITY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.quick_mask_open),
                openIntent,
            )

        if (mask.isActive && !appLockEnabled && !accountOwner.isNullOrBlank()) {
            val disableNonce = disableTokenStore.issue(maskId = mask.id, owner = accountOwner)
            builder.addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.watch_alert_action_disable),
                createDisablePendingIntent(context, mask.id, accountOwner, disableNonce),
            )
        }

        manager.notify(accountOwner, watchNotificationId(mask.id), builder.build())
        return true
    }

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showDisablePending(maskId: String, accountOwner: String?) {
        val manager = NotificationManagerCompat.from(context)
        if (!canPost(manager)) return

        ensureChannel()

        val openIntent = createOpenDetailPendingIntent(context, maskId, nonceStore.issue())
        val notification = NotificationCompat.Builder(context, WATCH_ACTIVITY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(context.getString(R.string.watch_disable_pending_title))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setOngoing(true)
            .setTimeoutAfter(DISABLE_PENDING_TIMEOUT_MS)
            .setProgress(0, 0, true)
            .setContentIntent(openIntent)
            .build()

        manager.notify(accountOwner, watchNotificationId(maskId), notification)
    }

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showDisableFailure(
        maskId: String,
        accountOwner: String,
        unconfirmed: Boolean,
    ) {
        val manager = NotificationManagerCompat.from(context)
        if (!canPost(manager)) return

        ensureChannel()

        val title = context.getString(
            if (unconfirmed) R.string.watch_disable_unconfirmed_title else R.string.watch_disable_failed_title,
        )
        val body = context.getString(
            if (unconfirmed) R.string.watch_disable_unconfirmed_body else R.string.watch_disable_failed_body,
        )
        val openIntent = createOpenDetailPendingIntent(context, maskId, nonceStore.issue())
        val retryNonce = disableTokenStore.issue(maskId = maskId, owner = accountOwner)
        val retryIntent = createDisablePendingIntent(context, maskId, accountOwner, retryNonce)

        val notification = NotificationCompat.Builder(context, WATCH_ACTIVITY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(title)
            .setContentText(body)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.error_retry),
                retryIntent,
            )
            .addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.quick_mask_open),
                openIntent,
            )
            .build()

        manager.notify(accountOwner, watchNotificationId(maskId), notification)
    }

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showDisableRequiresUnlock(maskId: String, accountOwner: String?) {
        val manager = NotificationManagerCompat.from(context)
        if (!canPost(manager)) return

        ensureChannel()

        val openIntent = createOpenDetailPendingIntent(context, maskId, nonceStore.issue())
        val notification = NotificationCompat.Builder(context, WATCH_ACTIVITY_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(context.getString(R.string.watch_disable_locked_title))
            .setContentText(context.getString(R.string.watch_alert_body_locked))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.quick_mask_open),
                openIntent,
            )
            .build()

        manager.notify(accountOwner, watchNotificationId(maskId), notification)
    }

    override fun cancelAlert(maskId: String, accountOwner: String?) {
        NotificationManagerCompat.from(context).cancel(accountOwner, watchNotificationId(maskId))
    }

    override fun cancelAllAlerts() {
        disableTokenStore.revokeAll()
        val systemManager = context.getSystemService(NotificationManager::class.java) ?: return
        val compatManager = NotificationManagerCompat.from(context)
        val active = runCatching { systemManager.activeNotifications }.getOrNull() ?: return
        for (sbn in active) {
            val isWatchChannel = sbn.notification?.channelId == WATCH_ACTIVITY_CHANNEL_ID
            val isWatchIdRange = sbn.id in WATCH_NOTIFICATION_ID_BASE until (WATCH_NOTIFICATION_ID_BASE + WATCH_ID_SPAN)
            if (isWatchChannel || isWatchIdRange) {
                compatManager.cancel(sbn.tag, sbn.id)
            }
        }
    }

    internal fun notificationBody(mask: MaskedEmail, appLockEnabled: Boolean): String {
        if (appLockEnabled) {
            return context.getString(R.string.watch_alert_body_locked)
        }
        val label = safeNotificationLabel(mask)
        return if (label != null) {
            context.getString(R.string.watch_alert_body_labeled, label)
        } else {
            context.getString(R.string.watch_alert_body_locked)
        }
    }

    internal fun canPost(): Boolean = canPost(NotificationManagerCompat.from(context))

    private fun canPost(manager: NotificationManagerCompat): Boolean {
        val postPermissionGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        val appCanPost = QuickMaskPolicy.canPostNotification(
            sdkInt = Build.VERSION.SDK_INT,
            notificationsEnabled = manager.areNotificationsEnabled(),
            postPermissionGranted = postPermissionGranted,
        )
        if (!appCanPost) return false
        return isWatchChannelEnabled(context)
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            WATCH_ACTIVITY_CHANNEL_ID,
            context.getString(R.string.watch_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.watch_channel_description)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        /**
         * Returns a privacy-safe label (domain or description) for unlocked notifications,
         * explicitly excluding any value that contains the raw masked email address.
         */
        internal fun safeNotificationLabel(mask: MaskedEmail): String? {
            val rawEmail = mask.email.trim()
            val candidates = listOf(mask.siteHost, mask.description)
            return candidates.firstNotNullOfOrNull { candidate ->
                val trimmed = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: return@firstNotNullOfOrNull null
                if (rawEmail.isNotEmpty() && trimmed.contains(rawEmail, ignoreCase = true)) {
                    null
                } else {
                    trimmed
                }
            }
        }

        internal fun createDisablePendingIntent(
            context: Context,
            maskId: String,
            accountOwner: String,
            nonce: String,
        ): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                watchDisableRequestCode(maskId, accountOwner),
                Intent(context, WatchedMaskDisableReceiver::class.java)
                    .setData(
                        Uri.Builder()
                            .scheme("fastmask")
                            .authority("watch-disable")
                            .appendPath(accountOwner)
                            .appendPath(maskId)
                            .build(),
                    )
                    .putExtra(EXTRA_WATCH_MASK_ID, maskId)
                    .putExtra(EXTRA_WATCH_OWNER, accountOwner)
                    .putExtra(EXTRA_WATCH_DISABLE_NONCE, nonce),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
