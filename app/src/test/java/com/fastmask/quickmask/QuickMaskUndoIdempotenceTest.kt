package com.fastmask.quickmask

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeSessionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import com.fastmask.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * `createFromTile` got an in-flight guard in an earlier audit because a Quick
 * Settings tile gives no feedback until the notification arrives a round-trip
 * later, so impatient taps minted several real masks. Undo is reachable exactly
 * the same way and had no guard.
 *
 * `notifier.cancel` runs inside the coroutine on Dispatchers.IO, so the Undo
 * button is still on screen for tens of milliseconds after the first tap. Two
 * broadcasts meant two `destroy` calls for one id: the first succeeded, the
 * second came back `notFound` — reported as a failure — and the resulting
 * "Undo failed" overwrote the truthful "Undone" in the same notification slot.
 * The user was told the mask was still on their account when it was gone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickMaskUndoIdempotenceTest {

    private val creator = mockk<QuickMaskCreator>()
    private val notifier = mockk<QuickMaskNotifier>(relaxed = true)

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun runner(context: Context = mockk<Context>(relaxed = true)) = QuickMaskRunner(
        context = context,
        quickMaskCreator = creator,
        notifier = notifier,
        // The runner's own scope, on the test scheduler: with Dispatchers.IO the
        // assertions raced a real thread pool.
        dispatcher = mainDispatcherRule.dispatcher,
    )

    @Test
    fun `a double-tapped undo destroys the mask once`() = runTest {
        coEvery { creator.undo("m1") } returns true
        val runner = runner()

        runner.undo("m1")
        runner.undo("m1")
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.undo("m1") }
    }

    // The lie this guard exists to prevent: a second result overwriting the
    // first in the shared notification slot.
    @Test
    fun `a double-tapped undo reports its result once`() = runTest {
        coEvery { creator.undo("m1") } returns true
        val runner = runner()

        runner.undo("m1")
        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.DONE) }
        verify(exactly = 0) { notifier.showUndoResult(UndoOutcome.FAILED) }
    }

    // Two different masks undone in sequence are both legitimate, so the guard
    // has to be per-id rather than a single flag.
    @Test
    fun `undoing two different masks is not blocked`() = runTest {
        coEvery { creator.undo(any()) } returns true
        val runner = runner()

        runner.undo("m1")
        runner.undo("m2")
        advanceUntilIdle()

        coVerify(exactly = 1) { creator.undo("m1") }
        coVerify(exactly = 1) { creator.undo("m2") }
    }

    // A guard that latched on failure would make itself the reason a later
    // attempt at the same mask was refused.
    @Test
    fun `a failed undo releases the id so the mask can be undone later`() = runTest {
        coEvery { creator.undo("m1") } returns false
        val runner = runner()

        runner.undo("m1")
        advanceUntilIdle()

        coEvery { creator.undo("m1") } returns true
        runner.undo("m1")
        advanceUntilIdle()

        coVerify(exactly = 2) { creator.undo("m1") }
        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.DONE) }
    }

    @Test
    fun `the second tap still dismisses the notification it came from`() = runTest {
        coEvery { creator.undo("m1") } returns true
        val runner = runner()

        runner.undo("m1")
        advanceUntilIdle()
        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 2) { notifier.cancelCreated("m1") }
    }

    // The context has no ClipboardManager, so the copy genuinely fails: the
    // confirmation must not claim the address is on the clipboard.
    @Test
    fun `a failed clipboard copy is reported as not copied`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@b.c")
        val runner = runner()

        runner.createFromTile { true }
        advanceUntilIdle()

        verify(exactly = 1) { notifier.showCreated(id = "m1", copied = false) }
    }

    // The other half of the pair above: with a working clipboard the confirmation may say so.
    @Test
    fun `a successful clipboard copy is reported as copied`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@b.c")
            val runner = runner(context)

            runner.createFromTile { true }
            advanceUntilIdle()

            verify(exactly = 1) { clipboard.setPrimaryClip(any()) }
            verify(exactly = 1) { notifier.showCreated(id = "m1", copied = true) }
        } finally {
            unmockkStatic(ClipData::class)
        }
    }

    @Test
    fun `a cancelled create releases the in-flight guard`() = runTest {
        coEvery { creator.create() } throws CancellationException("stopped")
        val runner = runner()

        runner.createFromTile { true }
        advanceUntilIdle()

        verify(exactly = 0) { notifier.showFailure(any()) }
        coEvery { creator.create() } returns QuickMaskResult.NotSignedIn
        runner.createFromTile { true }
        advanceUntilIdle()

        coVerify(exactly = 2) { creator.create() }
    }

    @Test
    fun `a cancelled undo releases the id for retry`() = runTest {
        coEvery { creator.undo("m1") } throws CancellationException("stopped")
        val runner = runner()

        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 0) { notifier.showUndoResult(UndoOutcome.FAILED) }
        coEvery { creator.undo("m1") } returns true
        runner.undo("m1")
        advanceUntilIdle()

        coVerify(exactly = 2) { creator.undo("m1") }
        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.DONE) }
    }

    @Test
    fun `a hanging undo times out before BroadcastReceiver ANR deadline and releases latch`() = runTest {
        coEvery { creator.undo("m1") } coAnswers {
            delay(30_000L)
            true
        }
        val runner = runner()
        var finished = false

        runner.undo("m1").invokeOnCompletion { finished = true }
        advanceTimeBy(QuickMaskUndoReceiver.GO_ASYNC_BUDGET_MS - 1)

        assertTrue("onFinished must run before the 10s BroadcastReceiver ANR ceiling", finished)
        // The delete may have reached the server: never reported as a plain failure.
        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.UNCONFIRMED) }
        verify(exactly = 0) { notifier.showUndoResult(UndoOutcome.FAILED) }

        coEvery { creator.undo("m1") } returns true
        runner.undo("m1")
        advanceUntilIdle()

        coVerify(exactly = 2) { creator.undo("m1") }
        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.DONE) }
    }

    // Every mask has its own notification, so Undo for one mask cancels exactly that one.
    @Test
    fun `undoing a mask cancels only that masks notification`() = runTest {
        coEvery { creator.create() } returnsMany listOf(
            QuickMaskResult.Created(id = "m1", email = "a@b.c"),
            QuickMaskResult.Created(id = "m2", email = "d@e.f"),
        )
        coEvery { creator.undo("m1") } returns true
        val runner = runner()

        runner.createFromTile { true }
        advanceUntilIdle()
        runner.createFromTile { true }
        advanceUntilIdle()
        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 1) { notifier.cancelCreated("m1") }
        verify(exactly = 0) { notifier.cancelCreated("m2") }
        verify(exactly = 1) { notifier.showCreated(id = "m1", copied = false) }
        verify(exactly = 1) { notifier.showCreated(id = "m2", copied = false) }
        coVerify(exactly = 1) { creator.undo("m1") }
    }

    @Test
    fun `undo dismisses the notification of the mask it belongs to`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@b.c")
        coEvery { creator.undo("m1") } returns true
        val runner = runner()

        runner.createFromTile { true }
        advanceUntilIdle()
        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 1) { notifier.cancelCreated("m1") }
    }

    @Test
    fun `a server error on undo is reported as failed, not unconfirmed`() = runTest {
        coEvery { creator.undo("m1") } throws IllegalStateException("boom")
        val runner = runner()

        runner.undo("m1")
        advanceUntilIdle()

        verify(exactly = 1) { notifier.showUndoResult(UndoOutcome.FAILED) }
        verify(exactly = 0) { notifier.showUndoResult(UndoOutcome.UNCONFIRMED) }
    }

    @Test
    fun `undo receiver forwards generation extra and rejects pre-upgrade intent without generation`() {
        val mockRunner = mockk<QuickMaskRunner>(relaxed = true)
        val completedJob = Job().apply { complete() }
        every { mockRunner.undo(any(), any()) } returns completedJob

        val validIntent = mockk<Intent> {
            every { getStringExtra(EXTRA_QUICK_MASK_ID) } returns "mask-9"
            every { hasExtra(EXTRA_QUICK_MASK_GENERATION) } returns true
            every { getLongExtra(EXTRA_QUICK_MASK_GENERATION, -1L) } returns 5L
        }
        var finished = false
        assertTrue(QuickMaskUndoReceiver.dispatch(validIntent, mockRunner) { finished = true })
        assertTrue(finished)
        verify(exactly = 1) { mockRunner.undo(id = "mask-9", expectedGeneration = 5L) }

        val legacyIntent = mockk<Intent> {
            every { getStringExtra(EXTRA_QUICK_MASK_ID) } returns "mask-legacy"
            every { hasExtra(EXTRA_QUICK_MASK_GENERATION) } returns false
        }
        assertFalse(QuickMaskUndoReceiver.dispatch(legacyIntent, mockRunner) {})
        verify(exactly = 1) { mockRunner.cancelStaleNotification("mask-legacy") }
        verify(exactly = 0) { mockRunner.undo(id = "mask-legacy", expectedGeneration = any()) }
    }

    @Test
    fun `stale account generation undo cancels notification without destroying or posting undo result`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val genA = sessionRepo.accountGeneration
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)
        val runner = QuickMaskRunner(
            context = mockk<Context>(relaxed = true),
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
        )

        runner.undo(id = "m1", expectedGeneration = genA)
        advanceUntilIdle()

        verify(exactly = 1) { notifier.cancelCreated("m1") }
        coVerify(exactly = 0) { creator.undo(any(), any()) }
        verify(exactly = 0) { notifier.showUndoResult(any()) }
    }

    @Test
    fun `deliverCreated forwards account generation and disables background actions when app lock is armed`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        assertTrue(sessionRepo.signIn("token-account-a").isSuccess)
        val gen = sessionRepo.accountGeneration
        coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Created(
            id = "m-locked",
            email = "locked@fastmail.com",
            accountGeneration = gen,
        )
        val nonceStore = QuickMaskNonceStore()
        val runner = QuickMaskRunner(
            context = mockk<Context>(relaxed = true),
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = nonceStore,
            sessionRepository = sessionRepo,
            appLockSetting = FakeAppLockSetting(enabled = true),
        )

        assertTrue(runner.resumeAfterUnlock(nonceStore.issue()))
        advanceUntilIdle()

        verify(exactly = 1) {
            notifier.showCreated(
                id = "m-locked",
                copied = false,
                accountGeneration = gen,
                allowBackgroundActions = false,
            )
        }
    }
}
