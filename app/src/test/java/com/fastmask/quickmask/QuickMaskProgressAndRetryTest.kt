package com.fastmask.quickmask

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Looper
import android.service.quicksettings.Tile
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickMaskProgressAndRetryTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    // --- QuickMaskRunner progress lifecycle ---------------------------------

    @Test
    fun `createFromTile exposes isCreating, shows progress immediately, and cancels before showCreated`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val pending = CompletableDeferred<QuickMaskResult>()
        coEvery { creator.create() } coAnswers { pending.await() }

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        assertFalse(runner.isCreating.value)
        runner.createFromTile { true }

        // Progress must be visible immediately before the network call settles.
        assertTrue(runner.isCreating.value)
        verify(exactly = 1) { notifier.showCreating(fallbackToToast = false) }
        verify(exactly = 0) { notifier.cancelCreating() }

        pending.complete(QuickMaskResult.Created(id = "m-prog", email = "prog@fastmail.com"))
        advanceUntilIdle()

        assertFalse(runner.isCreating.value)
        verifyOrder {
            notifier.showCreating(fallbackToToast = false)
            notifier.cancelCreating()
            notifier.showCreated(id = "m-prog", copied = any())
        }
    }

    @Test
    fun `createFromShortcut enables toast fallback on progress and cancels before app handoff`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val pending = CompletableDeferred<QuickMaskResult>()
        coEvery { creator.create() } coAnswers { pending.await() }

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.createFromShortcut()
        assertTrue(runner.isCreating.value)
        verify(exactly = 1) { notifier.showCreating(fallbackToToast = true) }

        pending.complete(QuickMaskResult.NotSignedIn)
        advanceUntilIdle()

        assertFalse(runner.isCreating.value)
        verify(exactly = 1) { notifier.cancelCreating() }
    }

    @Test
    fun `cancellation clears progress notification and resets isCreating without posting failure`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.create() } throws CancellationException("cancelled")

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.createFromTile { true }
        advanceUntilIdle()

        assertFalse(runner.isCreating.value)
        verify(exactly = 1) { notifier.showCreating(fallbackToToast = false) }
        verify(exactly = 1) { notifier.cancelCreating() }
        verify(exactly = 0) { notifier.showFailure(any(), any()) }
    }

    // --- QuickMaskRunner failure classification -----------------------------

    @Test
    fun `notifyFailure classifies retryable, auth, and generic failures for QuickMaskNotifier`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        val cases = listOf(
            IOException("offline") to (R.string.error_network to FailureRecovery.RETRY),
            RateLimitedException() to (R.string.error_rate_limit to FailureRecovery.RETRY),
            ServerErrorException() to (R.string.error_server to FailureRecovery.RETRY),
            AuthRejectedException() to (R.string.error_auth to FailureRecovery.SIGN_IN),
            IllegalStateException("unexpected") to (R.string.error_create_mask to FailureRecovery.OPEN_APP),
        )

        for ((cause, expected) in cases) {
            coEvery { creator.create() } returns QuickMaskResult.Failed(cause = cause)
            runner.createFromTile { true }
            advanceUntilIdle()
            verify(exactly = 1) { notifier.showFailure(expected.first, expected.second) }
        }
    }

    // --- QuickMaskNotifier progress & failure notifications -----------------

    @Test
    fun `showCreating posts silent ongoing indeterminate VISIBILITY_SECRET notification on CREATING slot`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())

        // Existing created mask notification must not be overwritten by progress.
        notifier.showCreated(id = "live-mask", copied = true)
        val posted = notifier.showCreating(fallbackToToast = true)
        assertTrue(posted)

        val shadowNm = shadowOf(notificationManager)
        assertNotNull(shadowNm.getNotification(createdNotificationId("live-mask")))

        val progress = shadowNm.getNotification(QuickMaskSlot.CREATING.notificationId)
        assertNotNull("showCreating must post on QuickMaskSlot.CREATING", progress)
        val notification = requireNotNull(progress)

        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility)
        assertTrue("progress notification must be ongoing", notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(
            "setSilent(true) must suppress alerting on the channel",
            NotificationCompat.GROUP_ALERT_SUMMARY,
            NotificationCompat.getGroupAlertBehavior(notification),
        )
        assertTrue(
            "progress notification must be indeterminate",
            notification.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false),
        )
        assertEquals(
            context.getString(R.string.quick_mask_creating_title),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )

        notifier.cancelCreating()
        assertNull(shadowNm.getNotification(QuickMaskSlot.CREATING.notificationId))
        assertNotNull(shadowNm.getNotification(createdNotificationId("live-mask")))
    }

    @Test
    fun `showCreating falls back to short toast when notifications are denied only if requested`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowToast.reset()
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())

        assertFalse(notifier.showCreating(fallbackToToast = false))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("tile launch should not show a toast when notifications are denied", ShadowToast.getLatestToast())

        assertFalse(notifier.showCreating(fallbackToToast = true))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            context.getString(R.string.quick_mask_creating_title),
            ShadowToast.getTextOfLatestToast(),
        )
    }

    @Test
    fun `showFailure always attaches app contentIntent and selects Retry, Sign in, or Open action`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())
        val shadowNm = shadowOf(notificationManager)

        // Retryable failure -> Retry action wired to QuickMaskRetryReceiver + tappable body.
        notifier.showFailure(R.string.error_network, FailureRecovery.RETRY)
        val retryNotif = requireNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, retryNotif.visibility)
        assertNotNull("failure notification must open FastMask on tap", retryNotif.contentIntent)
        val contentPi = shadowOf(retryNotif.contentIntent)
        assertEquals(QuickMaskSlot.FAILURE.openRequestCode, contentPi.requestCode)
        assertTrue(contentPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        assertEquals(1, retryNotif.actions.size)
        assertEquals(context.getString(R.string.error_retry), retryNotif.actions[0].title)
        val retryActionPi = shadowOf(retryNotif.actions[0].actionIntent)
        assertEquals(QuickMaskSlot.FAILURE.retryRequestCode, retryActionPi.requestCode)
        assertEquals(QuickMaskRetryReceiver::class.java.name, retryActionPi.savedIntent.component?.className)
        assertTrue(retryActionPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)

        // Auth failure -> Sign in action opening FastMask.
        notifier.showFailure(R.string.error_auth, FailureRecovery.SIGN_IN)
        val authNotif = requireNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, authNotif.visibility)
        assertEquals(1, authNotif.actions.size)
        assertEquals(context.getString(R.string.quick_mask_sign_in), authNotif.actions[0].title)
        assertEquals(authNotif.contentIntent, authNotif.actions[0].actionIntent)

        // Generic non-retryable failure -> Open action opening FastMask.
        notifier.showFailure(R.string.error_create_mask, FailureRecovery.OPEN_APP)
        val openNotif = requireNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, openNotif.visibility)
        assertEquals(1, openNotif.actions.size)
        assertEquals(context.getString(R.string.quick_mask_open), openNotif.actions[0].title)
        assertEquals(openNotif.contentIntent, openNotif.actions[0].actionIntent)
    }

    // --- QuickMaskRetryReceiver & runner.retry() ----------------------------

    @Test
    fun `retry receiver dispatches retry to runner and finishes pending result on completion`() {
        val mockRunner = mockk<QuickMaskRunner>()
        val completedJob = Job().apply { complete() }
        every { mockRunner.retry() } returns completedJob

        var finished = false
        QuickMaskRetryReceiver.dispatch(mockRunner) { finished = true }

        assertTrue(finished)
        verify(exactly = 1) { mockRunner.retry() }
    }

    @Test
    fun `runner retry dismisses failure notification and creates mask`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m-retry", email = "retry@fastmail.com")

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        var finished = false
        runner.retry().invokeOnCompletion { finished = true }
        advanceUntilIdle()

        assertTrue(finished)
        coVerify(exactly = 1) { creator.create() }
        verifyOrder {
            notifier.cancelFailure()
            notifier.showCreating(fallbackToToast = false)
            notifier.cancelCreating()
            notifier.showCreated(id = "m-retry", copied = any())
        }
    }

    @Test
    fun `hanging retry times out before BroadcastReceiver ANR deadline and posts retryable failure`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.create() } coAnswers {
            delay(30_000L)
            QuickMaskResult.Created(id = "late", email = "late@fastmail.com")
        }

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        var finished = false
        runner.retry().invokeOnCompletion { finished = true }
        advanceTimeBy(QuickMaskRetryReceiver.GO_ASYNC_BUDGET_MS - 1)

        assertTrue("goAsync must finish before the 10s BroadcastReceiver ANR ceiling", finished)
        assertFalse(runner.isCreating.value)
        verify(exactly = 1) { notifier.cancelFailure() }
        verify(exactly = 1) { notifier.cancelCreating() }
        verify(exactly = 1) { notifier.showFailure(R.string.error_network, FailureRecovery.RETRY) }
    }

    // --- QuickMaskTileService -----------------------------------------------

    @Test
    fun `tile service marks tile unavailable with working subtitle while creating and restores active on settlement`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val pending = CompletableDeferred<QuickMaskResult>()
        coEvery { creator.create() } coAnswers { pending.await() }

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        val controller = Robolectric.buildService(QuickMaskTileService::class.java).create()
        val service = controller.get()
        service.runner = runner

        service.onStartListening()
        val tile = requireNotNull(service.qsTile)
        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertNull(tile.subtitle)

        service.onClick()
        assertEquals(Tile.STATE_UNAVAILABLE, tile.state)
        assertEquals(context.getString(R.string.quick_mask_creating_subtitle), tile.subtitle)

        pending.complete(QuickMaskResult.Created(id = "m-tile", email = "tile@fastmail.com"))
        advanceUntilIdle()

        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertNull(tile.subtitle)

        service.onStopListening()
    }
}
