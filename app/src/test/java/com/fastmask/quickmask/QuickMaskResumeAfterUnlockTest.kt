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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMaskResumeAfterUnlockTest {
    private val creator = mockk<QuickMaskCreator>()
    private val notifier = mockk<QuickMaskNotifier>(relaxed = true)
    private val nonceStore = QuickMaskNonceStore()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun runner(context: Context = mockk<Context>(relaxed = true)) =
        QuickMaskRunner(
            context = context,
            quickMaskCreator = creator,
            notifier = notifier,
            dispatcher = mainDispatcherRule.dispatcher,
            nonceStore = nonceStore,
        )

    @Test
    fun `LockRequired hands off with a valid one-time nonce while NotSignedIn and DemoMode do not`() =
        runTest {
            val runner = runner()

            coEvery { creator.create() } returns QuickMaskResult.LockRequired
            var lockNonce: String? = null
            runner.createFromTile { nonce ->
                lockNonce = nonce
                true
            }
            advanceUntilIdle()
            assertNotNull("LockRequired must attach a pending quick mask nonce", lockNonce)
            assertTrue(nonceStore.contains(lockNonce))

            coEvery { creator.create() } returns QuickMaskResult.NotSignedIn
            var signedOutNonce: String? = "sentinel"
            runner.createFromTile { nonce ->
                signedOutNonce = nonce
                true
            }
            advanceUntilIdle()
            assertNull("NotSignedIn must keep a plain app handoff", signedOutNonce)

            coEvery { creator.create() } returns QuickMaskResult.DemoMode
            var demoNonce: String? = "sentinel"
            runner.createFromTile { nonce ->
                demoNonce = nonce
                true
            }
            advanceUntilIdle()
            assertNull("DemoMode must keep a plain app handoff", demoNonce)
        }

    @Test
    fun `failed handoff revokes the issued nonce and reports failure`() =
        runTest {
            coEvery { creator.create() } returns QuickMaskResult.LockRequired
            val runner = runner()

            var issuedNonce: String? = null
            runner.createFromTile { nonce ->
                issuedNonce = nonce
                false
            }
            advanceUntilIdle()

            assertNotNull(issuedNonce)
            assertFalse("unused nonce must be revoked when handoff fails", nonceStore.contains(issuedNonce))
            verify(exactly = 1) { notifier.showFailure(R.string.error_generic) }
        }

    @Test
    fun `resumeAfterUnlock consumes valid nonce, creates mask, copies email, notifies, and rejects replay`() =
        runTest {
            val clipboard = mockk<ClipboardManager>(relaxed = true)
            val context =
                mockk<Context>(relaxed = true) {
                    every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
                }
            mockkStatic(ClipData::class)
            try {
                every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
                coEvery { creator.createAfterUnlock() } returns
                    QuickMaskResult.Created(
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
    fun `resumeAfterUnlock rejects forged nonce without creating a mask`() =
        runTest {
            val runner = runner()

            assertFalse(runner.resumeAfterUnlock("forged-nonce"))
            advanceUntilIdle()

            coVerify(exactly = 0) { creator.createAfterUnlock() }
            verify(exactly = 0) { notifier.showCreated(any(), any()) }
            verify(exactly = 0) { notifier.showFailure(any()) }
        }

    @Test
    fun `resumeAfterUnlock notifies error when authenticated creation fails`() =
        runTest {
            coEvery { creator.createAfterUnlock() } returns QuickMaskResult.Failed(IOException("offline"))
            val runner = runner()
            val nonce = nonceStore.issue()

            assertTrue(runner.resumeAfterUnlock(nonce))
            advanceUntilIdle()

            verify(exactly = 1) { notifier.showFailure(R.string.error_network) }
            verify(exactly = 0) { notifier.showCreated(any(), any()) }
        }

    @Test
    fun `resumeAfterUnlock called during LockRequired handoff queues and creates mask once handoff finishes`() =
        runTest {
            val clipboard = mockk<ClipboardManager>(relaxed = true)
            val context =
                mockk<Context>(relaxed = true) {
                    every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
                }
            mockkStatic(ClipData::class)
            try {
                every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
                coEvery { creator.create() } returns QuickMaskResult.LockRequired
                coEvery { creator.createAfterUnlock() } returns
                    QuickMaskResult.Created(
                        id = "m-handoff-race",
                        email = "race@fastmail.com",
                    )
                val runner = runner(context)
                var resumedDuringHandoff = false
                var issuedNonce: String? = null

                runner.createFromTile { nonce ->
                    issuedNonce = nonce
                    // Simulate MainActivity resuming synchronously before launchCreate's finally clears createInFlight.
                    resumedDuringHandoff = runner.resumeAfterUnlock(requireNotNull(nonce))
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
    fun `resumeAfterUnlock while busy queues once and does not consume a second nonce while already queued`() =
        runTest {
            val clipboard = mockk<ClipboardManager>(relaxed = true)
            val context =
                mockk<Context>(relaxed = true) {
                    every { getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
                }
            mockkStatic(ClipData::class)
            try {
                every { ClipData.newPlainText(any(), any()) } returns mockk<ClipData>(relaxed = true)
                val inFlightCreate = CompletableDeferred<QuickMaskResult>()
                coEvery { creator.create() } coAnswers { inFlightCreate.await() }
                coEvery { creator.createAfterUnlock() } returnsMany
                    listOf(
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
}
