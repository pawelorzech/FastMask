package com.fastmask.data.local

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import com.fastmask.quickmask.QuickMaskChannel
import com.fastmask.watch.WATCH_ACTIVITY_CHANNEL_ID
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemNotificationStatusProviderTest {

    private lateinit var app: Application
    private lateinit var manager: NotificationManager
    private lateinit var provider: SystemNotificationStatusProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        manager = app.getSystemService(NotificationManager::class.java)!!
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(manager).setNotificationsEnabled(true)
        manager.deleteNotificationChannel(QuickMaskChannel.id)
        manager.deleteNotificationChannel(WATCH_ACTIVITY_CHANNEL_ID)
        provider = SystemNotificationStatusProvider(app)
    }

    @Test
    fun `unregistered channels default to enabled when app permission is granted`() {
        val status = provider.currentStatus()

        assertTrue(status.canPost)
        assertTrue(status.quickMaskChannelEnabled)
        assertTrue(status.watchChannelEnabled)
        assertTrue(status.canPostWatchAlerts)
    }

    @Test
    fun `blocking Quick Mask channel is reported while app permission stays granted`() {
        manager.createNotificationChannel(
            NotificationChannel(QuickMaskChannel.id, "Quick Mask", NotificationManager.IMPORTANCE_NONE),
        )
        manager.createNotificationChannel(
            NotificationChannel(WATCH_ACTIVITY_CHANNEL_ID, "Watched alerts", NotificationManager.IMPORTANCE_HIGH),
        )

        val status = provider.currentStatus()

        assertTrue(status.canPost)
        assertFalse(status.quickMaskChannelEnabled)
        assertTrue(status.watchChannelEnabled)
        assertTrue(status.canPostWatchAlerts)
    }

    @Test
    fun `IMPORTANCE_NONE on watch channel disables watch alerts while keeping Quick Mask canPost true`() {
        manager.createNotificationChannel(
            NotificationChannel(QuickMaskChannel.id, "Quick Mask", NotificationManager.IMPORTANCE_HIGH),
        )
        manager.createNotificationChannel(
            NotificationChannel(WATCH_ACTIVITY_CHANNEL_ID, "Watched mask alerts", NotificationManager.IMPORTANCE_NONE),
        )

        val status = provider.currentStatus()

        assertTrue("App-level Quick Mask canPost must stay isolated", status.canPost)
        assertTrue(status.quickMaskChannelEnabled)
        assertFalse(status.watchChannelEnabled)
        assertFalse(status.canPostWatchAlerts)
    }

    @Test
    fun `blocking both channels is reported while app permission stays granted`() {
        manager.createNotificationChannel(
            NotificationChannel(QuickMaskChannel.id, "Quick Mask", NotificationManager.IMPORTANCE_NONE),
        )
        manager.createNotificationChannel(
            NotificationChannel(WATCH_ACTIVITY_CHANNEL_ID, "Watched alerts", NotificationManager.IMPORTANCE_NONE),
        )

        val status = provider.currentStatus()

        assertTrue(status.canPost)
        assertFalse(status.quickMaskChannelEnabled)
        assertFalse(status.watchChannelEnabled)
        assertFalse(status.canPostWatchAlerts)
    }

    @Test
    fun `IMPORTANCE_HIGH on watch channel keeps watchChannelEnabled and canPostWatchAlerts true`() {
        manager.createNotificationChannel(
            NotificationChannel(
                WATCH_ACTIVITY_CHANNEL_ID,
                "Watched mask alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )

        val status = provider.currentStatus()

        assertTrue(status.canPost)
        assertTrue(status.watchChannelEnabled)
        assertTrue(status.canPostWatchAlerts)
    }

    @Test
    fun `missing POST_NOTIFICATIONS sets both canPost and canPostWatchAlerts to false`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        val status = provider.currentStatus()

        assertFalse(status.canPost)
        assertTrue(status.watchChannelEnabled)
        assertFalse(status.canPostWatchAlerts)
    }
}
