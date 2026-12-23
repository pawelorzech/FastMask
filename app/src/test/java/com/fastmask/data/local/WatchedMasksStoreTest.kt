package com.fastmask.data.local

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.WatchInterval
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
}
