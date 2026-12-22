package com.fastmask.data.review

import android.app.Activity
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewPrompterTest {

    private var created = 0
    private var asked = false
    private var purchaseAsked = false
    private val preferences = mockk<ReviewPreferences> {
        coEvery { createdMasks() } answers { created }
        coEvery { alreadyAsked() } answers { asked }
        coEvery { recordMaskCreated() } answers { ++created }
        coEvery { markAsked() } answers { asked = true }
        coEvery { purchaseAsked() } answers { purchaseAsked }
        coEvery { markPurchaseAsked() } answers { purchaseAsked = true }
    }

    private val session = mockk<SessionRepository>()
    private var shown = true
    private val launcher = object : ReviewLauncher {
        override suspend fun launch(activity: Activity): Boolean = shown
    }

    private fun prompter(demo: Boolean = false): ReviewPrompter {
        coEvery { session.current() } returns if (demo) Session.DEMO else Session.ACCOUNT
        return ReviewPrompter(preferences, session, launcher)
    }

    @Test
    fun `due only after the third created mask`() = runTest {
        val p = prompter()
        p.onMaskCreated(); p.onMaskCreated()
        assertFalse(p.due.value)
        p.onMaskCreated()
        assertTrue(p.due.value)
    }

    @Test
    fun `demo masks are not counted`() = runTest {
        val p = prompter(demo = true)
        repeat(5) { p.onMaskCreated() }
        assertFalse(p.due.value)
        coVerify(exactly = 0) { preferences.recordMaskCreated() }
    }

    @Test
    fun `a shown card is latched and never asked again`() = runTest {
        val p = prompter()
        repeat(3) { p.onMaskCreated() }
        p.launch(mockk(relaxed = true))
        assertTrue(asked)
        assertFalse(p.due.value)
        p.onMaskCreated()
        assertFalse(p.due.value)
    }

    @Test
    fun `whenReady does not cancel the launch when launch lowers due`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val slow = object : ReviewLauncher {
            override suspend fun launch(activity: Activity): Boolean = gate.await()
        }
        coEvery { session.current() } returns Session.ACCOUNT
        val p = ReviewPrompter(preferences, session, slow)
        val activity = mockk<Activity>(relaxed = true)

        backgroundScope.launch { p.whenReady(MutableStateFlow(false)) { p.launch(activity) } }
        repeat(3) { p.onMaskCreated() }
        runCurrent()
        assertFalse("launch is in flight", p.due.value)
        gate.complete(true)
        runCurrent()

        assertTrue("the shown card must be latched", asked)
    }

    @Test
    fun `a card Play refused is not latched`() = runTest {
        shown = false
        val p = prompter()
        repeat(3) { p.onMaskCreated() }
        p.launch(mockk(relaxed = true))
        assertFalse(asked)
        p.onMaskCreated()
        assertTrue(p.due.value)
    }

    @Test
    fun `a mask created while the card is up does not re-arm after it was shown`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val slow = object : ReviewLauncher {
            override suspend fun launch(activity: Activity): Boolean = gate.await()
        }
        coEvery { session.current() } returns Session.ACCOUNT
        val p = ReviewPrompter(preferences, session, slow)
        repeat(3) { p.onMaskCreated() }

        val job = launch { p.launch(mockk(relaxed = true)) }
        runCurrent()
        p.onMaskCreated()
        assertTrue("re-armed while the card was up", p.due.value)
        gate.complete(true)
        job.join()

        assertTrue(asked)
        assertFalse(p.due.value)
    }

    @Test
    fun `a second launch while one is in flight does not open a second card`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Boolean>()
        var launches = 0
        val slow = object : ReviewLauncher {
            override suspend fun launch(activity: Activity): Boolean {
                launches++
                return gate.await()
            }
        }
        coEvery { session.current() } returns Session.ACCOUNT
        val p = ReviewPrompter(preferences, session, slow)

        val first = launch { p.launch(mockk(relaxed = true)) }
        runCurrent()
        p.launch(mockk(relaxed = true))
        gate.complete(true)
        first.join()

        assertEquals(1, launches)
    }

    @Test
    fun `a confirmed Pro purchase makes the card due at once and a shown card latches both asks`() = runTest {
        val p = prompter()
        p.onProPurchased()
        assertTrue(p.due.value)
        p.launch(mockk(relaxed = true))
        assertTrue(purchaseAsked)
        assertTrue(asked)
        assertFalse(p.due.value)
        p.onProPurchased()
        assertFalse(p.due.value)
    }

    @Test
    fun `the purchase ask is once per install and not in demo`() = runTest {
        val demo = prompter(demo = true)
        demo.onProPurchased()
        assertFalse(demo.due.value)
        purchaseAsked = true
        val p = prompter()
        p.onProPurchased()
        assertFalse(p.due.value)
    }

    @Test
    fun `a card Play refused after a purchase is not latched`() = runTest {
        shown = false
        val p = prompter()
        p.onProPurchased()
        p.launch(mockk(relaxed = true))
        assertFalse(purchaseAsked)
    }

    @Test
    fun `fresh prompter hydrates due when persisted masks reach threshold in real account`() = runTest {
        created = 3
        asked = false
        val fresh = prompter()

        assertFalse(fresh.due.value)
        fresh.hydrate()
        assertTrue(fresh.due.value)
    }

    @Test
    fun `hydrate does not arm due before threshold or after already asked`() = runTest {
        created = 2
        val underThreshold = prompter()
        underThreshold.hydrate()
        assertFalse(underThreshold.due.value)

        created = 3
        val eligible = prompter()
        eligible.hydrate()
        assertTrue(eligible.due.value)

        eligible.launch(mockk(relaxed = true))
        assertTrue(asked)
        assertFalse(eligible.due.value)

        // Subsequent RESUMED hydrations must not re-arm due once latched.
        val afterProcessDeath = prompter()
        afterProcessDeath.hydrate()
        assertFalse(afterProcessDeath.due.value)
    }

    @Test
    fun `hydrate does not arm due in demo or signed-out sessions`() = runTest {
        created = 5
        asked = false

        val demo = prompter(demo = true)
        demo.hydrate()
        assertFalse(demo.due.value)

        coEvery { session.current() } returns Session.SIGNED_OUT
        val signedOut = ReviewPrompter(preferences, session, launcher)
        signedOut.hydrate()
        assertFalse(signedOut.due.value)
    }

    @Test
    fun `hydrate preserves pending purchase prompt when mask count is below threshold`() = runTest {
        created = 0
        asked = false
        val p = prompter()
        p.onProPurchased()
        assertTrue(p.due.value)

        p.hydrate()
        assertTrue(p.due.value)
    }

    @Test
    fun `hydrate swallows preference read failures`() = runTest {
        val brokenPrefs = mockk<ReviewPreferences> {
            coEvery { alreadyAsked() } throws RuntimeException("disk error")
            coEvery { createdMasks() } throws RuntimeException("disk error")
        }
        coEvery { session.current() } returns Session.ACCOUNT
        val p = ReviewPrompter(brokenPrefs, session, launcher)

        p.hydrate()
        assertFalse(p.due.value)
    }
}
