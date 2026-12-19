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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
    fun `LockRequired hands off with a valid one-time nonce while NotSignedIn and DemoMode do not`() = runTest {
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
    fun `failed handoff revokes the issued nonce and reports failure`() = runTest {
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

        verify(exactly = 1) { notifier.showFailure(R.string.error_network) }
        verify(exactly = 0) { notifier.showCreated(any(), any()) }
    }
}
