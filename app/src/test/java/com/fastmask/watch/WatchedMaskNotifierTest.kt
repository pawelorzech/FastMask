package com.fastmask.watch

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.data.local.SystemNotificationStatusProvider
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
    private lateinit var disableTokenStore: WatchDisableTokenStore
    private lateinit var notifier: WatchedMaskNotifier
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        disableTokenStore = WatchDisableTokenStore()
        notifier = WatchedMaskNotifier(app, QuickMaskNonceStore(), disableTokenStore)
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

        assertTrue(notifier.showActivityAlert(m, appLockEnabled = false, accountOwner = "owner-a"))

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
    fun `uses generic copy and omits Disable action when AppLock is enabled`() {
        val m = mask(
            id = "mask-2",
            email = "private.alias@fastmail.com",
            forDomain = "sensitive-bank.example",
            description = "Private banking",
            state = EmailState.ENABLED,
        )

        assertTrue(notifier.showActivityAlert(m, appLockEnabled = true, accountOwner = "owner-a"))

        val notification = shadowOf(notificationManager).allNotifications.single()
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals(app.getString(R.string.watch_alert_body_locked), text)
        assertFalse(title.contains(m.email))
        assertFalse(text.contains(m.email))
        assertFalse(text.contains("sensitive-bank.example"))
        assertFalse(text.contains("Private banking"))

        val actionTitles = notification.actions.map { it.title.toString() }
        assertTrue(actionTitles.contains(app.getString(R.string.quick_mask_open)))
        assertFalse(
            "Direct Disable action must not be exposed when App Lock is enabled",
            actionTitles.contains(app.getString(R.string.watch_alert_action_disable)),
        )
    }

    @Test
    fun `includes account-bound Disable action when unlocked and omits Disable for disabled mask`() {
        val active = mask("mask-active", state = EmailState.ENABLED, forDomain = "a.example")
        assertTrue(notifier.showActivityAlert(active, appLockEnabled = false, accountOwner = "owner-a"))

        val activeNotif = shadowOf(notificationManager).allNotifications.single()
        val activeActionTitles = activeNotif.actions.map { it.title.toString() }
        assertTrue(activeActionTitles.contains(app.getString(R.string.quick_mask_open)))
        assertTrue(activeActionTitles.contains(app.getString(R.string.watch_alert_action_disable)))

        val disableAction = activeNotif.actions.first {
            it.title.toString() == app.getString(R.string.watch_alert_action_disable)
        }
        val disableIntent = shadowOf(disableAction.actionIntent).savedIntent
        assertEquals("mask-active", disableIntent.getStringExtra(EXTRA_WATCH_MASK_ID))
        assertEquals("owner-a", disableIntent.getStringExtra(EXTRA_WATCH_OWNER))
        val nonce = disableIntent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)
        assertNotNull(nonce)
        assertTrue(disableTokenStore.consume(nonce, "mask-active", "owner-a"))
        assertFalse("One-time nonce must not replay", disableTokenStore.consume(nonce, "mask-active", "owner-a"))

        val tapIntent = shadowOf(activeNotif.contentIntent).savedIntent
        assertEquals("mask-active", tapIntent.getStringExtra(EXTRA_QUICK_MASK_ID))

        val disabled = mask("mask-disabled", state = EmailState.DISABLED, forDomain = "b.example")
        assertTrue(notifier.showActivityAlert(disabled, appLockEnabled = false, accountOwner = "owner-a"))

        val disabledNotif = shadowOf(notificationManager).getNotification(
            "owner-a",
            watchNotificationId("mask-disabled"),
        )
        assertNotNull(disabledNotif)
        val disabledActionTitles = disabledNotif.actions.map { it.title.toString() }
        assertTrue(disabledActionTitles.contains(app.getString(R.string.quick_mask_open)))
        assertFalse(disabledActionTitles.contains(app.getString(R.string.watch_alert_action_disable)))
    }

    @Test
    fun `cancelAllAlerts revokes disable tokens and cancels active watch notifications`() {
        val active = mask("mask-1", state = EmailState.ENABLED, forDomain = "a.example")
        assertTrue(notifier.showActivityAlert(active, appLockEnabled = false, accountOwner = "owner-a"))
        val disableAction = shadowOf(notificationManager).allNotifications.single().actions.first {
            it.title.toString() == app.getString(R.string.watch_alert_action_disable)
        }
        val nonce = shadowOf(disableAction.actionIntent).savedIntent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)

        notifier.cancelAllAlerts()

        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertFalse(disableTokenStore.consume(nonce, "mask-1", "owner-a"))
    }

    @Test
    fun `disable failure and timeout notifications keep VISIBILITY_SECRET and offer Retry and Open`() {
        notifier.showDisableFailure(maskId = "mask-fail", accountOwner = "owner-a", unconfirmed = true)

        val notif = shadowOf(notificationManager).allNotifications.single()
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notif.visibility)
        assertEquals(
            app.getString(R.string.watch_disable_unconfirmed_title),
            notif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        val actionTitles = notif.actions.map { it.title.toString() }
        assertTrue(actionTitles.contains(app.getString(R.string.error_retry)))
        assertTrue(actionTitles.contains(app.getString(R.string.quick_mask_open)))
    }

    @Test
    fun `cancelling alert for account A leaves account B alert with same maskId intact`() {
        val sharedMaskA = mask("shared-1", state = EmailState.ENABLED, forDomain = "a.example")
        val sharedMaskB = mask("shared-1", state = EmailState.ENABLED, forDomain = "b.example")

        assertTrue(notifier.showActivityAlert(sharedMaskA, appLockEnabled = false, accountOwner = "owner-a"))
        assertTrue(notifier.showActivityAlert(sharedMaskB, appLockEnabled = false, accountOwner = "owner-b"))
        assertEquals(2, shadowOf(notificationManager).allNotifications.size)

        notifier.cancelAlert(maskId = "shared-1", accountOwner = "owner-a")

        val remaining = shadowOf(notificationManager).allNotifications
        assertEquals(1, remaining.size)
        val remainingText = remaining.single().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Account B's notification must remain intact", remainingText.contains("b.example"))
    }

    @Test
    fun `muted watch channel disables canPost, skips alert posting, and reports watchChannelEnabled false`() {
        val statusProvider = SystemNotificationStatusProvider(app)

        // Before the channel is created, watch alerts are treated as enabled when app notifications are allowed.
        val beforeChannel = statusProvider.currentStatus()
        assertTrue(beforeChannel.canPost)
        assertTrue(beforeChannel.watchChannelEnabled)
        assertTrue(beforeChannel.canPostWatchAlerts)
        assertTrue(notifier.canPost())

        // Create and mute the dedicated watch activity channel.
        notificationManager.createNotificationChannel(
            NotificationChannel(
                WATCH_ACTIVITY_CHANNEL_ID,
                "Watched mask alerts",
                NotificationManager.IMPORTANCE_NONE,
            ),
        )

        val mutedStatus = statusProvider.currentStatus()
        assertTrue("App-level notifications remain enabled", mutedStatus.canPost)
        assertFalse("Muted watch channel must report disabled", mutedStatus.watchChannelEnabled)
        assertFalse("canPostWatchAlerts must be false when watch channel is muted", mutedStatus.canPostWatchAlerts)
        assertFalse("WatchedMaskNotifier.canPost() must return false when channel is muted", notifier.canPost())

        val m = mask("mask-muted", state = EmailState.ENABLED, forDomain = "muted.example")
        assertFalse(notifier.showActivityAlert(m, appLockEnabled = false, accountOwner = "owner-a"))
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
    }
}
