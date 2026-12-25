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
    fun `updateWatermarksAndPruneWithClaim commits only when onClaim returns true and skips unwatched masks`() = runTest(UnconfinedTestDispatcher()) {
        val store = newStore(this, "claim-predicate")
        store.setWatched(owner, "m1", true, 100L)
        val invokedFor = mutableListOf<String>()

        val blocked = store.updateWatermarksAndPruneWithClaim(
            owner = owner,
            updatedWatermarks = mapOf("m1" to 250L, "m-unwatched" to 300L),
            validNonArchivedIds = setOf("m1", "m-unwatched"),
            onClaim = { id ->
                invokedFor += id
                false
            },
        )

        assertTrue(blocked.applied)
        assertEquals(listOf("m1"), invokedFor)
        assertTrue(blocked.claimedIds.isEmpty())
        assertEquals(mapOf("m1" to 100L), store.readWatchedMasks(owner))

        invokedFor.clear()
        val delivered = store.updateWatermarksAndPruneWithClaim(
            owner = owner,
            updatedWatermarks = mapOf("m1" to 250L, "m-unwatched" to 300L),
            validNonArchivedIds = setOf("m1", "m-unwatched"),
            onClaim = { id ->
                invokedFor += id
                true
            },
        )

        assertTrue(delivered.applied)
        assertEquals(listOf("m1"), invokedFor)
        assertEquals(setOf("m1"), delivered.claimedIds)
        assertEquals(mapOf("m1" to 250L), store.readWatchedMasks(owner))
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
    fun `unwatchAll removes all ids in one write, cancels sync when empty, and rejects stale generation`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val store = newStore(this, "unwatch-all")
        val settings = FakeWatchSettings(WatchInterval.ONE_HOUR)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val currentGen = sessionRepo.accountGeneration
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = fakeTokenStorage(),
            sessionRepository = sessionRepo,
            watchSettings = settings,
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        repo.setWatched("m2", true, Instant.ofEpochMilli(200L))
        repo.setWatched("m3", true, Instant.ofEpochMilli(300L))
        assertEquals(0, scheduler.cancelCalls)

        // Stale generation is ignored and returns null.
        assertEquals(null, repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = currentGen + 99L))
        assertEquals(setOf("m1", "m2", "m3"), repo.currentWatermarks().keys)
        assertEquals(0, scheduler.cancelCalls)

        // Removing a subset returns removed watermarks snapshot and keeps periodic sync scheduled.
        val subsetSnapshot = repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = currentGen)
        assertEquals(mapOf("m1" to 100L, "m2" to 200L), subsetSnapshot?.watermarks)
        assertEquals(currentGen, subsetSnapshot?.generation)
        assertTrue(subsetSnapshot?.owner != null)
        assertEquals(mapOf("m3" to 300L), repo.currentWatermarks())
        assertEquals(0, scheduler.cancelCalls)

        // Removing the last remaining watched mask cancels periodic sync.
        val finalSnapshot = repo.unwatchAll(setOf("m3"), expectedGeneration = currentGen)
        assertEquals(mapOf("m3" to 300L), finalSnapshot?.watermarks)
        assertTrue(repo.currentWatermarks().isEmpty())
        assertEquals(1, scheduler.cancelCalls)

        // restoreWatched rejects stale generation, mismatched owner, and null (demo) owner in account mode.
        val schedulesBeforeRestore = scheduler.scheduledIntervals.size
        repo.restoreWatched(
            watermarks = subsetSnapshot!!.watermarks,
            expectedOwner = subsetSnapshot.owner,
            expectedGeneration = currentGen + 1L,
        )
        repo.restoreWatched(
            watermarks = subsetSnapshot.watermarks,
            expectedOwner = "different-owner",
            expectedGeneration = currentGen,
        )
        repo.restoreWatched(
            watermarks = subsetSnapshot.watermarks,
            expectedOwner = null,
            expectedGeneration = currentGen,
        )
        assertTrue(repo.currentWatermarks().isEmpty())
        assertEquals(schedulesBeforeRestore, scheduler.scheduledIntervals.size)

        // restoreWatched with matching owner and generation restores exact watermarks and re-schedules sync.
        repo.restoreWatched(
            watermarks = subsetSnapshot.watermarks,
            expectedOwner = subsetSnapshot.owner,
            expectedGeneration = subsetSnapshot.generation,
        )
        assertEquals(mapOf("m1" to 100L, "m2" to 200L), repo.currentWatermarks())
        assertEquals(schedulesBeforeRestore + 1, scheduler.scheduledIntervals.size)
    }

    @Test
    fun `delayed restoreWatched does not resurrect a mask unwatched while restore was pending`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val store = newStore(this, "delayed-restore-vs-unwatch")
        val settings = FakeWatchSettings(WatchInterval.ONE_HOUR)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val currentGen = sessionRepo.accountGeneration
        val restoreGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        var blockNextAccountCall = false
        val gatingSessionRepo = object : com.fastmask.domain.repository.SessionRepository by sessionRepo {
            override suspend fun <T> withCurrentAccount(
                expectedGeneration: Long,
                block: suspend () -> T,
            ): T? {
                if (blockNextAccountCall) {
                    blockNextAccountCall = false
                    restoreGate.await()
                }
                return sessionRepo.withCurrentAccount(expectedGeneration, block)
            }
        }
        val repo = WatchedMasksRepositoryImpl(
            store = store,
            tokenStorage = fakeTokenStorage(),
            sessionRepository = gatingSessionRepo,
            watchSettings = settings,
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        repo.setWatched("m2", true, Instant.ofEpochMilli(200L))
        val snapshot = repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = currentGen)!!
        assertTrue(repo.currentWatermarks().isEmpty())

        // Start restoreWatched and suspend it before it enters the account critical section.
        blockNextAccountCall = true
        val restoreJob = launch {
            repo.restoreWatched(
                watermarks = snapshot.watermarks,
                expectedOwner = snapshot.owner,
                expectedGeneration = snapshot.generation,
            )
        }

        // While restoreWatched is pending, an explicit unwatch runs for m1 on the same account.
        repo.setWatched("m1", watched = false, expectedGeneration = currentGen)

        // Release the delayed restore: m1 must stay unwatched while untouched m2 is restored.
        restoreGate.complete(Unit)
        restoreJob.join()

        assertEquals(mapOf("m2" to 200L), repo.currentWatermarks())
    }

    @Test
    fun `delayed restoreWatched excludes masks pruned by a newer account refresh`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val generation = sessionRepo.accountGeneration
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var blockNext = false
        val gated = object : SessionRepository by sessionRepo {
            override suspend fun <T> withCurrentAccount(expectedGeneration: Long, block: suspend () -> T): T? {
                if (blockNext) {
                    blockNext = false
                    entered.complete(Unit)
                    gate.await()
                }
                return sessionRepo.withCurrentAccount(expectedGeneration, block)
            }
        }
        val repo = WatchedMasksRepositoryImpl(
            store = newStore(this, "delayed-restore-vs-prune"),
            tokenStorage = fakeTokenStorage(),
            sessionRepository = gated,
            watchSettings = FakeWatchSettings(WatchInterval.ONE_HOUR),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            ioDispatcher = dispatcher,
        )
        repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        repo.setWatched("m2", true, Instant.ofEpochMilli(200L))
        val snapshot = repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = generation)!!
        assertTrue(repo.currentWatermarks().isEmpty())

        blockNext = true
        val restore = launch {
            repo.restoreWatched(snapshot.watermarks, snapshot.owner, snapshot.generation)
        }
        entered.await()
        // Newer authoritative list excludes m1; m1 is already absent from the watch store.
        repo.prune(setOf("m2"), expectedGeneration = generation)
        gate.complete(Unit)
        restore.join()

        assertEquals(mapOf("m2" to 200L), repo.currentWatermarks())
    }

    @Test
    fun `account worker prune invalidates pending restored saved-state IDs never tracked in this process`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val generation = sessionRepo.accountGeneration
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var blockNext = false
        val gated = object : SessionRepository by sessionRepo {
            override suspend fun <T> withCurrentAccount(expectedGeneration: Long, block: suspend () -> T): T? {
                if (blockNext) {
                    blockNext = false
                    entered.complete(Unit)
                    gate.await()
                }
                return sessionRepo.withCurrentAccount(expectedGeneration, block)
            }
        }
        val repo = WatchedMasksRepositoryImpl(
            store = newStore(this, "worker-prune-vs-saved-restore"),
            tokenStorage = fakeTokenStorage(),
            sessionRepository = gated,
            watchSettings = FakeWatchSettings(WatchInterval.ONE_HOUR),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            ioDispatcher = dispatcher,
        )
        repo.setWatched("m3", true, Instant.ofEpochMilli(300L))
        val account = repo.currentAccountSnapshot()!!
        assertEquals(generation, account.generation)
        // Simulates Undo saved-state restored in a fresh process: neither m1 nor m2
        // has a version or a watch row in this repository yet.
        blockNext = true
        val restore = launch {
            repo.restoreWatched(mapOf("m1" to 100L, "m2" to 200L), account.owner, generation)
        }
        entered.await()
        val outcome = repo.updateWatermarksAndPruneForAccount(
            expectedOwner = account.owner,
            expectedGeneration = generation,
            updatedWatermarks = emptyMap(),
            validIds = setOf("m2", "m3"),
            onClaim = { true },
        )
        assertTrue(outcome.applied)
        gate.complete(Unit)
        restore.join()

        assertEquals(mapOf("m2" to 200L, "m3" to 300L), repo.currentWatermarks())
    }

    @Test
    fun `demo prune invalidates a delayed watch restore without disturbing valid masks`() = runTest(UnconfinedTestDispatcher()) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val generation = sessionRepo.accountGeneration
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var blockNext = false
        val gated = object : SessionRepository by sessionRepo {
            override suspend fun current(): Session {
                if (blockNext) {
                    blockNext = false
                    entered.complete(Unit)
                    gate.await()
                }
                return sessionRepo.current()
            }
        }
        val repo = WatchedMasksRepositoryImpl(
            store = newStore(this, "demo-prune-vs-restore"),
            tokenStorage = fakeTokenStorage(),
            sessionRepository = gated,
            watchSettings = FakeWatchSettings(WatchInterval.ONE_HOUR),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            ioDispatcher = dispatcher,
        )
        repo.setWatched("m1", true, Instant.ofEpochMilli(100L))
        repo.setWatched("m2", true, Instant.ofEpochMilli(200L))
        val snapshot = repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = generation)!!
        assertTrue(repo.currentWatermarks().isEmpty())

        blockNext = true
        val restore = launch {
            repo.restoreWatched(snapshot.watermarks, snapshot.owner, snapshot.generation)
        }
        entered.await()
        repo.prune(setOf("m2"), expectedGeneration = generation)
        gate.complete(Unit)
        restore.join()

        assertEquals(mapOf("m2" to 200L), repo.currentWatermarks())
    }

}
