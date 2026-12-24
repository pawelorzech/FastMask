package com.fastmask.data.local

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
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
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class SystemNotificationStatusProviderTest {

    private lateinit var app: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var provider: SystemNotificationStatusProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = app.getSystemService(NotificationManager::class.java)!!
        provider = SystemNotificationStatusProvider(app)
    }

    @Test
    fun `missing watch channel treats watchChannelEnabled as true`() {
        val status = provider.currentStatus()

        assertTrue(status.canPost)
        assertTrue(status.watchChannelEnabled)
        assertTrue(status.canPostWatchAlerts)
    }

    @Test
    fun `IMPORTANCE_NONE on watch channel disables watch alerts while keeping Quick Mask canPost true`() {
        notificationManager.createNotificationChannel(
            NotificationChannel(
                WATCH_ACTIVITY_CHANNEL_ID,
                "Watched mask alerts",
                NotificationManager.IMPORTANCE_NONE,
            ),
        )

        val status = provider.currentStatus()

        assertTrue("App-level Quick Mask canPost must stay isolated", status.canPost)
        assertFalse(status.watchChannelEnabled)
        assertFalse(status.canPostWatchAlerts)
    }

    @Test
    fun `IMPORTANCE_HIGH on watch channel keeps watchChannelEnabled and canPostWatchAlerts true`() {
        notificationManager.createNotificationChannel(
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
