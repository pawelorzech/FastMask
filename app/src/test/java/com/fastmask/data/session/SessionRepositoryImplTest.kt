@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.data.session

import android.content.Context
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

class SessionRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private var hasToken = false
    private var storedDemo = false

    private val tokenStorage = mockk<TokenStorage> {
        every { hasToken() } answers { hasToken }
        every { saveToken(any()) } answers { hasToken = true }
        every { clearToken() } answers { hasToken = false }
    }
    private val jmapApi = mockk<JmapApi> {
        justRun { clearSession() }
        coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
    }
    private val store = mockk<SessionStore> {
        coEvery { isDemo() } answers { storedDemo }
        coEvery { startDemo() } answers { storedDemo = true }
        coEvery { endDemo() } answers { storedDemo = false }
        every { tutorialCompleted } returns flowOf(false)
        coJustRun { completeTutorial() }
    }
    private val maskCache = mockk<MaskedEmailCache>(relaxed = true)
    private val pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true)
    private val watchedMasksStore = mockk<com.fastmask.data.local.WatchedMasksStore>(relaxed = true)
    private val watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler()
    private val watchedMaskAlertNotifier = com.fastmask.testutil.FakeWatchedMaskAlertNotifier()
    private val widgetSetting = FakeWidgetSetting(show = true)
    private val demoRepository = DemoMaskedEmailRepositoryImpl()

    private val exportCache: ExportCache by lazy {
        ExportCache(mockk<Context> { every { cacheDir } returns temp.newFolder("cache") }, Dispatchers.Unconfined)
    }

    /** An export of the previous account's masks, written the way the app writes one. */
    private suspend fun writeExport(): File =
        (exportCache.export { Result.success(emptyList()) } as ExportOutcome.Written).file

    private fun repository() = SessionRepositoryImpl(
        tokenStorage = tokenStorage,
        jmapApi = jmapApi,
        store = store,
        demoRepository = demoRepository,
        exportCache = exportCache,
        maskCache = maskCache,
        pinnedMasksStore = pinnedMasksStore,
        watchedMasksStore = watchedMasksStore,
        watchedMaskSyncScheduler = watchedMaskSyncScheduler,
        watchedMaskAlertNotifier = watchedMaskAlertNotifier,
        widgetSetting = widgetSetting,
        ioDispatcher = UnconfinedTestDispatcher(),
    )

    @Test
    fun `a stored demo is signed in without opening encrypted token storage`() = runTest {
        storedDemo = true

        assertEquals(Session.DEMO, repository().current())
        verify(exactly = 0) { tokenStorage.hasToken() }
    }

    @Test
    fun `a stored token is the real account`() = runTest {
        hasToken = true

        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `nothing stored is signed out`() = runTest {
        assertEquals(Session.SIGNED_OUT, repository().current())
    }

    @Test
    fun `an unreadable mode preference falls back to the real account, never the demo`() = runTest {
        coEvery { store.isDemo() } throws java.io.IOException("unreadable")
        hasToken = true

        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `sign in stores the token and publishes the account`() = runTest {
        val repository = repository()

        assertTrue(repository.signIn("fmu1-token").isSuccess)

        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `a rejected token stores nothing and stays signed out`() = runTest {
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))
        val repository = repository()

        assertTrue(repository.signIn("bad").isFailure)

        assertFalse(hasToken)
        assertEquals(Session.SIGNED_OUT, repository.current())
    }

    @Test
    fun `sign in drops the previous account's exports and snapshot`() = runTest {
        val export = writeExport()

        repository().signIn("fmu1-token")

        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
    }

    @Test
    fun `sign out drops the token, exports and snapshot`() = runTest {
        hasToken = true
        val repository = repository()
        val export = writeExport()

        repository.signOut()

        assertFalse(hasToken)
        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
        verify { jmapApi.clearSession() }
        assertEquals(Session.SIGNED_OUT, repository.session.value)
    }

    @Test
    fun `sign out turns widget addresses off for the next account`() = runTest {
        hasToken = true

        repository().signOut()

        assertFalse(widgetSetting.showAddresses.first())
    }

    @Test
    fun `sign in turns off widget addresses left by an account that never signed out`() = runTest {
        repository().signIn("fmu1-token")

        assertFalse(widgetSetting.showAddresses.first())
    }

    @Test
    fun `a rejected token keeps the widget choice`() = runTest {
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))

        repository().signIn("bad")

        assertTrue(widgetSetting.showAddresses.first())
    }

    @Test
    fun `signing out of the demo ends it`() = runTest {
        val repository = repository()
        repository.enterDemo()

        repository.signOut()

        assertFalse(storedDemo)
        assertEquals(Session.SIGNED_OUT, repository.current())
    }

    @Test
    fun `every demo starts from the seed list`() = runTest {
        val repository = repository()
        repository.enterDemo()
        // Entering re-dates the seeds from "now", so compare which masks there are, not their ages.
        val seed = demoRepository.getMaskedEmails().getOrThrow().map { it.id }
        demoRepository.createMaskedEmail(CreateMaskedEmailParams())
        repository.signOut()

        repository.enterDemo()

        assertEquals(seed, demoRepository.getMaskedEmails().getOrThrow().map { it.id })
        assertEquals(Session.DEMO, repository.session.value)
    }

    @Test
    fun `cold start in demo loads persisted tutorialCompleted before first composition`() = runTest {
        storedDemo = true
        every { store.tutorialCompleted } returns flowOf(true)
        val repository = repository()

        assertEquals(Session.DEMO, repository.current())
        assertTrue(repository.tutorialCompleted.value)
    }

    @Test
    fun `enterDemo resets tutorialCompleted and completeTutorial sets it`() = runTest {
        val repository = repository()
        assertTrue(repository.tutorialCompleted.value)

        repository.enterDemo()
        assertFalse(repository.tutorialCompleted.value)

        repository.completeTutorial()
        assertTrue(repository.tutorialCompleted.value)
    }

    @Test
    fun `signing in ends a stored demo so the next cold start is the account`() = runTest {
        storedDemo = true

        assertTrue(repository().signIn("fmu1-token").isSuccess)

        assertFalse(storedDemo)
        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `a rejected sign in leaves a stored demo alone`() = runTest {
        storedDemo = true
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))

        assertTrue(repository().signIn("bad").isFailure)

        assertTrue(storedDemo)
    }

    @Test
    fun `entering the demo drops a stored token`() = runTest {
        hasToken = true

        repository().enterDemo()

        assertFalse(hasToken)
    }

    @Test
    fun `entering the demo while signed in drops the account's exports and snapshot`() = runTest {
        hasToken = true
        val export = writeExport()

        repository().enterDemo()

        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
        verify { jmapApi.clearSession() }
    }

    @Test
    fun `sign in saves the token before ending the demo`() = runTest {
        storedDemo = true
        val order = mutableListOf<String>()
        every { tokenStorage.saveToken(any()) } answers { order += "save"; hasToken = true }
        coEvery { store.endDemo() } answers { order += "endDemo"; storedDemo = false }

        repository().signIn("fmu1-token")

        assertEquals(listOf("save", "endDemo"), order)
    }

    @Test
    fun `sign in rethrows cancellation instead of returning it as a failure`() = runTest {
        coEvery { store.endDemo() } throws kotlinx.coroutines.CancellationException("cancelled")

        val thrown = runCatching { repository().signIn("fmu1-token") }.exceptionOrNull()

        assertTrue(thrown is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun `successful sign in keeps the validated JMAP session instead of clearing it`() = runTest {
        val export = writeExport()

        assertTrue(repository().signIn("fmu1-token").isSuccess)

        assertFalse(export.exists())
        verify { maskCache.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
    }

    @Test
    fun `network failure during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("offline"))

        assertTrue(repository.signIn("fmu1-new-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        coVerify(exactly = 0) { pinnedMasksStore.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `rejected token during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        coEvery { jmapApi.getSession(any()) } returns Result.failure(AuthRejectedException())

        assertTrue(repository.signIn("fmu1-bad-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        coVerify(exactly = 0) { pinnedMasksStore.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `token storage failure during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        every { tokenStorage.saveToken(any()) } throws java.io.IOException("keystore unavailable")

        assertTrue(repository.signIn("fmu1-new-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `sign out clears watched masks, cancels alerts and background sync, and advances account generation`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genBefore = repository.accountGeneration

        repository.signOut()

        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(1, watchedMaskAlertNotifier.cancelAllCalls)
        assertTrue(repository.accountGeneration > genBefore)
    }

    @Test
    fun `sign in to another account cancels stale alerts and advances account generation`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genBefore = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-account-b").isSuccess)

        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(1, watchedMaskAlertNotifier.cancelAllCalls)
        assertTrue(repository.accountGeneration > genBefore)
    }

    @Test
    fun `current and currentSnapshot complete immediately while withCurrentAccount is suspended`() = runTest {
        hasToken = true
        val repository = repository()
        val initial = repository.currentSnapshot()
        assertEquals(Session.ACCOUNT, initial.session)

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val activeOp = launch {
            repository.withCurrentAccount(initial.accountGeneration) {
                entered.complete(Unit)
                release.await()
            }
        }
        entered.await()

        // Lock-free reads must return immediately without blocking on the active shared lease.
        assertEquals(Session.ACCOUNT, repository.current())
        assertEquals(initial, repository.currentSnapshot())

        release.complete(Unit)
        activeOp.join()
    }

    @Test
    fun `concurrent cold-start callers read storage only once and observe initialized snapshot`() = runTest {
        hasToken = true
        val readCalls = AtomicInteger(0)
        val firstReadStarted = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()

        coEvery { store.isDemo() } coAnswers {
            readCalls.incrementAndGet()
            firstReadStarted.complete(Unit)
            releaseRead.await()
            false
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = store,
            demoRepository = demoRepository,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedMasksStore,
            watchedMasksStore = watchedMasksStore,
            watchedMaskSyncScheduler = watchedMaskSyncScheduler,
            watchedMaskAlertNotifier = watchedMaskAlertNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = dispatcher,
        )

        val first = async { repository.currentSnapshot() }
        val second = async { repository.currentSnapshot() }
        val third = async { repository.current() }
        runCurrent()
        firstReadStarted.await()

        releaseRead.complete(Unit)
        val s1 = first.await()
        val s2 = second.await()
        val s3 = third.await()

        assertEquals(1, readCalls.get())
        assertEquals(Session.ACCOUNT, s1.session)
        assertEquals(s1, s2)
        assertEquals(Session.ACCOUNT, s3)
    }

    @Test
    fun `two withCurrentAccount blocks run concurrently while signOut waits for both before clearing caches`() = runTest {
        hasToken = true
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = store,
            demoRepository = demoRepository,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedMasksStore,
            watchedMasksStore = watchedMasksStore,
            watchedMaskSyncScheduler = watchedMaskSyncScheduler,
            watchedMaskAlertNotifier = watchedMaskAlertNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = dispatcher,
        )
        val initial = repository.currentSnapshot()
        assertEquals(Session.ACCOUNT, initial.session)

        val op1Entered = CompletableDeferred<Unit>()
        val op2Entered = CompletableDeferred<Unit>()
        val releaseOp1 = CompletableDeferred<Unit>()
        val releaseOp2 = CompletableDeferred<Unit>()

        val op1 = launch {
            repository.withCurrentAccount(initial.accountGeneration) {
                op1Entered.complete(Unit)
                releaseOp1.await()
            }
        }
        val op2 = launch {
            repository.withCurrentAccount(initial.accountGeneration) {
                op2Entered.complete(Unit)
                releaseOp2.await()
            }
        }
        runCurrent()

        // Both shared leases are active simultaneously.
        assertTrue(op1Entered.isCompleted)
        assertTrue(op2Entered.isCompleted)

        val signOutJob = launch {
            repository.signOut()
        }
        runCurrent()

        // signOut must wait for both active shared leases before clearing caches or advancing generation.
        assertEquals(initial.accountGeneration, repository.accountGeneration)
        verify(exactly = 0) { maskCache.clear() }
        assertEquals(0, watchedMaskSyncScheduler.cancelCalls)

        // A new withCurrentAccount arriving after signOut is queued must wait behind signOut
        // and observe the new generation/SIGNED_OUT state (returning null).
        val staleResult = async {
            repository.withCurrentAccount(initial.accountGeneration) { "should-not-run" }
        }
        runCurrent()
        assertFalse(staleResult.isCompleted)

        releaseOp1.complete(Unit)
        runCurrent()
        // Still waiting for op2.
        assertEquals(initial.accountGeneration, repository.accountGeneration)
        verify(exactly = 0) { maskCache.clear() }

        releaseOp2.complete(Unit)
        runCurrent()

        signOutJob.join()
        op1.join()
        op2.join()

        assertNull(staleResult.await())
        assertEquals(Session.SIGNED_OUT, repository.current())
        assertTrue(repository.accountGeneration > initial.accountGeneration)
        verify(exactly = 1) { maskCache.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
    }

    @Test
    fun `lock-free reads and shared leases eliminate cross-operation contention latency`() = runTest {
        hasToken = true
        val repository = repository()
        val initial = repository.currentSnapshot()
        val simulatedIoDelayMs = 40L
        val parallelSharedOps = 4
        val concurrentReads = 20

        // Baseline: single global Mutex serializing both withCurrentAccount and current() calls.
        val globalMutex = Mutex()
        val baselineNs = measureNanoTime {
            val ops = List(parallelSharedOps) {
                async(Dispatchers.Default) {
                    globalMutex.withLock {
                        delay(simulatedIoDelayMs)
                    }
                }
            }
            val reads = List(concurrentReads) {
                async(Dispatchers.Default) {
                    globalMutex.withLock { Session.ACCOUNT }
                }
            }
            ops.awaitAll()
            reads.awaitAll()
        }

        // New design: lock-free current() + concurrent shared leases in withCurrentAccount().
        val optimizedNs = measureNanoTime {
            val ops = List(parallelSharedOps) {
                async(Dispatchers.Default) {
                    repository.withCurrentAccount(initial.accountGeneration) {
                        delay(simulatedIoDelayMs)
                    }
                }
            }
            val reads = List(concurrentReads) {
                async(Dispatchers.Default) {
                    repository.current()
                }
            }
            ops.awaitAll()
            reads.awaitAll()
        }

        assertTrue(
            "Expected shared-exclusive gate + lock-free reads (${optimizedNs / 1_000_000}ms) " +
                "to be significantly faster than serialized global mutex (${baselineNs / 1_000_000}ms)",
            optimizedNs * 2 < baselineNs,
        )
    }
}
