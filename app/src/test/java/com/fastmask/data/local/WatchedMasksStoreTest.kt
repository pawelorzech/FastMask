package com.fastmask.data.local

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fastmask.data.api.JmapApi
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WatchedMaskSyncScheduler
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class WatchedMasksStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val owner = "owner-hash-1"

    private fun newStore(scope: TestScope, name: String = "watched"): WatchedMasksStore {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope.backgroundScope,
            produceFile = { File(temp.root, "$name.preferences_pb") },
        )
        return WatchedMasksStore(dataStore)
    }

    private fun fakeTokenStorage(token: String? = "fmu1-test-token"): TokenStorage = mockk {
        every { getToken() } returns token
    }

    @Test
    fun `toggle seeds watermark from lastMessageAt and removes on second toggle`() = runTest(UnconfinedTestDispatcher()) {
        val store = newStore(this)
        val t1 = Instant.parse("2026-06-01T12:00:00Z")

        val (firstAdded, _) = store.toggleWatched(owner, "m1", t1.toEpochMilli())
        assertTrue(firstAdded)
        assertEquals(mapOf("m1" to t1.toEpochMilli()), store.readWatchedMasks(owner))

        val (secondAdded, _) = store.toggleWatched(owner, "m2", WatchedMasksStore.NO_MESSAGE_WATERMARK)
        assertTrue(secondAdded)
        assertEquals(
            mapOf("m1" to t1.toEpochMilli(), "m2" to -1L),
            store.watchedMasks { owner }.first(),
        )

        val (afterRemove, _) = store.toggleWatched(owner, "m1", t1.toEpochMilli())
        assertFalse(afterRemove)
        assertEquals(mapOf("m2" to -1L), store.readWatchedMasks(owner))
    }

    @Test
    fun `updateWatermarksAndPrune advances watermarks and removes invalid ids`() = runTest(UnconfinedTestDispatcher()) {
        val store = newStore(this, "prune")
        store.setWatched(owner, "m1", true, 100L)
        store.setWatched(owner, "m2", true, 200L)
        store.setWatched(owner, "m3", true, 300L)

        store.updateWatermarksAndPrune(
            owner = owner,
            updatedWatermarks = mapOf("m1" to 500L, "m3" to 900L),
            validNonArchivedIds = setOf("m1", "m2"),
        )

        assertEquals(mapOf("m1" to 500L, "m2" to 200L), store.readWatchedMasks(owner))
    }

    @Test
    fun `clear removes all watched entries`() = runTest(UnconfinedTestDispatcher()) {
        val store = newStore(this, "clear")
        store.setWatched(owner, "m1", true, 100L)
        store.setWatched(owner, "m2", true, 200L)

        store.clear()

        assertTrue(store.readWatchedMasks(owner).isEmpty())
    }

    @Test
    fun `repository schedules periodic work when first mask watched and cancels when last unwatched`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val store = newStore(this, "repo")
        val settings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = fakeTokenStorage(),
            sessionRepository = sessionRepo,
            watchSettings = settings,
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        val nowWatched = repo.toggleWatched("m1", Instant.ofEpochMilli(1_000L))
        assertTrue(nowWatched)
        assertEquals(listOf(WatchInterval.THIRTY_MINUTES), scheduler.scheduledIntervals)
        assertEquals(0, scheduler.cancelCalls)

        val stillWatched = repo.toggleWatched("m1", Instant.ofEpochMilli(1_000L))
        assertFalse(stillWatched)
        assertEquals(1, scheduler.cancelCalls)
    }

    @Test
    fun `repository does not schedule background work in demo mode`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val store = newStore(this, "demo")
        val settings = FakeWatchSettings(WatchInterval.ONE_HOUR)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = fakeTokenStorage(null),
            sessionRepository = sessionRepo,
            watchSettings = settings,
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        repo.toggleWatched("m1", null)

        assertTrue(scheduler.scheduledIntervals.isEmpty())
    }

    @Test
    fun `updateWatermarksAndPruneForAccount refuses stale account A write and preserves account B watches`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val store = newStore(this, "account-switch")
        val settings = FakeWatchSettings(WatchInterval.FIFTEEN_MINUTES)
        val scheduler = FakeWatchedMaskSyncScheduler()
        var currentToken = "fmu1-token-a"
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } answers { currentToken }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = settings,
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        repo.setWatched("mask-a", true, Instant.ofEpochMilli(100L))
        val snapshotA = repo.currentAccountSnapshot()!!
        assertEquals(mapOf("mask-a" to 100L), snapshotA.watermarks)

        // Account switches to B (still Session.ACCOUNT) and B adds its own watch.
        currentToken = "fmu1-token-b"
        store.clear()
        repo.setWatched("mask-b", true, Instant.ofEpochMilli(200L))

        val claim = repo.updateWatermarksAndPruneForAccount(
            expectedOwner = snapshotA.owner,
            expectedGeneration = snapshotA.generation,
            updatedWatermarks = mapOf("mask-a" to 500L),
            validIds = setOf("mask-a"),
        )

        assertFalse("Stale account A update must be rejected", claim.applied)
        assertTrue(claim.claimedIds.isEmpty())
        assertEquals(mapOf("mask-b" to 200L), repo.currentWatermarks())
        assertEquals(0, scheduler.cancelCalls)
    }

    @Test
    fun `updateWatermarksAndPruneWithClaim claims each watermark advancement at most once`() = runTest(UnconfinedTestDispatcher()) {
        val store = newStore(this, "claim-once")
        store.setWatched(owner, "m1", true, 100L)

        val first = store.updateWatermarksAndPruneWithClaim(
            owner = owner,
            updatedWatermarks = mapOf("m1" to 250L),
            validNonArchivedIds = setOf("m1"),
        )
        val second = store.updateWatermarksAndPruneWithClaim(
            owner = owner,
            updatedWatermarks = mapOf("m1" to 250L),
            validNonArchivedIds = setOf("m1"),
        )

        assertTrue(first.applied)
        assertEquals(setOf("m1"), first.claimedIds)
        assertTrue(second.applied)
        assertTrue("Second identical watermark update must not re-claim alert", second.claimedIds.isEmpty())
    }

    @Test
    fun `gated account A setWatched and toggleWatched delayed across B sign-in preserve B store and schedule`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var storedToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { storedToken != null }
            every { getToken() } answers { storedToken }
            every { saveToken(any()) } answers { storedToken = firstArg() }
            every { clearToken() } answers { storedToken = null }
        }
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
        }
        var storedDemo = false
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-gated-write"), "watched.preferences_pb") },
        )
        val store = WatchedMasksStore(dataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val cacheDir = temp.newFolder("export-cache-gated-write")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = store,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = notifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )

        assertTrue(sessionRepo.signIn("token-a").isSuccess)
        val generationA = sessionRepo.accountGeneration

        val aSetPaused = CompletableDeferred<Unit>()
        val aTogglePaused = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        var aLockAttempts = 0
        val gatedSessionRepo = object : SessionRepository by sessionRepo {
            override suspend fun <T> withCurrentAccount(
                expectedGeneration: Long,
                block: suspend () -> T,
            ): T? {
                if (expectedGeneration == generationA) {
                    val attempt = ++aLockAttempts
                    if (attempt == 1) aSetPaused.complete(Unit) else aTogglePaused.complete(Unit)
                    releaseA.await()
                }
                return sessionRepo.withCurrentAccount(expectedGeneration, block)
            }
        }
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = gatedSessionRepo,
            watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        val setAJob = launch {
            repo.setWatched("mask-a-1", true, Instant.ofEpochMilli(100L))
        }
        aSetPaused.await()

        var toggleAResult = true
        val toggleAJob = launch {
            toggleAResult = repo.toggleWatched("mask-a-2", Instant.ofEpochMilli(150L))
        }
        aTogglePaused.await()

        // While A's writes are paused after capturing ownerA + generationA, account B signs in
        // and adds a watched mask (creating B's store entry and scheduling B's periodic sync).
        assertTrue(sessionRepo.signIn("token-b").isSuccess)
        repo.setWatched("mask-b", true, Instant.ofEpochMilli(200L))
        val cancelsBeforeRelease = scheduler.cancelCalls
        val schedulesBeforeRelease = scheduler.scheduledIntervals.size
        assertEquals(1, schedulesBeforeRelease)

        releaseA.complete(Unit)
        setAJob.join()
        toggleAJob.join()

        assertFalse("Stale A toggleWatched must be refused", toggleAResult)
        assertEquals(
            "Account B's watched masks must not be overwritten by delayed A writes",
            mapOf("mask-b" to 200L),
            repo.currentWatermarks(),
        )
        assertEquals(
            "Delayed A writes must not cancel B's schedule",
            cancelsBeforeRelease,
            scheduler.cancelCalls,
        )
        assertEquals(
            "Delayed A writes must not reschedule work",
            schedulesBeforeRelease,
            scheduler.scheduledIntervals.size,
        )
    }

    @Test
    fun `concurrent remove-last and add keep mutation and scheduler reconciliation serialized`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var storedToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { storedToken != null }
            every { getToken() } answers { storedToken }
            every { saveToken(any()) } answers { storedToken = firstArg() }
            every { clearToken() } answers { storedToken = null }
        }
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
        }
        var storedDemo = false
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-remove-vs-add"), "watched.preferences_pb") },
        )
        val store = WatchedMasksStore(dataStore)
        val cancelStarted = CompletableDeferred<Unit>()
        val releaseCancel = CompletableDeferred<Unit>()
        var blockNextCancel = false
        val schedulerEvents = mutableListOf<String>()
        val scheduler = object : WatchedMaskSyncScheduler {
            override suspend fun schedule(interval: WatchInterval) {
                schedulerEvents += "schedule"
            }

            override suspend fun cancel() {
                if (blockNextCancel) {
                    blockNextCancel = false
                    cancelStarted.complete(Unit)
                    releaseCancel.await()
                }
                schedulerEvents += "cancel"
            }
        }
        val cacheDir = temp.newFolder("export-cache-remove-vs-add")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = store,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )

        assertTrue(sessionRepo.signIn("token-a").isSuccess)
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        schedulerEvents.clear()
        blockNextCancel = true

        // Remove the final watch; it pauses inside syncScheduler.cancel() after mutating the store.
        val removeLastJob = launch {
            repo.setWatched("m1", false)
        }
        cancelStarted.await()

        // Concurrent add arrives while remove-last is paused before completing cancellation.
        val addJob = launch {
            repo.setWatched("m2", true, Instant.ofEpochMilli(200L))
        }
        runCurrent()

        assertFalse(
            "Concurrent add must wait for remove-last reconciliation to finish",
            addJob.isCompleted,
        )
        assertTrue(
            "Concurrent add must not schedule before remove-last finishes cancelling",
            schedulerEvents.isEmpty(),
        )

        releaseCancel.complete(Unit)
        removeLastJob.join()
        addJob.join()

        assertEquals(mapOf("m2" to 200L), repo.currentWatermarks())
        assertEquals(
            "Cancel from remove-last must complete before add schedules periodic work",
            listOf("cancel", "schedule"),
            schedulerEvents,
        )
    }

    @Test
    fun `concurrent runIfCurrentAccountEmpty and add keep empty-check action serialized`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = newStore(this, "empty-vs-add")
        val cancelStarted = CompletableDeferred<Unit>()
        val releaseCancel = CompletableDeferred<Unit>()
        val schedulerEvents = mutableListOf<String>()
        val scheduler = object : WatchedMaskSyncScheduler {
            override suspend fun schedule(interval: WatchInterval) {
                schedulerEvents += "schedule"
            }

            override suspend fun cancel() {
                cancelStarted.complete(Unit)
                releaseCancel.await()
                schedulerEvents += "cancel"
            }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = fakeTokenStorage(),
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        val snapshot = repo.currentAccountSnapshot()!!
        assertTrue(snapshot.watermarks.isEmpty())

        val emptyCancelJob = launch {
            repo.runIfCurrentAccountEmpty(snapshot.owner, snapshot.generation) {
                scheduler.cancel()
            }
        }
        cancelStarted.await()

        val addJob = launch {
            repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        }
        runCurrent()

        assertFalse(
            "Concurrent add must wait for empty-check cancel action to finish",
            addJob.isCompleted,
        )
        assertTrue(
            "Concurrent add must not schedule before empty-check cancel completes",
            schedulerEvents.isEmpty(),
        )

        releaseCancel.complete(Unit)
        emptyCancelJob.join()
        addJob.join()

        assertEquals(mapOf("m1" to 100L), repo.currentWatermarks())
        assertEquals(
            "Empty-check cancel must finish before concurrent add schedules periodic work",
            listOf("cancel", "schedule"),
            schedulerEvents,
        )
    }
}
