package com.fastmask.quickmask

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickMaskLabelingTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    // --- QuickMaskCreator.label ---------------------------------------------

    @Test
    fun `creator label updates forDomain only, description only, or both in account session`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val creator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(),
            maskedEmailRepository = repo,
        )

        assertTrue(creator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(1, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(
            UpdateMaskedEmailParams(forDomain = "https://example.com", description = null),
            repo.lastUpdateParams,
        )

        assertTrue(creator.label(id = "m2", forDomain = null, description = "newsletter signup"))
        assertEquals(2, repo.updateCalls)
        assertEquals("m2", repo.lastUpdateId)
        assertEquals(
            UpdateMaskedEmailParams(forDomain = null, description = "newsletter signup"),
            repo.lastUpdateParams,
        )

        assertTrue(creator.label(id = "m3", forDomain = "https://example.com", description = "newsletter"))
        assertEquals(3, repo.updateCalls)
        assertEquals(
            UpdateMaskedEmailParams(forDomain = "https://example.com", description = "newsletter"),
            repo.lastUpdateParams,
        )
    }

    @Test
    fun `creator label re-checks Session ACCOUNT and refuses signed out or demo sessions`() = runTest {
        val signedOutRepo = FakeMaskedEmailRepository()
        val signedOutCreator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.SIGNED_OUT),
            appLockSetting = FakeAppLockSetting(),
            maskedEmailRepository = signedOutRepo,
        )
        assertFalse(signedOutCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, signedOutRepo.updateCalls)

        val demoRepo = FakeMaskedEmailRepository()
        val demoCreator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.DEMO),
            appLockSetting = FakeAppLockSetting(),
            maskedEmailRepository = demoRepo,
        )
        assertFalse(demoCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, demoRepo.updateCalls)
    }

    // --- QuickMaskRunner.label ----------------------------------------------

    @Test
    fun `blank inline text makes no JMAP request and restores the notification cleanly`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.label(id = "m1", rawInput = "   ", copied = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.label(any(), any(), any()) }
        verify(exactly = 1) { notifier.showCreated(id = "m1", copied = true) }
        verify(exactly = 0) { notifier.showLabelResult(any(), any(), any()) }
    }

    @Test
    fun `domain and plain text submissions update the mask and report SAVED`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.label(any(), any(), any()) } returns true
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.label(id = "m1", rawInput = "example.com", copied = true)
        runner.label(id = "m2", rawInput = "newsletter signup", copied = false)
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.label("m1", "https://example.com", null) }
        coVerify(exactly = 1) { creator.label("m2", null, "newsletter signup") }
        verify(exactly = 1) { notifier.showLabelResult(id = "m1", outcome = LabelOutcome.SAVED, copied = true) }
        verify(exactly = 1) { notifier.showLabelResult(id = "m2", outcome = LabelOutcome.SAVED, copied = false) }
    }

    @Test
    fun `hanging label request times out before BroadcastReceiver ANR deadline and reports UNCONFIRMED`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.label("m1", any(), any()) } coAnswers {
            delay(30_000L)
            true
        }
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )
        var finished = false

        runner.label(id = "m1", rawInput = "example.com", copied = true)
            .invokeOnCompletion { finished = true }
        advanceTimeBy(QuickMaskLabelReceiver.GO_ASYNC_BUDGET_MS - 1)

        assertTrue("goAsync must finish before the 10s BroadcastReceiver ANR ceiling", finished)
        verify(exactly = 1) { notifier.showLabelResult(id = "m1", outcome = LabelOutcome.UNCONFIRMED, copied = true) }
        verify(exactly = 0) { notifier.showLabelResult(any(), LabelOutcome.FAILED, any()) }
    }

    @Test
    fun `label failure or exception reports FAILED`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.label("m1", any(), any()) } returns false
        coEvery { creator.label("m2", any(), any()) } throws IOException("offline")
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.label(id = "m1", rawInput = "example.com", copied = true)
        runner.label(id = "m2", rawInput = "notes", copied = false)
        advanceUntilIdle()

        verify(exactly = 1) { notifier.showLabelResult(id = "m1", outcome = LabelOutcome.FAILED, copied = true) }
        verify(exactly = 1) { notifier.showLabelResult(id = "m2", outcome = LabelOutcome.FAILED, copied = false) }
    }

    @Test
    fun `blank label after undo drops reply and cancels notification instead of resurrecting it`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.undo("m1") } returns true
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.undo("m1")
        advanceUntilIdle()
        runner.label(id = "m1", rawInput = "   ", copied = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.label(any(), any(), any()) }
        verify(exactly = 0) { notifier.showCreated(any(), any()) }
        verify(exactly = 0) { notifier.showLabelResult(any(), any(), any()) }
        verify(exactly = 2) { notifier.cancelCreated("m1") }
    }

    @Test
    fun `non-blank label after undo drops reply without calling creator or posting label result`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.undo("m1") } returns true
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.undo("m1")
        advanceUntilIdle()
        runner.label(id = "m1", rawInput = "example.com", copied = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.label(any(), any(), any()) }
        verify(exactly = 0) { notifier.showCreated(any(), any()) }
        verify(exactly = 0) { notifier.showLabelResult(any(), any(), any()) }
        verify(exactly = 2) { notifier.cancelCreated("m1") }
    }

    @Test
    fun `undo arriving while label is in flight suppresses stale label result`() = runTest {
        val labelGate = CompletableDeferred<Boolean>()
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.label("m1", "https://example.com", null) } coAnswers { labelGate.await() }
        coEvery { creator.undo("m1") } returns true
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.label(id = "m1", rawInput = "example.com", copied = true)
        runCurrent()
        runner.undo("m1")
        runCurrent()
        labelGate.complete(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.label("m1", "https://example.com", null) }
        coVerify(exactly = 1) { creator.undo("m1") }
        verify(exactly = 0) { notifier.showLabelResult(any(), any(), any()) }
        verify(exactly = 2) { notifier.cancelCreated("m1") }
    }

    @Test
    fun `label remains allowed after a failed undo unlatches`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        coEvery { creator.undo("m1") } returns false
        coEvery { creator.label("m1", "https://example.com", null) } returns true
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
        )

        runner.undo("m1")
        advanceUntilIdle()
        runner.label(id = "m1", rawInput = "example.com", copied = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.label("m1", "https://example.com", null) }
        verify(exactly = 1) { notifier.showLabelResult(id = "m1", outcome = LabelOutcome.SAVED, copied = true) }
    }

    @Test
    fun `concurrent undo during label result publication never leaves notification resurrected`() = runBlocking {
        val executor = Executors.newFixedThreadPool(2)
        val undoExecutor = Executors.newSingleThreadExecutor()
        try {
            val events = Collections.synchronizedList(mutableListOf<String>())
            val publicationEntered = CountDownLatch(1)
            val undoDispatched = CountDownLatch(1)
            val creator = mockk<QuickMaskCreator>()
            val notifier = mockk<QuickMaskNotifier>(relaxed = true)
            coEvery { creator.label("m1", "https://example.com", null) } returns true
            coEvery { creator.undo("m1") } returns true
            every { notifier.showLabelResult("m1", LabelOutcome.SAVED, true) } answers {
                publicationEntered.countDown()
                assertTrue(undoDispatched.await(5, TimeUnit.SECONDS))
                // Hold the publication window open so an unserialized undo would cancel first.
                Thread.sleep(50)
                events.add("showLabelResult")
            }
            every { notifier.cancelCreated("m1") } answers {
                events.add("cancelCreated")
            }
            val runner = QuickMaskRunner(
                context = context,
                quickMaskCreator = creator,
                notifier = notifier,
                dispatcher = executor.asCoroutineDispatcher(),
                nonceStore = QuickMaskNonceStore(),
            )

            val labelJob = runner.label(id = "m1", rawInput = "example.com", copied = true)
            val undoFuture = undoExecutor.submit<Job> {
                assertTrue(publicationEntered.await(5, TimeUnit.SECONDS))
                undoDispatched.countDown()
                runner.undo("m1")
            }

            labelJob.join()
            undoFuture.get(5, TimeUnit.SECONDS).join()

            assertEquals(listOf("showLabelResult", "cancelCreated"), events)
        } finally {
            undoExecutor.shutdownNow()
            executor.shutdownNow()
        }
    }

    @Test
    fun `concurrent undo during blank label restore never leaves notification resurrected`() = runBlocking {
        val executor = Executors.newFixedThreadPool(2)
        val undoExecutor = Executors.newSingleThreadExecutor()
        try {
            val events = Collections.synchronizedList(mutableListOf<String>())
            val publicationEntered = CountDownLatch(1)
            val undoDispatched = CountDownLatch(1)
            val creator = mockk<QuickMaskCreator>()
            val notifier = mockk<QuickMaskNotifier>(relaxed = true)
            coEvery { creator.undo("m1") } returns true
            every { notifier.showCreated("m1", true) } answers {
                publicationEntered.countDown()
                assertTrue(undoDispatched.await(5, TimeUnit.SECONDS))
                Thread.sleep(50)
                events.add("showCreated")
                true
            }
            every { notifier.cancelCreated("m1") } answers {
                events.add("cancelCreated")
            }
            val runner = QuickMaskRunner(
                context = context,
                quickMaskCreator = creator,
                notifier = notifier,
                dispatcher = executor.asCoroutineDispatcher(),
                nonceStore = QuickMaskNonceStore(),
            )

            val labelJob = runner.label(id = "m1", rawInput = "   ", copied = true)
            val undoFuture = undoExecutor.submit<Job> {
                assertTrue(publicationEntered.await(5, TimeUnit.SECONDS))
                undoDispatched.countDown()
                runner.undo("m1")
            }

            labelJob.join()
            undoFuture.get(5, TimeUnit.SECONDS).join()

            assertEquals(listOf("showCreated", "cancelCreated"), events)
        } finally {
            undoExecutor.shutdownNow()
            executor.shutdownNow()
        }
    }

    @Test
    fun `undo winning the publication lock suppresses concurrent label result`() = runBlocking {
        val executor = Executors.newFixedThreadPool(2)
        val undoExecutor = Executors.newSingleThreadExecutor()
        try {
            val labelStarted = CountDownLatch(1)
            val cancelEntered = CountDownLatch(1)
            val labelReturning = CountDownLatch(1)
            val firstCancel = AtomicBoolean(true)
            val creator = mockk<QuickMaskCreator>()
            val notifier = mockk<QuickMaskNotifier>(relaxed = true)
            coEvery { creator.label("m1", "https://example.com", null) } coAnswers {
                labelStarted.countDown()
                assertTrue(cancelEntered.await(5, TimeUnit.SECONDS))
                labelReturning.countDown()
                true
            }
            coEvery { creator.undo("m1") } returns true
            every { notifier.cancelCreated("m1") } answers {
                if (firstCancel.compareAndSet(true, false)) {
                    cancelEntered.countDown()
                    assertTrue(labelReturning.await(5, TimeUnit.SECONDS))
                    Thread.sleep(50)
                }
            }
            val runner = QuickMaskRunner(
                context = context,
                quickMaskCreator = creator,
                notifier = notifier,
                dispatcher = executor.asCoroutineDispatcher(),
                nonceStore = QuickMaskNonceStore(),
            )

            val labelJob = runner.label(id = "m1", rawInput = "example.com", copied = true)
            val undoFuture = undoExecutor.submit<Job> {
                assertTrue(labelStarted.await(5, TimeUnit.SECONDS))
                runner.undo("m1")
            }

            labelJob.join()
            undoFuture.get(5, TimeUnit.SECONDS).join()

            verify(exactly = 0) { notifier.showLabelResult(any(), any(), any()) }
            verify(exactly = 2) { notifier.cancelCreated("m1") }
        } finally {
            undoExecutor.shutdownNow()
            executor.shutdownNow()
        }
    }

    // --- QuickMaskLabelReceiver ---------------------------------------------

    @Test
    fun `receiver extracts RemoteInput text, forwards to runner, and finishes pending result`() {
        val mockRunner = mockk<QuickMaskRunner>()
        val completedJob = Job().apply { complete() }
        coEvery { mockRunner.label(any(), any(), any()) } returns completedJob

        val intent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-42")
            .putExtra(EXTRA_QUICK_MASK_COPIED, true)
        val results = Bundle().apply {
            putCharSequence(KEY_QUICK_MASK_LABEL_TEXT, "example.com promo")
        }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(KEY_QUICK_MASK_LABEL_TEXT).build()),
            intent,
            results,
        )

        var finished = false
        val dispatched = QuickMaskLabelReceiver.dispatch(intent, mockRunner) { finished = true }

        assertTrue(dispatched)
        assertTrue(finished)
        verify(exactly = 1) { mockRunner.label(id = "mask-42", rawInput = "example.com promo", copied = true) }

        val blankIdIntent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "   ")
        assertFalse(QuickMaskLabelReceiver.dispatch(blankIdIntent, mockRunner) {})
    }

    // --- QuickMaskNotifier --------------------------------------------------

    @Test
    fun `showCreated attaches RemoteInput Label, per-mask Open detail nonce, Undo, and VISIBILITY_SECRET`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val nonceStore = QuickMaskNonceStore()
        val notifier = QuickMaskNotifier(context = context, nonceStore = nonceStore)

        notifier.showCreated(id = "mask-123", copied = true)

        val shadowNm = shadowOf(notificationManager)
        val posted: Notification? = shadowNm.getNotification(createdNotificationId("mask-123"))
        assertNotNull("showCreated must post a per-mask notification", posted)
        val notification = requireNotNull(posted)
        assertEquals("Undo must expire", 10 * 60 * 1000L, notification.timeoutAfter)

        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility)
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("notification must never contain an email address", title.contains("@") || text.contains("@"))

        val actions = notification.actions
        assertNotNull(actions)
        assertEquals(3, actions.size)

        val labelAction = actions.first { it.title == context.getString(R.string.quick_mask_label) }
        val openAction = actions.first { it.title == context.getString(R.string.quick_mask_open) }
        val undoAction = actions.first { it.title == context.getString(R.string.quick_mask_undo) }

        // Label action has RemoteInput and FLAG_MUTABLE on explicit QuickMaskLabelReceiver.
        assertEquals(1, labelAction.remoteInputs?.size)
        assertEquals(KEY_QUICK_MASK_LABEL_TEXT, labelAction.remoteInputs?.first()?.resultKey)
        val labelShadowPi = shadowOf(labelAction.actionIntent)
        assertTrue(
            "Label PendingIntent must use FLAG_MUTABLE on Android 12+",
            labelShadowPi.flags and PendingIntent.FLAG_MUTABLE != 0,
        )
        assertEquals(
            QuickMaskLabelReceiver::class.java.name,
            labelShadowPi.savedIntent.component?.className,
        )

        // Open action and notification body share the immutable OpenDetail PendingIntent with a live nonce.
        val openShadowPi = shadowOf(openAction.actionIntent)
        assertTrue(
            "Open PendingIntent must remain FLAG_IMMUTABLE",
            openShadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0,
        )
        assertEquals(openDetailRequestCode("mask-123"), openShadowPi.requestCode)
        val payload = extractPendingQuickMaskPayload(openShadowPi.savedIntent)
        assertTrue(payload is PendingQuickMaskPayload.OpenDetail)
        val detail = payload as PendingQuickMaskPayload.OpenDetail
        assertEquals("mask-123", detail.maskId)
        assertTrue(nonceStore.contains(detail.nonce))
        assertEquals(openAction.actionIntent, notification.contentIntent)

        // Undo action stays immutable.
        val undoShadowPi = shadowOf(undoAction.actionIntent)
        assertTrue(
            "Undo PendingIntent must remain FLAG_IMMUTABLE",
            undoShadowPi.flags and PendingIntent.FLAG_IMMUTABLE != 0,
        )

        notifier.showLabelResult(id = "mask-456", outcome = LabelOutcome.SAVED, copied = true)
        assertEquals(10 * 60 * 1000L, shadowNm.getNotification(createdNotificationId("mask-456")).timeoutAfter)
    }

    @Test
    fun `showLabelResult replaces the per-mask notification with VISIBILITY_SECRET and no email`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val nonceStore = QuickMaskNonceStore()
        val notifier = QuickMaskNotifier(context = context, nonceStore = nonceStore)

        notifier.showLabelResult(id = "mask-123", outcome = LabelOutcome.SAVED, copied = true)

        val shadowNm = shadowOf(notificationManager)
        val posted = shadowNm.getNotification(createdNotificationId("mask-123"))
        assertNotNull(posted)
        val notification = requireNotNull(posted)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility)
        assertEquals(
            context.getString(R.string.quick_mask_label_saved_title),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertEquals(context.getString(R.string.quick_mask_label_saved_body), text)
        assertFalse(text.contains("@"))
        assertNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
    }
}
