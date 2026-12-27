package com.fastmask.backup

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.fastmask.R
import com.fastmask.core.platform.canPostNotification
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.createOpenBackupRestorePendingIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

const val BACKUP_ALERTS_CHANNEL_ID: String = "backup_alerts"

private const val BACKUP_FAILURE_NOTIFICATION_ID: Int = 2_140_000_001

@Singleton
class AutoBackupNotifier @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val nonceStore: QuickMaskNonceStore,
) : AutoBackupAlertNotifier {

    @SuppressLint("MissingPermission") // guarded by canPost()
    override fun showBackupFailed(reason: AutoBackupFailureReason): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!canPost(manager)) return false

        ensureBackupAlertsNotificationChannel(context)

        val title = context.getString(R.string.auto_backup_failed_notification_title)
        val body = context.getString(
            when (reason) {
                AutoBackupFailureReason.FOLDER_PERMISSION_LOST ->
                    R.string.auto_backup_failed_notification_folder_body
                AutoBackupFailureReason.STORAGE_FULL ->
                    R.string.auto_backup_failed_notification_storage_body
                AutoBackupFailureReason.PASSPHRASE_MISSING ->
                    R.string.auto_backup_failed_notification_passphrase_body
                AutoBackupFailureReason.ENCRYPTION_FAILED,
                AutoBackupFailureReason.WRITE_FAILED ->
                    R.string.auto_backup_failed_notification_generic_body
            },
        )
        val openIntent = createOpenBackupRestorePendingIntent(context, nonceStore.issue())

        val notification = NotificationCompat.Builder(context, BACKUP_ALERTS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_quick_mask)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        manager.notify(BACKUP_FAILURE_NOTIFICATION_ID, notification)
        return true
    }

    override fun cancelFailureAlert() {
        NotificationManagerCompat.from(context).cancel(BACKUP_FAILURE_NOTIFICATION_ID)
    }

    private fun canPost(manager: NotificationManagerCompat): Boolean {
        if (!canPostNotification(context, manager)) return false
        val systemManager = context.getSystemService(NotificationManager::class.java)
        val channel = systemManager?.getNotificationChannel(BACKUP_ALERTS_CHANNEL_ID)
        return channel?.importance != NotificationManager.IMPORTANCE_NONE
    }
}

fun ensureBackupAlertsNotificationChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val channel = NotificationChannel(
        BACKUP_ALERTS_CHANNEL_ID,
        context.getString(R.string.backup_alerts_channel_name),
        NotificationManager.IMPORTANCE_HIGH,
    ).apply {
        description = context.getString(R.string.backup_alerts_channel_description)
        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
    }
    manager.createNotificationChannel(channel)
}
