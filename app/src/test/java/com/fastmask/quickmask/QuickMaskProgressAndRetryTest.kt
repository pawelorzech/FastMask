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
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
        val nonceStore = QuickMaskNonceStore()
        val notifier = QuickMaskNotifier(context = context, nonceStore = nonceStore)
        val shadowNm = shadowOf(notificationManager)

        // Retryable failure -> Retry action wired to QuickMaskActivity + tappable body.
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
        assertTrue("Retry must start an activity, not a broadcast trampoline", retryActionPi.isActivityIntent)
        assertEquals(QuickMaskActivity::class.java.name, retryActionPi.savedIntent.component?.className)
        assertEquals(ACTION_QUICK_MASK_RETRY, retryActionPi.savedIntent.action)
        assertTrue(retryActionPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)

        // Auth failure -> Sign in action and contentIntent carry a nonce-verified OPEN_SIGN_IN handoff.
        notifier.showFailure(R.string.error_auth, FailureRecovery.SIGN_IN)
        val authNotif = requireNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, authNotif.visibility)
        assertEquals(1, authNotif.actions.size)
        assertEquals(context.getString(R.string.quick_mask_sign_in), authNotif.actions[0].title)
        assertEquals(authNotif.contentIntent, authNotif.actions[0].actionIntent)
        val authPi = shadowOf(authNotif.contentIntent)
        assertEquals(QuickMaskSlot.FAILURE.openRequestCode, authPi.requestCode)
        assertTrue(authPi.flags and PendingIntent.FLAG_IMMUTABLE != 0)
        val signInPayload = extractPendingQuickMaskPayload(authPi.savedIntent)
        assertTrue("SIGN_IN notification must carry OpenSignIn payload", signInPayload is PendingQuickMaskPayload.OpenSignIn)
        assertTrue(nonceStore.contains((signInPayload as PendingQuickMaskPayload.OpenSignIn).nonce))

        // Generic non-retryable failure -> Open action opening FastMask.
        notifier.showFailure(R.string.error_create_mask, FailureRecovery.OPEN_APP)
        val openNotif = requireNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertEquals(NotificationCompat.VISIBILITY_SECRET, openNotif.visibility)
        assertEquals(1, openNotif.actions.size)
        assertEquals(context.getString(R.string.quick_mask_open), openNotif.actions[0].title)
        assertEquals(openNotif.contentIntent, openNotif.actions[0].actionIntent)
        assertNull(extractPendingQuickMaskPayload(shadowOf(openNotif.contentIntent).savedIntent))
    }

    // --- runner.retry() and unconfirmed creates -----------------------------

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

        runner.retry()
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.create() }
        verifyOrder {
            notifier.cancelFailure()
            notifier.showCreating(fallbackToToast = false)
            notifier.cancelCreating()
            notifier.showCreated(id = "m-retry", copied = any())
        }
    }

    @Test
    fun `a create that times out is reported as unconfirmed and never offers Retry`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.create() } returns QuickMaskResult.Failed(cause = SocketTimeoutException("timeout"))

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.createFromTile { true }
        advanceUntilIdle()
        runner.retry()
        advanceUntilIdle()

        verify(exactly = 2) {
            notifier.showFailure(R.string.quick_mask_create_unconfirmed, FailureRecovery.OPEN_APP)
        }
        verify(exactly = 0) { notifier.showFailure(any(), FailureRecovery.RETRY) }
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

        // Not created: that step only runs Hilt injection, and the runner is set by hand below.
        val controller = Robolectric.buildService(QuickMaskTileService::class.java)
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

    @Test
    fun `tile service shows brief copied confirmation without email when notification is not posted then returns to idle`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val pending = CompletableDeferred<QuickMaskResult>()
        val secretEmail = "secret.tile.mask@fastmail.com"
        coEvery { creator.create() } coAnswers { pending.await() }
        every {
            notifier.showCreated(
                id = "m-tile-no-notif",
                copied = any(),
                accountGeneration = any(),
                allowBackgroundActions = any(),
            )
        } returns false

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sdkInt = android.os.Build.VERSION_CODES.TIRAMISU,
        )

        val controller = Robolectric.buildService(QuickMaskTileService::class.java)
        val service = controller.get()
        service.runner = runner

        service.onStartListening()
        val tile = requireNotNull(service.qsTile)
        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertNull(tile.subtitle)

        service.onClick()
        assertEquals(Tile.STATE_UNAVAILABLE, tile.state)
        assertEquals(context.getString(R.string.quick_mask_creating_subtitle), tile.subtitle)

        pending.complete(QuickMaskResult.Created(id = "m-tile-no-notif", email = secretEmail))
        runCurrent()

        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertEquals(context.getString(R.string.quick_mask_copied_subtitle), tile.subtitle)
        assertFalse(
            "Tile subtitle must never expose the masked email address",
            tile.subtitle.toString().contains(secretEmail),
        )
        assertFalse(
            "Tile label must never expose the masked email address",
            tile.label.toString().contains(secretEmail),
        )

        advanceTimeBy(QuickMaskRunner.TILE_CONFIRMATION_DURATION_MS)
        runCurrent()

        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertNull(tile.subtitle)

        service.onStopListening()
    }

    @Test
    fun `tile service skips confirmation subtitle when notification was posted`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val pending = CompletableDeferred<QuickMaskResult>()
        coEvery { creator.create() } coAnswers { pending.await() }
        every {
            notifier.showCreated(
                id = "m-tile-notif",
                copied = any(),
                accountGeneration = any(),
                allowBackgroundActions = any(),
            )
        } returns true

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sdkInt = android.os.Build.VERSION_CODES.TIRAMISU,
        )

        val controller = Robolectric.buildService(QuickMaskTileService::class.java)
        val service = controller.get()
        service.runner = runner

        service.onStartListening()
        val tile = requireNotNull(service.qsTile)

        service.onClick()
        assertEquals(Tile.STATE_UNAVAILABLE, tile.state)

        pending.complete(QuickMaskResult.Created(id = "m-tile-notif", email = "posted@fastmail.com"))
        runCurrent()

        assertEquals(Tile.STATE_ACTIVE, tile.state)
        assertNull(tile.subtitle)

        service.onStopListening()
    }

    @Test
    fun `runner skips tile confirmation state below API 29`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m-pre-q", email = "preq@fastmail.com")
        every {
            notifier.showCreated(
                id = "m-pre-q",
                copied = any(),
                accountGeneration = any(),
                allowBackgroundActions = any(),
            )
        } returns false

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sdkInt = android.os.Build.VERSION_CODES.P,
        )

        runner.createFromTile { true }
        runCurrent()

        assertEquals(QuickMaskTileState.IDLE, runner.tileState.value)
    }
}
