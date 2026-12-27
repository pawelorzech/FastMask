package com.fastmask.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.JmapApi
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.ui.list.ListSelectionBulkCoordinator
import com.fastmask.ui.list.MaskedEmailListUiState
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

    private class CountingDataStore(
        private val delegate: DataStore<Preferences>,
    ) : DataStore<Preferences> by delegate {
        var editCalls = 0
            private set
        var preferenceWriteCount = 0
            private set

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            editCalls++
            return delegate.updateData { current ->
                val updated = transform(current)
                if (updated != current) {
                    preferenceWriteCount++
                }
                updated
            }
        }

        fun resetCounts() {
            editCalls = 0
            preferenceWriteCount = 0
        }
    }

    private fun newCountingStore(
        scope: TestScope,
        name: String,
    ): Pair<WatchedMasksStore, CountingDataStore> {
        val backing = PreferenceDataStoreFactory.create(
            scope = scope.backgroundScope,
            produceFile = { File(temp.root, "$name.preferences_pb") },
        )
        val counting = CountingDataStore(backing)
        return WatchedMasksStore(counting) to counting
    }

    private fun newStore(scope: TestScope, name: String = "watched"): WatchedMasksStore =
        newCountingStore(scope, name).first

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
    fun `setWatched false skips DataStore preference writes when owner mismatches, store is empty, or id is absent`() =
        runTest(UnconfinedTestDispatcher()) {
            val (store, counting) = newCountingStore(this, "set-watched-noop")

            // Fresh store (no owner key yet)
            assertEquals(emptyMap<String, Long>(), store.setWatched(owner, "m1", watched = false))
            assertEquals(0, counting.preferenceWriteCount)

            // Seed one watched mask
            store.setWatched(owner, "m1", watched = true, watermarkEpochMs = 100L)
            counting.resetCounts()

            // Mismatched owner must not mutate or overwrite owner's data
            assertEquals(emptyMap<String, Long>(), store.setWatched("other-owner", "m1", watched = false))
            assertEquals(0, counting.preferenceWriteCount)
            assertEquals(mapOf("m1" to 100L), store.readWatchedMasks(owner))

            // Absent ID for matching owner must not write
            assertEquals(mapOf("m1" to 100L), store.setWatched(owner, "m-absent", watched = false))
            assertEquals(0, counting.preferenceWriteCount)

            // Removing present ID writes once
            assertEquals(emptyMap<String, Long>(), store.setWatched(owner, "m1", watched = false))
            assertEquals(1, counting.preferenceWriteCount)

            // Subsequent removal on empty map writes 0 times
            counting.resetCounts()
            assertEquals(emptyMap<String, Long>(), store.setWatched(owner, "m1", watched = false))
            assertEquals(0, counting.preferenceWriteCount)
        }

    @Test
    fun `removeWatched skips DataStore writes when empty, owner mismatches, or ids absent and batches present removals`() =
        runTest(UnconfinedTestDispatcher()) {
            val (store, counting) = newCountingStore(this, "remove-watched-store")

            // Empty set short-circuits before DataStore edit
            val emptyInput = store.removeWatched(owner, emptySet())
            assertTrue(emptyInput.removed.isEmpty())
            assertEquals(0, counting.editCalls)
            assertEquals(0, counting.preferenceWriteCount)

            // Fresh store (owner unset)
            val unsetOwner = store.removeWatched(owner, setOf("m1", "m2"))
            assertTrue(unsetOwner.removed.isEmpty())
            assertEquals(emptyMap<String, Long>(), unsetOwner.remaining)
            assertEquals(0, counting.preferenceWriteCount)

            // Seed m1, m2, m3
            store.setWatched(owner, "m1", true, 100L)
            store.setWatched(owner, "m2", true, 200L)
            store.setWatched(owner, "m3", true, 300L)
            counting.resetCounts()

            // Mismatched owner
            val wrongOwner = store.removeWatched("other-owner", setOf("m1", "m2"))
            assertTrue(wrongOwner.removed.isEmpty())
            assertEquals(0, counting.preferenceWriteCount)
            assertEquals(mapOf("m1" to 100L, "m2" to 200L, "m3" to 300L), store.readWatchedMasks(owner))

            // None of the target IDs present
            val absent = store.removeWatched(owner, setOf("m9", "m10"))
            assertTrue(absent.removed.isEmpty())
            assertEquals(mapOf("m1" to 100L, "m2" to 200L, "m3" to 300L), absent.remaining)
            assertEquals(0, counting.preferenceWriteCount)

            // Mix of present and absent IDs removes all present IDs in 1 edit and 1 preference write
            val partial = store.removeWatched(owner, setOf("m1", "m2", "m9"))
            assertEquals(mapOf("m1" to 100L, "m2" to 200L), partial.removed)
            assertEquals(mapOf("m3" to 300L), partial.remaining)
            assertEquals(1, counting.preferenceWriteCount)
            assertEquals(mapOf("m3" to 300L), store.readWatchedMasks(owner))

            // Removing remaining ID writes once
            counting.resetCounts()
            val last = store.removeWatched(owner, setOf("m3"))
            assertEquals(mapOf("m3" to 300L), last.removed)
            assertEquals(emptyMap<String, Long>(), last.remaining)
            assertEquals(1, counting.preferenceWriteCount)

            // Empty map after removal writes 0 times
            counting.resetCounts()
            val afterEmpty = store.removeWatched(owner, setOf("m3"))
            assertTrue(afterEmpty.removed.isEmpty())
            assertEquals(0, counting.preferenceWriteCount)
        }

    @Test
    fun `repository unwatchAll handles demo, signed out, and empty id sets cleanly`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val (store, counting) = newCountingStore(this, "unwatch-all-modes")
            val scheduler = FakeWatchedMaskSyncScheduler()
            val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
            val repo = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = fakeTokenStorage(null),
                sessionRepository = sessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.ONE_HOUR),
                syncScheduler = scheduler,
                ioDispatcher = dispatcher,
            )

            repo.setWatched("m1", true, Instant.ofEpochMilli(10L))
            repo.setWatched("m2", true, Instant.ofEpochMilli(20L))
            repo.setWatched("m3", true, Instant.ofEpochMilli(30L))

            // Stale generation in demo is ignored
            assertEquals(null, repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = sessionRepo.accountGeneration + 1L))
            assertEquals(setOf("m1", "m2", "m3"), repo.currentWatermarks().keys)

            // Matching generation removes all target IDs in one update
            val demoSnapshot = repo.unwatchAll(setOf("m1", "m2"), expectedGeneration = sessionRepo.accountGeneration)
            assertEquals(mapOf("m1" to 10L, "m2" to 20L), demoSnapshot?.watermarks)
            assertEquals(mapOf("m3" to 30L), repo.currentWatermarks())

            // Empty set is an immediate no-op
            assertEquals(null, repo.unwatchAll(emptySet()))
            assertEquals(mapOf("m3" to 30L), repo.currentWatermarks())

            // Signed out is an immediate no-op
            sessionRepo.signOut()
            assertEquals(null, repo.unwatchAll(setOf("m3")))
            assertEquals(0, counting.editCalls)
            assertEquals(0, counting.preferenceWriteCount)
            assertTrue(scheduler.scheduledIntervals.isEmpty())
            assertEquals(0, scheduler.cancelCalls)
        }

    @Test
    fun `gated account A unwatchAll delayed across B sign-in preserves B store and schedule`() = runTest {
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
            produceFile = { File(temp.newFolder("ds-gated-unwatch-all"), "watched.preferences_pb") },
        )
        val store = WatchedMasksStore(dataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val cacheDir = temp.newFolder("export-cache-gated-unwatch-all")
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

        val aPaused = CompletableDeferred<Unit>()
        val releaseA = CompletableDeferred<Unit>()
        val gatedSessionRepo = object : SessionRepository by sessionRepo {
            override suspend fun <T> withCurrentAccount(
                expectedGeneration: Long,
                block: suspend () -> T,
            ): T? {
                if (expectedGeneration == generationA) {
                    aPaused.complete(Unit)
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

        val unwatchAJob = launch {
            repo.unwatchAll(setOf("mask-b"), expectedGeneration = generationA)
        }
        aPaused.await()

        assertTrue(sessionRepo.signIn("token-b").isSuccess)
        repo.setWatched("mask-b", true, Instant.ofEpochMilli(200L))
        val cancelsBeforeRelease = scheduler.cancelCalls
        val schedulesBeforeRelease = scheduler.scheduledIntervals.size
        assertEquals(1, schedulesBeforeRelease)

        releaseA.complete(Unit)
        unwatchAJob.join()

        assertEquals(mapOf("mask-b" to 200L), repo.currentWatermarks())
        assertEquals(cancelsBeforeRelease, scheduler.cancelCalls)
        assertEquals(schedulesBeforeRelease, scheduler.scheduledIntervals.size)
    }

    @Test
    fun `bulk archive unwatchAll regression bounds DataStore writes, mutex locks, token hashes, and WorkManager calls`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val batchSize = 20
            val (store, countingDataStore) = newCountingStore(this, "regression-batched")
            val scheduler = FakeWatchedMaskSyncScheduler()
            var tokenReads = 0
            val tokenStorage = mockk<TokenStorage> {
                every { getToken() } answers {
                    tokenReads++
                    "fmu1-test-token"
                }
            }
            val baseSessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            var mutexAcquisitions = 0
            val countingSessionRepo = object : SessionRepository by baseSessionRepo {
                override suspend fun <T> withCurrentAccount(
                    expectedGeneration: Long,
                    block: suspend () -> T,
                ): T? {
                    mutexAcquisitions++
                    return baseSessionRepo.withCurrentAccount(expectedGeneration, block)
                }
            }
            val watchedRepo = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = tokenStorage,
                sessionRepository = countingSessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = scheduler,
                ioDispatcher = dispatcher,
            )

            fun testMask(id: String) = MaskedEmail(
                id = id,
                email = "$id@fastmail.com",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                description = "",
                createdBy = "FastMask",
                url = null,
                emailPrefix = null,
                createdAt = Instant.parse("2026-06-01T12:00:00Z"),
                lastMessageAt = null,
            )

            // 1. Bulk archiving N unwatched masks on an empty store: 0 DataStore writes,
            //    1 bounded WorkManager cancel (orphan-empty reconciliation),
            //    1 account mutex acquisition, 1 token read/hash.
            val unwatchedMasks = (1..batchSize).map { testMask("u$it") }
            val unwatchedUiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = unwatchedMasks,
                    isSelectionMode = true,
                    selectedIds = unwatchedMasks.mapTo(LinkedHashSet()) { it.id },
                ),
            )
            val unwatchedCoordinator = ListSelectionBulkCoordinator(
                scope = this,
                maskedEmailRepository = FakeMaskedEmailRepository(emails = unwatchedMasks),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = unwatchedUiState,
                emitEvent = { _, _ -> },
                clearMutationError = { unwatchedUiState.update { it.copy(error = null) } },
                currentAccountGeneration = { baseSessionRepo.accountGeneration },
            )
            countingDataStore.resetCounts()
            tokenReads = 0
            mutexAcquisitions = 0

            unwatchedCoordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertEquals("N unwatched masks must perform 0 DataStore preference writes", 0, countingDataStore.preferenceWriteCount)
            assertEquals("N unwatched masks must perform 1 DataStore edit check", 1, countingDataStore.editCalls)
            assertEquals("N unwatched masks must acquire account mutex once", 1, mutexAcquisitions)
            assertEquals("N unwatched masks must read/hash token once", 1, tokenReads)
            assertEquals("N unwatched masks on empty store must not schedule WorkManager", 0, scheduler.scheduledIntervals.size)
            assertEquals("N unwatched masks on empty store must reconcile WorkManager once via cancel", 1, scheduler.cancelCalls)

            // 2. Bulk archiving N watched masks when 1 extra watched mask remains:
            //    1 DataStore write, 1 mutex acquisition, 1 token read/hash, 1 WorkManager schedule reconciliation.
            val watchedMasks = (1..batchSize).map { testMask("w$it") }
            val survivor = testMask("w-survivor")
            for (m in watchedMasks + survivor) {
                watchedRepo.setWatched(m.id, true, Instant.ofEpochMilli(100L))
            }
            val schedulesBeforeSubset = scheduler.scheduledIntervals.size
            val cancelsBeforeSubset = scheduler.cancelCalls
            countingDataStore.resetCounts()
            tokenReads = 0
            mutexAcquisitions = 0

            val subsetUiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = watchedMasks + survivor,
                    isSelectionMode = true,
                    selectedIds = watchedMasks.mapTo(LinkedHashSet()) { it.id },
                ),
            )
            val subsetCoordinator = ListSelectionBulkCoordinator(
                scope = this,
                maskedEmailRepository = FakeMaskedEmailRepository(emails = watchedMasks + survivor),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = subsetUiState,
                emitEvent = { _, _ -> },
                clearMutationError = { subsetUiState.update { it.copy(error = null) } },
                currentAccountGeneration = { baseSessionRepo.accountGeneration },
            )

            subsetCoordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertEquals("N watched masks must perform 1 DataStore preference write", 1, countingDataStore.preferenceWriteCount)
            assertEquals("N watched masks must acquire account mutex once", 1, mutexAcquisitions)
            assertEquals("N watched masks must read/hash token once", 1, tokenReads)
            assertEquals(
                "Removing subset of watched masks must reconcile WorkManager schedule once",
                schedulesBeforeSubset + 1,
                scheduler.scheduledIntervals.size,
            )
            assertEquals(
                "Removing subset of watched masks must not cancel WorkManager",
                cancelsBeforeSubset,
                scheduler.cancelCalls,
            )
            assertEquals(mapOf("w-survivor" to 100L), watchedRepo.currentWatermarks())

            // 3. Bulk archiving all remaining watched masks via Hygiene path cancels WorkManager once.
            val schedulesBeforeFinal = scheduler.scheduledIntervals.size
            countingDataStore.resetCounts()
            tokenReads = 0
            mutexAcquisitions = 0
            val finalUiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(survivor)))
            val finalCoordinator = ListSelectionBulkCoordinator(
                scope = this,
                maskedEmailRepository = FakeMaskedEmailRepository(emails = listOf(survivor)),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = finalUiState,
                emitEvent = { _, _ -> },
                clearMutationError = { finalUiState.update { it.copy(error = null) } },
                currentAccountGeneration = { baseSessionRepo.accountGeneration },
            )

            finalCoordinator.bulkArchiveMasks(setOf("w-survivor"))
            advanceUntilIdle()

            assertEquals(1, countingDataStore.preferenceWriteCount)
            assertEquals(1, mutexAcquisitions)
            assertEquals(1, tokenReads)
            assertEquals(schedulesBeforeFinal, scheduler.scheduledIntervals.size)
            assertEquals(cancelsBeforeSubset + 1, scheduler.cancelCalls)
            assertTrue(watchedRepo.currentWatermarks().isEmpty())

            // 4. Baseline comparison against per-mask setWatched loop for N watched masks:
            //    verifies batching reduces writes, mutex locks, token hashes, and WorkManager calls from N/2N to 1.
            val (legacyStore, legacyCounting) = newCountingStore(this, "regression-legacy")
            val legacyScheduler = FakeWatchedMaskSyncScheduler()
            var legacyTokenReads = 0
            val legacyTokenStorage = mockk<TokenStorage> {
                every { getToken() } answers {
                    legacyTokenReads++
                    "fmu1-test-token"
                }
            }
            var legacyMutexAcquisitions = 0
            val legacySessionRepo = object : SessionRepository by baseSessionRepo {
                override suspend fun <T> withCurrentAccount(
                    expectedGeneration: Long,
                    block: suspend () -> T,
                ): T? {
                    legacyMutexAcquisitions++
                    return baseSessionRepo.withCurrentAccount(expectedGeneration, block)
                }
            }
            val legacyRepo = WatchedMasksRepositoryImpl(
                store = legacyStore,
                tokenStorage = legacyTokenStorage,
                sessionRepository = legacySessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = legacyScheduler,
                ioDispatcher = dispatcher,
            )
            for (m in watchedMasks) {
                legacyRepo.setWatched(m.id, true, Instant.ofEpochMilli(100L))
            }
            val legacySchedulesBefore = legacyScheduler.scheduledIntervals.size
            val legacyCancelsBefore = legacyScheduler.cancelCalls
            legacyCounting.resetCounts()
            legacyTokenReads = 0
            legacyMutexAcquisitions = 0

            for (m in watchedMasks) {
                legacyRepo.setWatched(m.id, watched = false)
            }
            val legacyWorkManagerCalls =
                (legacyScheduler.scheduledIntervals.size - legacySchedulesBefore) +
                    (legacyScheduler.cancelCalls - legacyCancelsBefore)
            assertEquals(batchSize, legacyCounting.preferenceWriteCount)
            assertEquals(batchSize, legacyMutexAcquisitions)
            assertEquals(batchSize * 2, legacyTokenReads)
            assertEquals(batchSize, legacyWorkManagerCalls)
        }

    @Test
    fun `unwatchAll recovers missing periodic worker on partial removal and remaining-watches no-op`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val (store, countingDataStore) = newCountingStore(this, "missing-worker-partial")
            val token = "fmu1-test-token"
            val tokenOwner = token.sha256Hex()
            // Seed watched masks directly in storage without scheduling WorkManager
            // (simulating a previously failed or interrupted WorkManager schedule).
            store.setWatched(tokenOwner, "m1", true, 100L)
            store.setWatched(tokenOwner, "m2", true, 200L)
            store.setWatched(tokenOwner, "m3", true, 300L)
            countingDataStore.resetCounts()

            val scheduler = FakeWatchedMaskSyncScheduler()
            val repo = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = fakeTokenStorage(token),
                sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = scheduler,
                ioDispatcher = dispatcher,
            )

            // Partial removal: m1 and m2 removed, m3 remains -> 1 DataStore write + 1 schedule recovery.
            repo.unwatchAll(setOf("m1", "m2"))

            assertEquals(mapOf("m3" to 300L), repo.currentWatermarks())
            assertEquals(1, countingDataStore.preferenceWriteCount)
            assertEquals(listOf(WatchInterval.THIRTY_MINUTES), scheduler.scheduledIntervals)
            assertEquals(0, scheduler.cancelCalls)

            // No-op unwatch when m3 is still watched and worker is missing:
            // 0 DataStore writes, 1 schedule reconciliation.
            val freshScheduler = FakeWatchedMaskSyncScheduler()
            val repoWithMissingWorker = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = fakeTokenStorage(token),
                sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
                watchSettings = FakeWatchSettings(WatchInterval.ONE_HOUR),
                syncScheduler = freshScheduler,
                ioDispatcher = dispatcher,
            )
            countingDataStore.resetCounts()

            repoWithMissingWorker.unwatchAll(setOf("m-absent-1", "m-absent-2"))

            assertEquals(mapOf("m3" to 300L), repoWithMissingWorker.currentWatermarks())
            assertEquals(0, countingDataStore.preferenceWriteCount)
            assertEquals(listOf(WatchInterval.ONE_HOUR), freshScheduler.scheduledIntervals)
            assertEquals(0, freshScheduler.cancelCalls)
        }

    @Test
    fun `unwatchAll cancels orphaned periodic worker on already-empty store without writing DataStore`() =
        runTest(UnconfinedTestDispatcher()) {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val (store, countingDataStore) = newCountingStore(this, "orphan-empty-cleanup")
            val token = "fmu1-test-token"
            val tokenOwner = token.sha256Hex()
            val scheduler = FakeWatchedMaskSyncScheduler()
            val repo = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = fakeTokenStorage(token),
                sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = scheduler,
                ioDispatcher = dispatcher,
            )

            // Case 1: Fresh store (owner unset, 0 watched masks) with an orphaned scheduled worker.
            scheduler.schedule(WatchInterval.THIRTY_MINUTES)
            val schedulesBeforeFresh = scheduler.scheduledIntervals.size
            countingDataStore.resetCounts()

            repo.unwatchAll(setOf("u1", "u2"))

            assertEquals(0, countingDataStore.preferenceWriteCount)
            assertEquals(schedulesBeforeFresh, scheduler.scheduledIntervals.size)
            assertEquals(1, scheduler.cancelCalls)

            // Case 2: Store owned by current account whose watched map is already empty
            // (e.g. previous cancel failed or was interrupted).
            store.setWatched(tokenOwner, "m1", true, 100L)
            store.setWatched(tokenOwner, "m1", false)
            scheduler.schedule(WatchInterval.THIRTY_MINUTES)
            val schedulesBeforeOwnedEmpty = scheduler.scheduledIntervals.size
            val cancelsBeforeOwnedEmpty = scheduler.cancelCalls
            countingDataStore.resetCounts()

            repo.unwatchAll(setOf("u1", "u2"))

            assertEquals(0, countingDataStore.preferenceWriteCount)
            assertEquals(schedulesBeforeOwnedEmpty, scheduler.scheduledIntervals.size)
            assertEquals(cancelsBeforeOwnedEmpty + 1, scheduler.cancelCalls)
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
        val restoreGate = CompletableDeferred<Unit>()
        var blockNextAccountCall = false
        val gatingSessionRepo = object : SessionRepository by sessionRepo {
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
