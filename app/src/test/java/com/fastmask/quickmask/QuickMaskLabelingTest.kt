package com.fastmask.quickmask

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Looper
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
import org.robolectric.shadows.ShadowToast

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
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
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
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )
        assertFalse(signedOutCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, signedOutRepo.updateCalls)

        val demoRepo = FakeMaskedEmailRepository()
        val demoCreator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.DEMO),
            appLockSetting = FakeAppLockSetting(),
            maskedEmailRepository = demoRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )
        assertFalse(demoCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, demoRepo.updateCalls)
    }

    @Test
    fun `creator label refuses when app lock is enabled or unreadable`() = runTest {
        val lockedRepo = FakeMaskedEmailRepository()
        val lockedCreator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = FakeAppLockSetting(enabled = true),
            maskedEmailRepository = lockedRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )
        assertFalse(lockedCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, lockedRepo.updateCalls)

        val errorRepo = FakeMaskedEmailRepository()
        val brokenLock = object : com.fastmask.domain.repository.AppLockSetting by FakeAppLockSetting(enabled = false) {
            override suspend fun isAppLockEnabled(): Boolean = throw IOException("corrupt")
        }
        val errorCreator = QuickMaskCreator(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            appLockSetting = brokenLock,
            maskedEmailRepository = errorRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )
        assertFalse(errorCreator.label(id = "m1", forDomain = "https://example.com", description = null))
        assertEquals(0, errorRepo.updateCalls)
    }

    @Test
    fun `creator label rejects stale account generation after account switch`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val creator = QuickMaskCreator(
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            maskedEmailRepository = repo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )
        val genA = sessionRepo.accountGeneration

        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)

        assertFalse(
            creator.label(
                id = "m-from-a",
                forDomain = "https://example.com",
                description = null,
                expectedGeneration = genA,
            ),
        )
        assertEquals(0, repo.updateCalls)

        assertTrue(
            creator.label(
                id = "m-from-b",
                forDomain = "https://example.com",
                description = null,
                expectedGeneration = sessionRepo.accountGeneration,
            ),
        )
        assertEquals(1, repo.updateCalls)
        assertEquals("m-from-b", repo.lastUpdateId)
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
        val mockRunner = mockk<QuickMaskRunner>(relaxed = true)
        val completedJob = Job().apply { complete() }
        every { mockRunner.processNonce } returns "proc-1"
        coEvery { mockRunner.label(any(), any(), any(), any(), any()) } returns completedJob

        val intent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-42")
            .putExtra(EXTRA_QUICK_MASK_COPIED, true)
            .putExtra(EXTRA_QUICK_MASK_GENERATION, 4L)
            .putExtra(EXTRA_QUICK_MASK_PROCESS_NONCE, "proc-1")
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
        verify(exactly = 1) {
            mockRunner.label(
                id = "mask-42",
                rawInput = "example.com promo",
                copied = true,
                expectedGeneration = 4L,
                expectedProcessNonce = "proc-1",
            )
        }

        val blankIdIntent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "   ")
            .putExtra(EXTRA_QUICK_MASK_GENERATION, 4L)
            .putExtra(EXTRA_QUICK_MASK_PROCESS_NONCE, "proc-1")
        assertFalse(QuickMaskLabelReceiver.dispatch(blankIdIntent, mockRunner) {})
    }

    @Test
    fun `receiver rejects pre-upgrade and prior-process intents without cancelling or labeling`() {
        val mockRunner = mockk<QuickMaskRunner>(relaxed = true)
        every { mockRunner.processNonce } returns "proc-current"
        val legacyIntent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-legacy")
            .putExtra(EXTRA_QUICK_MASK_COPIED, true)

        assertFalse(QuickMaskLabelReceiver.dispatch(legacyIntent, mockRunner) {})

        val staleProcessIntent = Intent(context, QuickMaskLabelReceiver::class.java)
            .putExtra(EXTRA_QUICK_MASK_ID, "mask-legacy")
            .putExtra(EXTRA_QUICK_MASK_COPIED, true)
            .putExtra(EXTRA_QUICK_MASK_GENERATION, 0L)
            .putExtra(EXTRA_QUICK_MASK_PROCESS_NONCE, "proc-before-death")
        assertFalse(QuickMaskLabelReceiver.dispatch(staleProcessIntent, mockRunner) {})

        verify(exactly = 0) { mockRunner.label(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `runner label drops stale generation broadcast without mutating or blindly cancelling recycled mask`() = runTest {
        val creator = mockk<QuickMaskCreator>()
        val notifier = mockk<QuickMaskNotifier>(relaxed = true)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val genA = sessionRepo.accountGeneration
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)

        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            processNonce = "proc-1",
        )

        runner.label(
            id = "m1",
            rawInput = "example.com",
            copied = true,
            expectedGeneration = genA,
            expectedProcessNonce = "proc-1",
        )
        runner.label(
            id = "m2",
            rawInput = "   ",
            copied = true,
            expectedGeneration = genA,
            expectedProcessNonce = "proc-1",
        )
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.label(any(), any(), any(), any()) }
        verify(exactly = 0) { notifier.showCreated(any(), any(), any(), any()) }
        verify(exactly = 0) { notifier.showLabelResult(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { notifier.cancelCreated(any()) }
        verify(exactly = 1) { notifier.cancelCreatedIfOwned("m1", genA, "proc-1") }
        verify(exactly = 1) { notifier.cancelCreatedIfOwned("m2", genA, "proc-1") }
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

    @Test
    fun `showCreated and showLabelResult bind accountGeneration to Label and Undo intents`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())

        notifier.showCreated(id = "mask-gen", copied = true, accountGeneration = 7L)
        val shadowNm = shadowOf(notificationManager)
        val created = requireNotNull(shadowNm.getNotification(createdNotificationId("mask-gen")))
        val createdLabel = created.actions.first { it.title == context.getString(R.string.quick_mask_label) }
        val createdUndo = created.actions.first { it.title == context.getString(R.string.quick_mask_undo) }
        assertEquals(7L, extractAccountGeneration(shadowOf(createdLabel.actionIntent).savedIntent))
        assertEquals(7L, extractAccountGeneration(shadowOf(createdUndo.actionIntent).savedIntent))

        notifier.showLabelResult(
            id = "mask-gen",
            outcome = LabelOutcome.SAVED,
            copied = true,
            accountGeneration = 7L,
        )
        val updated = requireNotNull(shadowNm.getNotification(createdNotificationId("mask-gen")))
        val updatedLabel = updated.actions.first { it.title == context.getString(R.string.quick_mask_label) }
        val updatedUndo = updated.actions.first { it.title == context.getString(R.string.quick_mask_undo) }
        assertEquals(7L, extractAccountGeneration(shadowOf(updatedLabel.actionIntent).savedIntent))
        assertEquals(7L, extractAccountGeneration(shadowOf(updatedUndo.actionIntent).savedIntent))
    }

    @Test
    fun `showCreated and showLabelResult omit Label and Undo actions when background actions are disallowed`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())

        notifier.showCreated(
            id = "mask-locked",
            copied = true,
            accountGeneration = 3L,
            allowBackgroundActions = false,
        )
        val shadowNm = shadowOf(notificationManager)
        val created = requireNotNull(shadowNm.getNotification(createdNotificationId("mask-locked")))
        assertEquals(1, created.actions.size)
        assertEquals(context.getString(R.string.quick_mask_open), created.actions.single().title)

        notifier.showLabelResult(
            id = "mask-locked",
            outcome = LabelOutcome.FAILED,
            copied = true,
            accountGeneration = 3L,
            allowBackgroundActions = false,
        )
        val updated = requireNotNull(shadowNm.getNotification(createdNotificationId("mask-locked")))
        assertEquals(1, updated.actions.size)
        assertEquals(context.getString(R.string.quick_mask_open), updated.actions.single().title)
    }

    @Test
    fun `cancelAll clears tracked created notifications plus creating, failure, and undo result slots`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val notifier = QuickMaskNotifier(context = context, nonceStore = QuickMaskNonceStore())

        notifier.showCreated(id = "mask-a", copied = true, accountGeneration = 1L)
        notifier.showCreated(id = "mask-b", copied = false, accountGeneration = 1L)
        notifier.showCreating()
        notifier.showFailure(R.string.error_generic)
        notifier.showUndoResult(UndoOutcome.DONE)

        val shadowNm = shadowOf(notificationManager)
        assertNotNull(shadowNm.getNotification(createdNotificationId("mask-a")))
        assertNotNull(shadowNm.getNotification(createdNotificationId("mask-b")))
        assertNotNull(shadowNm.getNotification(QuickMaskSlot.CREATING.notificationId))
        assertNotNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertNotNull(shadowNm.getNotification(QuickMaskSlot.UNDO_RESULT.notificationId))

        notifier.cancelAll()

        assertNull(shadowNm.getNotification(createdNotificationId("mask-a")))
        assertNull(shadowNm.getNotification(createdNotificationId("mask-b")))
        assertNull(shadowNm.getNotification(QuickMaskSlot.CREATING.notificationId))
        assertNull(shadowNm.getNotification(QuickMaskSlot.FAILURE.notificationId))
        assertNull(shadowNm.getNotification(QuickMaskSlot.UNDO_RESULT.notificationId))
    }

    @Test
    fun `showCreated falls back to Toast, skips nonce issuance, and untracks when POST_NOTIFICATIONS is denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowToast.reset()
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(notificationManager)
        val nonceStore = mockk<QuickMaskNonceStore>(relaxed = true)
        val notifier = QuickMaskNotifier(
            context = context,
            nonceStore = nonceStore,
            processNonce = "proc-denied",
        )

        assertFalse(notifier.showCreated(id = "mask-copied", copied = true, accountGeneration = 5L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            context.getString(R.string.quick_mask_created_body),
            ShadowToast.getTextOfLatestToast(),
        )
        assertNull(shadowNm.getNotification(createdNotificationId("mask-copied")))
        assertFalse(
            "failed showCreated must untrack notification ownership",
            notifier.cancelCreatedIfOwned("mask-copied", accountGeneration = 5L, processNonce = "proc-denied"),
        )

        ShadowToast.reset()
        assertFalse(notifier.showCreated(id = "mask-not-copied", copied = false, accountGeneration = 5L))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(
            context.getString(R.string.quick_mask_created_title),
            ShadowToast.getTextOfLatestToast(),
        )
        assertNull(shadowNm.getNotification(createdNotificationId("mask-not-copied")))
        assertFalse(
            "failed showCreated (copied=false) must untrack notification ownership",
            notifier.cancelCreatedIfOwned("mask-not-copied", accountGeneration = 5L, processNonce = "proc-denied"),
        )

        verify(exactly = 0) { nonceStore.issue() }
    }

    @Test
    fun `showLabelResult falls back to Toast, skips nonce issuance, and untracks when POST_NOTIFICATIONS is denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(notificationManager)
        val nonceStore = mockk<QuickMaskNonceStore>(relaxed = true)
        val notifier = QuickMaskNotifier(
            context = context,
            nonceStore = nonceStore,
            processNonce = "proc-denied",
        )

        val cases = listOf(
            LabelOutcome.SAVED to R.string.quick_mask_label_saved_body,
            LabelOutcome.FAILED to R.string.quick_mask_label_failed,
            LabelOutcome.UNCONFIRMED to R.string.quick_mask_label_unconfirmed,
        )

        for ((outcome, expectedToastRes) in cases) {
            val maskId = "mask-label-${outcome.name}"
            ShadowToast.reset()
            notifier.showLabelResult(
                id = maskId,
                outcome = outcome,
                copied = true,
                accountGeneration = 5L,
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                context.getString(expectedToastRes),
                ShadowToast.getTextOfLatestToast(),
            )
            assertNull(shadowNm.getNotification(createdNotificationId(maskId)))
            assertFalse(
                "failed showLabelResult($outcome) must untrack notification ownership",
                notifier.cancelCreatedIfOwned(maskId, accountGeneration = 5L, processNonce = "proc-denied"),
            )
        }

        verify(exactly = 0) { nonceStore.issue() }
    }

    @Test
    fun `old PendingIntent from Account A gen 0 fails closed after process death into Account B gen 0 without dismissing recycled mask ID`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(notificationManager)

        // Process 1: Account A at generation 0 posts mask "m1".
        val notifierProc1 = QuickMaskNotifier(
            context = context,
            nonceStore = QuickMaskNonceStore(),
            processNonce = "proc-1",
        )
        notifierProc1.showCreated(id = "m1", copied = true, accountGeneration = 0L)
        val notifA = requireNotNull(shadowNm.getNotification(createdNotificationId("m1")))
        val oldLabelIntent = shadowOf(
            notifA.actions.first { it.title == context.getString(R.string.quick_mask_label) }.actionIntent,
        ).savedIntent
        val oldUndoIntent = shadowOf(
            notifA.actions.first { it.title == context.getString(R.string.quick_mask_undo) }.actionIntent,
        ).savedIntent
        assertEquals("proc-1", extractProcessNonce(oldLabelIntent))
        assertEquals("proc-1", extractProcessNonce(oldUndoIntent))

        // Switch to Account B and simulate process death + relaunch where generation resets to 0.
        notifierProc1.cancelAll()
        val notifierProc2 = QuickMaskNotifier(
            context = context,
            nonceStore = QuickMaskNonceStore(),
            processNonce = "proc-2",
        )
        val sessionRepoProc2 = FakeSessionRepository(initial = Session.ACCOUNT)
        assertEquals(0L, sessionRepoProc2.accountGeneration)
        val creator = mockk<QuickMaskCreator>(relaxed = true)
        val runnerProc2 = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifierProc2,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sessionRepository = sessionRepoProc2,
            appLockSetting = FakeAppLockSetting(enabled = false),
            processNonce = "proc-2",
        )

        // Account B posts its own mask with recycled ID "m1" at generation 0 in process 2.
        notifierProc2.showCreated(id = "m1", copied = true, accountGeneration = 0L)
        assertNotNull(shadowNm.getNotification(createdNotificationId("m1")))

        // Replay Account A's old PendingIntents from process 1 (both at generation 0!).
        assertFalse(QuickMaskUndoReceiver.dispatch(oldUndoIntent, runnerProc2) {})
        assertFalse(QuickMaskLabelReceiver.dispatch(oldLabelIntent, runnerProc2) {})
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.undo(any(), any()) }
        coVerify(exactly = 0) { creator.label(any(), any(), any(), any()) }
        // Account B's notification for recycled ID "m1" must NOT be dismissed.
        assertNotNull(
            "stale post-process-death PendingIntent must not dismiss Account B's notification",
            shadowNm.getNotification(createdNotificationId("m1")),
        )
    }

    @Test
    fun `same-process stale broadcast for Account A does not dismiss Account B notification with recycled mask ID`() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val shadowNm = shadowOf(notificationManager)

        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val genA = sessionRepo.accountGeneration
        val notifier = QuickMaskNotifier(
            context = context,
            nonceStore = QuickMaskNonceStore(),
            processNonce = "proc-same",
        )
        val creator = mockk<QuickMaskCreator>(relaxed = true)
        val runner = QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = QuickMaskNonceStore(),
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            processNonce = "proc-same",
        )

        // Account A posts mask "m1", then switches to Account B who also gets recycled mask ID "m1".
        notifier.showCreated(id = "m1", copied = true, accountGeneration = genA)
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)
        val genB = sessionRepo.accountGeneration
        notifier.cancelAll()
        notifier.showCreated(id = "m1", copied = true, accountGeneration = genB)
        assertNotNull(shadowNm.getNotification(createdNotificationId("m1")))

        // Stale Undo and Label from Account A arrive in the same process.
        runner.undo(id = "m1", expectedGeneration = genA, expectedProcessNonce = "proc-same")
        runner.label(
            id = "m1",
            rawInput = "example.com",
            copied = true,
            expectedGeneration = genA,
            expectedProcessNonce = "proc-same",
        )
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.undo(any(), any()) }
        coVerify(exactly = 0) { creator.label(any(), any(), any(), any()) }
        assertNotNull(
            "stale Account A broadcast must not dismiss Account B's notification for recycled mask ID",
            shadowNm.getNotification(createdNotificationId("m1")),
        )
    }
}
