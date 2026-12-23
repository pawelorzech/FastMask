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

private const val WATCH_NOTIFICATION_ID_BASE: Int = 2_100_000_000
private const val WATCH_DISABLE_REQUEST_CODE_BASE: Int = 2_120_000_000
private const val WATCH_ID_SPAN: Int = 20_000_000

internal fun watchNotificationId(maskId: String): Int =
    WATCH_NOTIFICATION_ID_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % WATCH_ID_SPAN

internal fun watchDisableRequestCode(maskId: String): Int =
    WATCH_DISABLE_REQUEST_CODE_BASE + (maskId.hashCode() and 0x3FFF_FFFF) % WATCH_ID_SPAN

/**
 * Posts privacy-safe local activity alerts for watched masks on the dedicated
 * [WATCH_ACTIVITY_CHANNEL_ID] channel.
 *
 * Raw masked email addresses are never placed in notification copy or lock-screen previews.
 * When App Lock is enabled, only generic copy is shown and tapping opens FastMask behind
 * `AppLockGate` via the existing nonce-verified detail handoff.
 */
@Singleton
class WatchedMaskNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val nonceStore: QuickMaskNonceStore,
) : WatchedMaskAlertNotifier {

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showActivityAlert(mask: MaskedEmail, appLockEnabled: Boolean): Boolean {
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

        if (mask.isActive) {
            builder.addAction(
                R.drawable.ic_quick_mask,
                context.getString(R.string.watch_alert_action_disable),
                createDisablePendingIntent(context, mask.id),
            )
        }

        manager.notify(watchNotificationId(mask.id), builder.build())
        return true
    }

    override fun cancelAlert(maskId: String) {
        NotificationManagerCompat.from(context).cancel(watchNotificationId(maskId))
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

    private fun canPost(manager: NotificationManagerCompat): Boolean {
        val postPermissionGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        return QuickMaskPolicy.canPostNotification(
            sdkInt = Build.VERSION.SDK_INT,
            notificationsEnabled = manager.areNotificationsEnabled(),
            postPermissionGranted = postPermissionGranted,
        )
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

        internal fun createDisablePendingIntent(context: Context, maskId: String): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                watchDisableRequestCode(maskId),
                Intent(context, WatchedMaskDisableReceiver::class.java)
                    .setData(Uri.Builder().scheme("fastmask").authority("watch-disable").appendPath(maskId).build())
                    .putExtra(EXTRA_WATCH_MASK_ID, maskId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }
}
