package com.fastmask.core.platform

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationPermissionsTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `openNotificationChannelSettings launches channel settings and falls back to app notification settings`() {
        val launched = mutableListOf<Intent>()
        val context = RecordingContext(app) { intent -> launched.add(intent) }

        assertTrue(openNotificationChannelSettings(context, "test_channel"))
        assertEquals(1, launched.size)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, launched.single().action)
        assertEquals(app.packageName, launched.single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
        assertEquals("test_channel", launched.single().getStringExtra(Settings.EXTRA_CHANNEL_ID))

        val fallbackLaunched = mutableListOf<Intent>()
        val fallbackContext = RecordingContext(app) { intent ->
            fallbackLaunched.add(intent)
            if (intent.action == Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS) {
                throw ActivityNotFoundException("No channel settings handler")
            }
        }

        assertTrue(openNotificationChannelSettings(fallbackContext, "test_channel"))
        assertEquals(2, fallbackLaunched.size)
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, fallbackLaunched[0].action)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, fallbackLaunched[1].action)
    }

    @Test
    fun `openAppNotificationSettings launches app notification settings intent`() {
        val launched = mutableListOf<Intent>()
        val context = RecordingContext(app) { intent -> launched.add(intent) }

        assertTrue(openAppNotificationSettings(context))
        assertEquals(1, launched.size)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, launched.single().action)
        assertEquals(app.packageName, launched.single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `openAppNotificationSettings falls back to application details when notification settings fails`() {
        val launched = mutableListOf<Intent>()
        val context = RecordingContext(app) { intent ->
            launched.add(intent)
            if (intent.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                throw ActivityNotFoundException("No notification settings handler")
            }
        }

        assertTrue(openAppNotificationSettings(context))
        assertEquals(2, launched.size)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, launched[0].action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched[1].action)
        assertEquals(Uri.fromParts("package", app.packageName, null), launched[1].data)
    }

    @Test
    fun `openAppNotificationSettings returns false when both intents fail`() {
        val launched = mutableListOf<Intent>()
        val context = RecordingContext(app) { intent ->
            launched.add(intent)
            throw ActivityNotFoundException("No settings handler")
        }

        assertFalse(openAppNotificationSettings(context))
        assertEquals(2, launched.size)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `shouldShowNotificationRationale returns false below Android 13`() {
        val activity = Robolectric.buildActivity(RationaleTestActivity::class.java).setup().get()
        activity.rationaleResult = true

        assertFalse(shouldShowNotificationRationale(activity))
    }

    @Test
    fun `shouldShowNotificationRationale returns false for non-activity contexts on Android 13+`() {
        assertFalse(shouldShowNotificationRationale(app))
        assertFalse(shouldShowNotificationRationale(ContextWrapper(app)))
    }

    @Test
    fun `shouldShowNotificationRationale delegates through ContextWrapper to Activity on Android 13+`() {
        val activity = Robolectric.buildActivity(RationaleTestActivity::class.java).setup().get()
        val wrapped = ContextWrapper(ContextWrapper(activity))

        activity.rationaleResult = false
        assertFalse(shouldShowNotificationRationale(activity))
        assertFalse(shouldShowNotificationRationale(wrapped))

        activity.rationaleResult = true
        assertTrue(shouldShowNotificationRationale(activity))
        assertTrue(shouldShowNotificationRationale(wrapped))
    }

    @Test
    fun `pure canPostNotification enforces notificationsEnabled and Android 13 permission`() {
        assertTrue(canPostNotification(sdkInt = 32, notificationsEnabled = true, postPermissionGranted = false))
        assertFalse(canPostNotification(sdkInt = 32, notificationsEnabled = false, postPermissionGranted = true))

        assertFalse(canPostNotification(sdkInt = 33, notificationsEnabled = true, postPermissionGranted = false))
        assertTrue(canPostNotification(sdkInt = 33, notificationsEnabled = true, postPermissionGranted = true))
        assertFalse(canPostNotification(sdkInt = 33, notificationsEnabled = false, postPermissionGranted = true))

        assertFalse(canPostNotification(sdkInt = 36, notificationsEnabled = true, postPermissionGranted = false))
        assertTrue(canPostNotification(sdkInt = 36, notificationsEnabled = true, postPermissionGranted = true))
        assertFalse(canPostNotification(sdkInt = 36, notificationsEnabled = false, postPermissionGranted = true))
    }

    @Test
    fun `android canPostNotification checks permission and app toggle on Android 13+`() {
        val systemManager = app.getSystemService(NotificationManager::class.java)!!
        val compatManager = NotificationManagerCompat.from(app)

        assertFalse(canPostNotification(app, compatManager))

        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(canPostNotification(app, compatManager))

        shadowOf(systemManager).setNotificationsEnabled(false)
        assertFalse(canPostNotification(app, compatManager))
    }

    @Test
    fun `android canPostNotification returns false when target channel has IMPORTANCE_NONE`() {
        val systemManager = app.getSystemService(NotificationManager::class.java)!!
        val compatManager = NotificationManagerCompat.from(app)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        assertTrue(canPostNotification(app, compatManager, channelId = "test_channel"))

        systemManager.createNotificationChannel(
            NotificationChannel("test_channel", "Test", NotificationManager.IMPORTANCE_NONE),
        )
        assertFalse(canPostNotification(app, compatManager, channelId = "test_channel"))
        assertTrue(canPostNotification(app, compatManager))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.S_V2])
    fun `android canPostNotification ignores POST_NOTIFICATIONS below Android 13`() {
        val systemManager = app.getSystemService(NotificationManager::class.java)!!
        val compatManager = NotificationManagerCompat.from(app)

        assertTrue(canPostNotification(app, compatManager))

        shadowOf(systemManager).setNotificationsEnabled(false)
        assertFalse(canPostNotification(app, compatManager))
    }

    private class RecordingContext(
        base: Context,
        private val onStartActivity: (Intent) -> Unit,
    ) : ContextWrapper(base) {
        override fun startActivity(intent: Intent) {
            onStartActivity(intent)
        }
    }

    private class RationaleTestActivity : Activity() {
        var rationaleResult: Boolean = false

        override fun shouldShowRequestPermissionRationale(permission: String): Boolean =
            permission == Manifest.permission.POST_NOTIFICATIONS && rationaleResult
    }
}
