package com.fastmask.watch

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.quickmask.EXTRA_QUICK_MASK_ID
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.testutil.mask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WatchedMaskNotifierTest {

    private lateinit var app: Application
    private lateinit var notifier: WatchedMaskNotifier
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifier = WatchedMaskNotifier(app, QuickMaskNonceStore())
        notificationManager = app.getSystemService(NotificationManager::class.java)!!
    }

    @Test
    fun `creates dedicated channel with VISIBILITY_SECRET and never leaks raw email address`() {
        val m = mask(
            id = "mask-1",
            email = "secret.alias.99@fastmail.com",
            forDomain = "shop.example.com",
            description = "Shopping account",
            state = EmailState.ENABLED,
        )

        assertTrue(notifier.showActivityAlert(m, appLockEnabled = false))

        val channel = notificationManager.getNotificationChannel(WATCH_ACTIVITY_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(Notification.VISIBILITY_SECRET, channel.lockscreenVisibility)

        val posted = shadowOf(notificationManager).allNotifications
        assertEquals(1, posted.size)
        val notification = posted.single()
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility)

        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Raw masked email must never appear in title", title.contains(m.email))
        assertFalse("Raw masked email must never appear in body", text.contains(m.email))
        assertTrue("Unlocked alert may include domain label", text.contains("shop.example.com"))
    }

    @Test
    fun `uses generic copy without domain or description when AppLock is enabled`() {
        val m = mask(
            id = "mask-2",
            email = "private.alias@fastmail.com",
            forDomain = "sensitive-bank.example",
            description = "Private banking",
            state = EmailState.ENABLED,
        )

        assertTrue(notifier.showActivityAlert(m, appLockEnabled = true))

        val notification = shadowOf(notificationManager).allNotifications.single()
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals(app.getString(R.string.watch_alert_body_locked), text)
        assertFalse(title.contains(m.email))
        assertFalse(text.contains(m.email))
        assertFalse(text.contains("sensitive-bank.example"))
        assertFalse(text.contains("Private banking"))
    }

    @Test
    fun `includes Open and Disable actions for active mask and omits Disable for disabled mask`() {
        val active = mask("mask-active", state = EmailState.ENABLED, forDomain = "a.example")
        assertTrue(notifier.showActivityAlert(active, appLockEnabled = false))

        val activeNotif = shadowOf(notificationManager).allNotifications.single()
        val activeActionTitles = activeNotif.actions.map { it.title.toString() }
        assertTrue(activeActionTitles.contains(app.getString(R.string.quick_mask_open)))
        assertTrue(activeActionTitles.contains(app.getString(R.string.watch_alert_action_disable)))

        val tapIntent = shadowOf(activeNotif.contentIntent).savedIntent
        assertEquals("mask-active", tapIntent.getStringExtra(EXTRA_QUICK_MASK_ID))

        val disabled = mask("mask-disabled", state = EmailState.DISABLED, forDomain = "b.example")
        assertTrue(notifier.showActivityAlert(disabled, appLockEnabled = false))

        val disabledNotif = shadowOf(notificationManager).allNotifications.last()
        val disabledActionTitles = disabledNotif.actions.map { it.title.toString() }
        assertTrue(disabledActionTitles.contains(app.getString(R.string.quick_mask_open)))
        assertFalse(disabledActionTitles.contains(app.getString(R.string.watch_alert_action_disable)))
    }
}
