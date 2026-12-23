package com.fastmask.quickmask

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.fastmask.R
import com.fastmask.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMaskResumeAfterUnlockTest {

    private val creator = mockk<QuickMaskCreator>()
    private val notifier = mockk<QuickMaskNotifier>(relaxed = true)
    private val nonceStore = QuickMaskNonceStore()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun runner(context: Context = mockk<Context>(relaxed = true)) = QuickMaskRunner(
        context = context,
        quickMaskCreator = creator,
        notifier = notifier,
        dispatcher = mainDispatcherRule.dispatcher,
        nonceStore = nonceStore,
    )

    @Test
    fun `LockRequired hands off CreateMask, DemoMode hands off OpenSignIn, and NotSignedIn hands off OpenApp`() = runTest {
        val runner = runner()

        coEvery { creator.create() } returns QuickMaskResult.LockRequired
        var lockTarget: AppHandOffTarget? = null
        runner.createFromTile { target ->
            lockTarget = target
            true
        }
        advanceUntilIdle()
        assertTrue("LockRequired must hand off CreateMask", lockTarget is AppHandOffTarget.CreateMask)
        assertTrue(nonceStore.contains((lockTarget as AppHandOffTarget.CreateMask).nonce))

        coEvery { creator.create() } returns QuickMaskResult.NotSignedIn
        var signedOutTarget: AppHandOffTarget? = null
        runner.createFromTile { target ->
            signedOutTarget = target
            true
        }
        advanceUntilIdle()
        assertEquals("NotSignedIn must keep a plain app handoff", AppHandOffTarget.OpenApp, signedOutTarget)

        coEvery { creator.create() } returns QuickMaskResult.DemoMode
        var demoTarget: AppHandOffTarget? = null
        runner.createFromTile { target ->
            demoTarget = target
            true
        }
        advanceUntilIdle()
        assertTrue("DemoMode must hand off OpenSignIn with a nonce", demoTarget is AppHandOffTarget.OpenSignIn)
        assertTrue(nonceStore.contains((demoTarget as AppHandOffTarget.OpenSignIn).nonce))
    }

    @Test
    fun `failed handoff revokes the issued nonce and reports failure`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.LockRequired
        val runner = runner()

        var issuedNonce: String? = null
        runner.createFromTile { target ->
            issuedNonce = target.nonce
            false
        }
        advanceUntilIdle()

        assertNotNull(issuedNonce)
        assertFalse("unused nonce must be revoked when handoff fails", nonceStore.contains(issuedNonce))
        verify(exactly = 1) { notifier.showFailure(R.string.error_generic) }

        coEvery { creator.create() } returns QuickMaskResult.DemoMode
        var demoNonce: String? = null
        runner.createFromTile { target ->
            demoNonce = (target as AppHandOffTarget.OpenSignIn).nonce
            false
        }
        advanceUntilIdle()

        assertNotNull(demoNonce)
        assertFalse("unused demo sign-in nonce must be revoked when handoff fails", nonceStore.contains(demoNonce))
        verify(exactly = 2) { notifier.showFailure(R.string.error_generic) }
    }

    @Test
    fun `resumeAfterUnlock consumes valid nonce, creates mask, copies email, notifies, and rejects replay`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Created(
                id = "m-unlock",
                email = "unlocked@fastmail.com",
            )
            val runner = runner(context)
            val nonce = nonceStore.issue()

            assertTrue(runner.resumeAfterUnlock(nonce))
            advanceUntilIdle()

            coVerify(exactly = 1) { creator.createAfterUnlock() }
            verify(exactly = 1) { clipboard.setPrimaryClip(any()) }
            verify(exactly = 1) { notifier.showCreated(id = "m-unlock", copied = true) }

            // Replaying the same nonce must do nothing.
            assertFalse(runner.resumeAfterUnlock(nonce))
            advanceUntilIdle()
            coVerify(exactly = 1) { creator.createAfterUnlock() }
        } finally {
            unmockkStatic(ClipData::class)
        }
    }

    @Test
    fun `resumeAfterUnlock rejects forged nonce without creating a mask`() = runTest {
        val runner = runner()

        assertFalse(runner.resumeAfterUnlock("forged-nonce"))
        advanceUntilIdle()

        coVerify(exactly = 0) { creator.createAfterUnlock() }
        verify(exactly = 0) { notifier.showCreated(any(), any()) }
        verify(exactly = 0) { notifier.showFailure(any()) }
    }

    @Test
    fun `resumeAfterUnlock notifies error when authenticated creation fails`() = runTest {
        coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Failed(IOException("offline"))
        val runner = runner()
        val nonce = nonceStore.issue()

        assertTrue(runner.resumeAfterUnlock(nonce))
        advanceUntilIdle()

        verify(exactly = 1) { notifier.showFailure(R.string.error_network, FailureRecovery.RETRY) }
        verify(exactly = 0) { notifier.showCreated(any(), any()) }
    }

    @Test
    fun `resumeAfterUnlock called during LockRequired handoff queues and creates mask once handoff finishes`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            coEvery { creator.create() } returns QuickMaskResult.LockRequired
            coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Created(
                id = "m-handoff-race",
                email = "race@fastmail.com",
            )
            val runner = runner(context)
            var resumedDuringHandoff = false
            var issuedNonce: String? = null

            runner.createFromTile { target ->
                val nonce = (target as AppHandOffTarget.CreateMask).nonce
                issuedNonce = nonce
                // Simulate MainActivity resuming synchronously before launchCreate's finally clears createInFlight.
                resumedDuringHandoff = runner.resumeAfterUnlock(nonce)
                true
            }
            advanceUntilIdle()

            assertTrue("resumeAfterUnlock must accept and queue work while handoff is still in flight", resumedDuringHandoff)
            assertFalse("consumed nonce must not remain in store", nonceStore.contains(issuedNonce))
            coVerify(exactly = 1) { creator.createAfterUnlock() }
            verify(exactly = 1) { clipboard.setPrimaryClip(any()) }
            verify(exactly = 1) { notifier.showCreated(id = "m-handoff-race", copied = true) }
        } finally {
            unmockkStatic(ClipData::class)
        }
    }

    @Test
    fun `resumeAfterUnlock while busy queues once and does not consume a second nonce while already queued`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            val inFlightCreate = CompletableDeferred<QuickMaskResult>()
            coEvery { creator.create() } coAnswers { inFlightCreate.await() }
            coEvery { creator.createAfterUnlock() } returnsMany listOf(
                QuickMaskResult.Created(id = "m-queued-1", email = "queued1@fastmail.com"),
                QuickMaskResult.Created(id = "m-queued-2", email = "queued2@fastmail.com"),
            )
            val runner = runner(context)
            val firstNonce = nonceStore.issue()
            val secondNonce = nonceStore.issue()

            runner.createFromTile { true }
            advanceUntilIdle()

            // Runner is busy awaiting inFlightCreate: first resume is queued and consumes its nonce.
            assertTrue(runner.resumeAfterUnlock(firstNonce))
            assertFalse(nonceStore.contains(firstNonce))
            coVerify(exactly = 0) { creator.createAfterUnlock() }

            // A second resume while a resume is already queued must return false without consuming its nonce.
            assertFalse(runner.resumeAfterUnlock(secondNonce))
            assertTrue("unaccepted nonce must remain unconsumed", nonceStore.contains(secondNonce))
            assertFalse(runner.resumeAfterUnlock("forged-while-busy"))

            // Once the original create finishes, the queued authenticated create runs automatically.
            inFlightCreate.complete(QuickMaskResult.NotSignedIn)
            advanceUntilIdle()

            coVerify(exactly = 1) { creator.createAfterUnlock() }
            verify(exactly = 1) { notifier.showCreated(id = "m-queued-1", copied = true) }

            // Now that the runner is idle again, the unconsumed second nonce can still be redeemed.
            assertTrue(runner.resumeAfterUnlock(secondNonce))
            advanceUntilIdle()

            coVerify(exactly = 2) { creator.createAfterUnlock() }
            verify(exactly = 1) { notifier.showCreated(id = "m-queued-2", copied = true) }
        } finally {
            unmockkStatic(ClipData::class)
        }
    }

    @Test
    fun `postUnlockState transitions Idle to Creating to Created and resets on consume`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            val pendingCreate = CompletableDeferred<QuickMaskResult>()
            coEvery { creator.createAfterUnlock() } coAnswers { pendingCreate.await() }
            val runner = runner(context)
            val nonce = nonceStore.issue()

            assertEquals(QuickMaskPostUnlockState.Idle, runner.postUnlockState.value)

            assertTrue(runner.resumeAfterUnlock(nonce))
            assertEquals(QuickMaskPostUnlockState.Creating, runner.postUnlockState.value)

            pendingCreate.complete(QuickMaskResult.Created(id = "m-state", email = "state@fastmail.com"))
            advanceUntilIdle()

            val settled = runner.postUnlockState.value
            assertTrue("expected Created state, got $settled", settled is QuickMaskPostUnlockState.Created)
            val created = settled as QuickMaskPostUnlockState.Created
            assertEquals("m-state", created.id)
            assertEquals("state@fastmail.com", created.email)

            // Consuming a different/stale state must not clear the current state.
            runner.consumePostUnlockState(QuickMaskPostUnlockState.Creating)
            assertEquals(created, runner.postUnlockState.value)

            // Consuming the current state returns to Idle.
            runner.consumePostUnlockState(created)
            assertEquals(QuickMaskPostUnlockState.Idle, runner.postUnlockState.value)
        } finally {
            unmockkStatic(ClipData::class)
        }
    }

    @Test
    fun `postUnlockState transitions to Failed on error and back to Idle on non-account results`() = runTest {
        coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Failed(IOException("offline"))
        val runner = runner()

        // Rejected nonce leaves state Idle.
        assertFalse(runner.resumeAfterUnlock("forged-nonce"))
        assertEquals(QuickMaskPostUnlockState.Idle, runner.postUnlockState.value)

        // Failure emits Failed with mapped messageRes.
        val failNonce = nonceStore.issue()
        assertTrue(runner.resumeAfterUnlock(failNonce))
        assertEquals(QuickMaskPostUnlockState.Creating, runner.postUnlockState.value)
        advanceUntilIdle()

        val failed = runner.postUnlockState.value
        assertTrue("expected Failed state, got $failed", failed is QuickMaskPostUnlockState.Failed)
        assertEquals(R.string.error_network, (failed as QuickMaskPostUnlockState.Failed).messageRes)
        runner.consumePostUnlockState(failed)
        assertEquals(QuickMaskPostUnlockState.Idle, runner.postUnlockState.value)

        // Signed-out / demo results must not leave postUnlockState stuck in Creating.
        coEvery { creator.createAfterUnlock() } returns QuickMaskResult.NotSignedIn
        val signedOutNonce = nonceStore.issue()
        assertTrue(runner.resumeAfterUnlock(signedOutNonce))
        assertEquals(QuickMaskPostUnlockState.Creating, runner.postUnlockState.value)
        advanceUntilIdle()
        assertEquals(QuickMaskPostUnlockState.Idle, runner.postUnlockState.value)
    }

    @Test
    fun `postUnlockState shows Creating immediately when resumeAfterUnlock queues behind in-flight work`() = runTest {
        val clipboard = mockk<ClipboardManager>(relaxed = true)
        val context = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        }
        mockkStatic(ClipData::class)
        try {
            every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
            val inFlightCreate = CompletableDeferred<QuickMaskResult>()
            coEvery { creator.create() } coAnswers { inFlightCreate.await() }
            coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Created(
                id = "m-queued-state",
                email = "queued.state@fastmail.com",
            )
            val runner = runner(context)
            val nonce = nonceStore.issue()

            runner.createFromTile { true }
            advanceUntilIdle()

            assertTrue(runner.resumeAfterUnlock(nonce))
            assertEquals(QuickMaskPostUnlockState.Creating, runner.postUnlockState.value)

            inFlightCreate.complete(QuickMaskResult.NotSignedIn)
            advanceUntilIdle()

            val settled = runner.postUnlockState.value
            assertTrue("expected Created state, got $settled", settled is QuickMaskPostUnlockState.Created)
            assertEquals("m-queued-state", (settled as QuickMaskPostUnlockState.Created).id)
        } finally {
            unmockkStatic(ClipData::class)
        }
    }
}
