package com.fastmask.ui.widget

import androidx.glance.GlanceId
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FastMaskWidgetUpdaterTest {

    @Test
    fun `refreshes widgets on repository changes, cache updates, sign out, app lock and the list switch`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            updateWidgets = { updateCount++ },
        )

        fun settleDebounce() {
            advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
            runCurrent()
        }

        updater.startObserving()
        settleDebounce()
        // Once at start, so a widget drawn before the process died cannot stay stale.
        assertEquals(1, updateCount)

        // 1. Repository mutation (e.g. Quick Mask creation or edit)
        repo.emitChange(MaskedEmailChange.Upserted(mask(id = "1", forDomain = "figma.com")))
        settleDebounce()
        assertEquals(2, updateCount)

        // 2. Cache refresh / snapshot update
        repo.emitCachedSnapshotUpdate()
        settleDebounce()
        assertEquals(3, updateCount)

        // 3. App Lock armed
        appLockSetting.setAppLockEnabled(true)
        settleDebounce()
        assertEquals(4, updateCount)

        // 4. Sign out
        sessionRepo.signOut()
        settleDebounce()
        assertEquals(5, updateCount)

        // 5. Cache clear (sign-out cleanup)
        repo.emitCachedSnapshotUpdate()
        settleDebounce()
        assertEquals(6, updateCount)

        // 6. Address list switched off
        widgetSetting.setShowAddresses(false)
        settleDebounce()
        assertEquals(7, updateCount)

        // 7. Pin and unpin mutations trigger automatic refreshes
        pinnedRepo.togglePinned("1")
        settleDebounce()
        assertEquals(8, updateCount)

        pinnedRepo.setPinned("2", true)
        settleDebounce()
        assertEquals(9, updateCount)

        // Idempotent setPinned does not trigger a redundant refresh
        pinnedRepo.setPinned("2", true)
        settleDebounce()
        assertEquals(9, updateCount)

        pinnedRepo.setPinned("1", false)
        settleDebounce()
        assertEquals(10, updateCount)
    }

    @Test
    fun `tracks in-flight refresh guard and clears active error on observed changes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        val error = WidgetRefreshError(com.fastmask.R.string.error_network, WidgetRefreshErrorAction.RETRY)

        // Begin refresh prevents overlapping starts until finished.
        assertTrue(updater.tryBeginRefresh())
        assertFalse(updater.tryBeginRefresh())
        assertTrue(updater.currentRefreshStatus().isRefreshing)

        updater.finishRefreshFailure(error)
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = error), updater.currentRefreshStatus())

        // Repository mutation clears error automatically.
        repo.emitChange(MaskedEmailChange.Upserted(mask(id = "1", forDomain = "figma.com")))
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())

        // Cache update clears error automatically.
        updater.finishRefreshFailure(error)
        repo.emitCachedSnapshotUpdate()
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())

        // App Lock activation clears error automatically.
        updater.finishRefreshFailure(error)
        appLockSetting.setAppLockEnabled(true)
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())

        // Sign-out clears error automatically.
        updater.finishRefreshFailure(error)
        sessionRepo.signOut()
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())
    }

    @Test
    fun `cancellation during initial refreshAll in tryBeginRefresh rolls back state and allows retry`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val firstRefreshStarted = CompletableDeferred<Unit>()
        val firstRefreshGate = CompletableDeferred<Unit>()
        val observedRefreshingStates = mutableListOf<Boolean>()
        lateinit var updater: FastMaskWidgetUpdater
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = {
                observedRefreshingStates += updater.currentRefreshStatus().isRefreshing
                if (observedRefreshingStates.size == 1) {
                    firstRefreshStarted.complete(Unit)
                    firstRefreshGate.await()
                }
            },
        )

        val job = launch {
            updater.tryBeginRefresh()
        }
        runCurrent()

        assertTrue(firstRefreshStarted.isCompleted)
        assertTrue(updater.currentRefreshStatus().isRefreshing)
        // A concurrent caller does not acquire or clear the in-flight refresh.
        assertFalse(updater.tryBeginRefresh())

        job.cancelAndJoin()

        assertFalse(updater.currentRefreshStatus().isRefreshing)
        assertEquals(listOf(true, false), observedRefreshingStates)

        // A later retry can acquire and finish cleanly.
        assertTrue(updater.tryBeginRefresh())
        assertTrue(updater.currentRefreshStatus().isRefreshing)
        updater.finishRefreshSuccess()
        assertFalse(updater.currentRefreshStatus().isRefreshing)
    }

    @Test
    fun `overlapping completion and new acquisition never clobbers new refreshing status`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        var completionRefreshStarted = CompletableDeferred<Unit>()
        var completionRefreshGate = CompletableDeferred<Unit>()
        var blockNextUpdate = false
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = {
                if (blockNextUpdate) {
                    blockNextUpdate = false
                    completionRefreshStarted.complete(Unit)
                    completionRefreshGate.await()
                }
            },
        )
        val error = WidgetRefreshError(com.fastmask.R.string.error_network, WidgetRefreshErrorAction.RETRY)

        val scenarios: List<Pair<String, suspend () -> Unit>> = listOf(
            "failure" to { updater.finishRefreshFailure(error) },
            "success" to { updater.finishRefreshSuccess() },
            "cancelled" to { updater.finishRefreshCancelled() },
        )

        for ((label, completeRefresh) in scenarios) {
            assertTrue("Expected initial acquisition for $label", updater.tryBeginRefresh())

            completionRefreshStarted = CompletableDeferred()
            completionRefreshGate = CompletableDeferred()
            blockNextUpdate = true

            val completionJob = launch { completeRefresh() }
            runCurrent()
            assertTrue("Expected completion refreshAll to start for $label", completionRefreshStarted.isCompleted)

            // A new refresh acquires while the old completion is still suspended in refreshAll().
            val nextAcquisition = async { updater.tryBeginRefresh() }
            runCurrent()
            assertTrue("Expected new acquisition to stay visibly refreshing ($label)", updater.currentRefreshStatus().isRefreshing)

            // Let the old completion finish; it must not overwrite the new acquisition's isRefreshing = true.
            completionRefreshGate.complete(Unit)
            completionJob.join()
            assertTrue("Expected new acquisition to succeed ($label)", nextAcquisition.await())
            assertTrue("Expected old completion ($label) not to clobber isRefreshing", updater.currentRefreshStatus().isRefreshing)

            // Clean up before the next scenario.
            updater.finishRefreshSuccess()
            assertFalse(updater.currentRefreshStatus().isRefreshing)
        }
    }

    @Test
    fun `concurrent completion and acquisition across threads preserves atomic ownership and status`() = runBlocking {
        val pool = Executors.newFixedThreadPool(2)
        val dispatcher = pool.asCoroutineDispatcher()
        try {
            val repo = FakeMaskedEmailRepository()
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val appLockSetting = FakeAppLockSetting()
            val widgetSetting = FakeWidgetSetting(show = true)
            val updater = FastMaskWidgetUpdater(
                appScope = this,
                ioDispatcher = dispatcher,
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                appLockSetting = appLockSetting,
                widgetSetting = widgetSetting,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                updateWidgets = {},
            )
            val error = WidgetRefreshError(com.fastmask.R.string.error_network, WidgetRefreshErrorAction.RETRY)

            repeat(500) { iteration ->
                assertTrue(updater.tryBeginRefresh())

                val ready = CountDownLatch(2)
                val go = CountDownLatch(1)

                val completer = async(dispatcher) {
                    ready.countDown()
                    assertTrue(go.await(5, TimeUnit.SECONDS))
                    when (iteration % 3) {
                        0 -> updater.finishRefreshSuccess()
                        1 -> updater.finishRefreshFailure(error)
                        else -> updater.finishRefreshCancelled()
                    }
                }
                val acquirer = async(dispatcher) {
                    ready.countDown()
                    assertTrue(go.await(5, TimeUnit.SECONDS))
                    while (!updater.tryBeginRefresh()) {
                        Thread.yield()
                    }
                }

                assertTrue(ready.await(5, TimeUnit.SECONDS))
                go.countDown()

                acquirer.await()
                completer.await()

                // After the new caller acquired and the old completion returned, status must still show refreshing.
                assertTrue(
                    "Iteration $iteration (${iteration % 3}): old completion overwrote new acquisition's isRefreshing",
                    updater.currentRefreshStatus().isRefreshing,
                )
                updater.finishRefreshSuccess()
                assertFalse(updater.currentRefreshStatus().isRefreshing)
            }
        } finally {
            dispatcher.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `burst single-mask mutation coalesces cache patch and repository change into one update pass`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Seed cache snapshot first, then settle.
        repo.emitCachedSnapshotUpdate()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(2, updateCount)

        // Single-mask mutation emits both cachedSnapshotUpdates and repository changes.
        val updated = mask(id = "2", forDomain = "stripe.com")
        repo.emitCachedSnapshotUpdate()
        advanceTimeBy(10L)
        repo.emitChange(MaskedEmailChange.Upserted(updated))

        // Still inside debounce window: no update yet.
        assertEquals(2, updateCount)

        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(3, updateCount)
    }

    @Test
    fun `manual refresh runs immediately and cancels pending debounced observer pass`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Simulates RefreshWidgetAction: getMaskedEmails() updates cache (emitting cachedSnapshotUpdates),
        // followed immediately by updater.refreshAll().
        repo.emitCachedSnapshotUpdate()
        updater.refreshAll()
        assertEquals(2, updateCount)

        // Advance well past the debounce window: the cancelled observer pass must not fire a second time.
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS * 4)
        runCurrent()
        assertEquals(2, updateCount)

        // Offline manual refresh (no cache emission) still updates immediately.
        updater.refreshAll()
        assertEquals(3, updateCount)

        // A reactive trigger arriving after an explicit refreshAll is not dropped.
        repo.emitChange(MaskedEmailChange.Upserted(mask(id = "2")))
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(4, updateCount)
    }

    @Test
    fun `sign-out transition coalesces cache clear, opt-in reset, and session change into one update pass`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Mirrors SessionRepositoryImpl.signOut(): clearAccountCaches() + widgetSetting reset + session update.
        repo.emitCachedSnapshotUpdate()
        widgetSetting.setShowAddresses(false)
        sessionRepo.signOut()

        assertEquals(1, updateCount)

        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(2, updateCount)
    }

    private data class TestGlanceId(val id: Int) : GlanceId

    private fun catalogOf(count: Int, baseTime: Instant): List<MaskedEmail> =
        (1..count).map { index ->
            mask(
                id = "m-$index",
                email = "mask$index@fastmail.com",
                state = EmailState.ENABLED,
                forDomain = "service$index.example",
                createdAt = baseTime.plusSeconds(index.toLong()),
                lastMessageAt = baseTime.plusSeconds(index.toLong()),
            )
        }

    @Test
    fun `skips loadState and refreshVersion increment when no widget is placed`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()
        var loadCalls = 0
        var widgetUpdates = 0

        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                FastMaskWidgetState.Empty()
            },
            placedWidgets = { emptyList() },
            updateWidget = { widgetUpdates++ },
            formatUpdatedLabel = { "Updated just now" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        updater.refreshAll()

        assertEquals(0, loadCalls)
        assertEquals(0, widgetUpdates)
        assertEquals(0L, updater.refreshVersion.value)
    }

    @Test
    fun `unchanged sync with compact-only or non-mask widgets triggers zero loadState calls and zero widget updates`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val masks = catalogOf(500, baseTime)
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = masks, cachedAt = baseTime),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        // Case A: W = 3 compact-only widgets
        val compactWidgets = listOf(
            PlacedWidget(TestGlanceId(1), WidgetSizeClass.COMPACT),
            PlacedWidget(TestGlanceId(2), WidgetSizeClass.COMPACT),
            PlacedWidget(TestGlanceId(3), WidgetSizeClass.COMPACT),
        )
        var compactLoadCalls = 0
        val compactUpdatedIds = mutableListOf<GlanceId>()
        lateinit var compactUpdater: FastMaskWidgetUpdater
        val compactLoader = FastMaskWidgetStateLoader(
            appLockSetting = appLockSetting,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            refreshStatusProvider = { compactUpdater.currentRefreshStatus() },
        )
        compactUpdater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                compactLoadCalls++
                compactLoader.loadState()
            },
            placedWidgets = { compactWidgets },
            updateWidget = { compactUpdatedIds += it },
            formatUpdatedLabel = { "Updated ${it.epochSecond}" },
        )

        compactUpdater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, compactLoadCalls)
        assertEquals(3, compactUpdatedIds.size)

        compactLoadCalls = 0
        compactUpdatedIds.clear()

        // Unchanged periodic sync advances cachedAt and emits FRESHNESS.
        repo.cached = CachedMasks(masks = masks, cachedAt = baseTime.plusSeconds(900))
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(0, compactLoadCalls)
        assertEquals(0, compactUpdatedIds.size)

        // Case B: W = 3 expanded widgets in non-mask states (Locked, SignedOut, Demo, CreateOnly)
        val expandedWidgets = listOf(
            PlacedWidget(TestGlanceId(10), WidgetSizeClass.EXPANDED),
            PlacedWidget(TestGlanceId(11), WidgetSizeClass.EXPANDED),
            PlacedWidget(TestGlanceId(12), WidgetSizeClass.EXPANDED),
        )
        val nonMaskStates: List<Pair<String, suspend () -> Unit>> = listOf(
            "Locked" to {
                appLockSetting.setAppLockEnabled(true)
                sessionRepo.signIn("test-token")
                widgetSetting.setShowAddresses(true)
            },
            "SignedOut" to {
                appLockSetting.setAppLockEnabled(false)
                sessionRepo.signOut()
                widgetSetting.setShowAddresses(true)
            },
            "Demo" to {
                appLockSetting.setAppLockEnabled(false)
                sessionRepo.enterDemo()
                widgetSetting.setShowAddresses(true)
            },
            "CreateOnly" to {
                appLockSetting.setAppLockEnabled(false)
                sessionRepo.signIn("test-token")
                widgetSetting.setShowAddresses(false)
            },
        )

        for ((label, configureState) in nonMaskStates) {
            configureState()
            var loadCalls = 0
            val updatedIds = mutableListOf<GlanceId>()
            lateinit var updater: FastMaskWidgetUpdater
            val loader = FastMaskWidgetStateLoader(
                appLockSetting = appLockSetting,
                sessionRepository = sessionRepo,
                maskedEmailRepository = repo,
                widgetSetting = widgetSetting,
                pinnedMasksRepository = pinnedRepo,
                refreshStatusProvider = { updater.currentRefreshStatus() },
            )
            updater = FastMaskWidgetUpdater(
                appScope = backgroundScope,
                ioDispatcher = dispatcher,
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                appLockSetting = appLockSetting,
                widgetSetting = widgetSetting,
                pinnedMasksRepository = pinnedRepo,
                loadState = {
                    loadCalls++
                    loader.loadState()
                },
                placedWidgets = { expandedWidgets },
                updateWidget = { updatedIds += it },
                formatUpdatedLabel = { "Updated ${it.epochSecond}" },
            )

            updater.startObserving()
            advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
            runCurrent()
            assertEquals("Initial pass for $label", 1, loadCalls)
            assertEquals("Initial pass for $label", 3, updatedIds.size)

            loadCalls = 0
            updatedIds.clear()

            repo.cached = CachedMasks(masks = masks, cachedAt = baseTime.plusSeconds(1_800))
            repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
            advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
            runCurrent()

            assertEquals("Freshness sync for $label must skip loadState()", 0, loadCalls)
            assertEquals("Freshness sync for $label must skip widget updates", 0, updatedIds.size)
        }
    }

    @Test
    fun `unchanged sync with one expanded populated widget and two compact widgets updates only expanded widget when updatedLabel changes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val masks = catalogOf(500, baseTime)
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = masks, cachedAt = baseTime),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        val expandedId = TestGlanceId(1)
        val compactId1 = TestGlanceId(2)
        val compactId2 = TestGlanceId(3)
        val placed = listOf(
            PlacedWidget(expandedId, WidgetSizeClass.EXPANDED),
            PlacedWidget(compactId1, WidgetSizeClass.COMPACT),
            PlacedWidget(compactId2, WidgetSizeClass.COMPACT),
        )

        var currentLabel = "Updated 15 min. ago"
        var loadCalls = 0
        val updatedIds = mutableListOf<GlanceId>()
        lateinit var updater: FastMaskWidgetUpdater
        val loader = FastMaskWidgetStateLoader(
            appLockSetting = appLockSetting,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            refreshStatusProvider = { updater.currentRefreshStatus() },
        )
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                loader.loadState()
            },
            placedWidgets = { placed },
            updateWidget = { updatedIds += it },
            formatUpdatedLabel = { currentLabel },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(listOf(expandedId, compactId1, compactId2), updatedIds)

        // Subcase 1: updatedLabel unchanged -> 1 loadState() call, 0 widget updates.
        loadCalls = 0
        updatedIds.clear()
        repo.cached = CachedMasks(masks = masks, cachedAt = baseTime.plusSeconds(10))
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertTrue(updatedIds.isEmpty())

        // Subcase 2: updatedLabel changes -> 1 loadState() call, 1 expanded widget update only.
        loadCalls = 0
        updatedIds.clear()
        currentLabel = "Updated just now"
        repo.cached = CachedMasks(masks = masks, cachedAt = baseTime.plusSeconds(900))
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertEquals(listOf(expandedId), updatedIds)

        // Subcase 3: Manual refresh updates only expanded widget, leaving compact widgets untouched.
        loadCalls = 0
        updatedIds.clear()
        assertTrue(updater.tryBeginRefresh())
        assertEquals(1, loadCalls)
        assertEquals(listOf(expandedId), updatedIds)

        loadCalls = 0
        updatedIds.clear()
        updater.finishRefreshSuccess()
        assertEquals(1, loadCalls)
        assertEquals(listOf(expandedId), updatedIds)

        // Subcase 4: Lock transition updates all widgets (compact and expanded) immediately.
        loadCalls = 0
        updatedIds.clear()
        appLockSetting.setAppLockEnabled(true)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertEquals(listOf(expandedId, compactId1, compactId2), updatedIds)
    }

    @Test
    fun `off-widget mask edit outside top five triggers one loadState call and zero widget updates`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val masks = catalogOf(500, baseTime)
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = masks, cachedAt = baseTime),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        val placed = listOf(
            PlacedWidget(TestGlanceId(1), WidgetSizeClass.EXPANDED),
            PlacedWidget(TestGlanceId(2), WidgetSizeClass.EXPANDED),
            PlacedWidget(TestGlanceId(3), WidgetSizeClass.COMPACT),
        )

        var loadCalls = 0
        val updatedIds = mutableListOf<GlanceId>()
        lateinit var updater: FastMaskWidgetUpdater
        val loader = FastMaskWidgetStateLoader(
            appLockSetting = appLockSetting,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            refreshStatusProvider = { updater.currentRefreshStatus() },
        )
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                loader.loadState()
            },
            placedWidgets = { placed },
            updateWidget = { updatedIds += it },
            formatUpdatedLabel = { "Updated just now" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(3, updatedIds.size)

        loadCalls = 0
        updatedIds.clear()

        // Edit an older mask (m-1 is oldest out of 500; top five are m-500..m-496).
        val editedOldMask = masks.first().copy(description = "Archived note")
        val updatedCatalog = listOf(editedOldMask) + masks.drop(1)
        repo.cached = CachedMasks(masks = updatedCatalog, cachedAt = baseTime)
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
        repo.emitChange(MaskedEmailChange.Upserted(editedOldMask))
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertEquals(0, updatedIds.size)
    }

    @Test
    fun `top-five mask edit with three expanded widgets triggers one loadState and one top-masks scan via shared snapshot`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val masks = catalogOf(500, baseTime)
        var cachedReads = 0
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = masks, cachedAt = baseTime),
        ).apply {
            beforeCachedRead = { cachedReads++ }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        val w1 = TestGlanceId(1)
        val w2 = TestGlanceId(2)
        val w3 = TestGlanceId(3)
        val placed = listOf(
            PlacedWidget(w1, WidgetSizeClass.EXPANDED),
            PlacedWidget(w2, WidgetSizeClass.EXPANDED),
            PlacedWidget(w3, WidgetSizeClass.EXPANDED),
        )

        var loadCalls = 0
        var scanCalls = 0
        val dispatchedStates = mutableListOf<Pair<GlanceId, FastMaskWidgetState?>>()
        lateinit var updater: FastMaskWidgetUpdater
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                val cached = repo.cachedMaskedEmails()
                scanCalls++
                val top = selectTopActiveMasks(cached?.masks)
                FastMaskWidgetState.Populated(
                    masks = top.map { FastMaskWidgetMaskItem(it.id, it.widgetDisplayLabel(), it.email) },
                    cachedAt = cached?.cachedAt,
                    refreshStatus = updater.currentRefreshStatus(),
                )
            },
            placedWidgets = { placed },
            updateWidget = { glanceId ->
                // Mirrors FastMaskWidget.provideGlance(): reads shared publishedState without re-calling loadState().
                val published = updater.publishedState.value
                assertEquals(updater.refreshVersion.value, published?.version)
                dispatchedStates += glanceId to published?.state
            },
            formatUpdatedLabel = { "Updated just now" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(1, scanCalls)
        assertEquals(1, cachedReads)
        assertEquals(3, dispatchedStates.size)

        loadCalls = 0
        scanCalls = 0
        cachedReads = 0
        dispatchedStates.clear()

        // Edit the most recent mask (m-500, in top five).
        val editedTopMask = masks.last().copy(forDomain = "linear.app")
        val updatedCatalog = masks.dropLast(1) + editedTopMask
        repo.cached = CachedMasks(masks = updatedCatalog, cachedAt = baseTime)
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
        repo.emitChange(MaskedEmailChange.Upserted(editedTopMask))
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertEquals(1, scanCalls)
        assertEquals(1, cachedReads)
        assertEquals(listOf(w1, w2, w3), dispatchedStates.map { it.first })
        val firstState = dispatchedStates.first().second as FastMaskWidgetState.Populated
        assertEquals("linear.app", firstState.masks.first().label)
        assertTrue(dispatchedStates.all { it.second === firstState })
    }

    @Test
    fun `topology change and explicit refreshAll force fresh load and diff reset`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = false)
        val pinnedRepo = FakePinnedMasksRepository()

        val w1 = TestGlanceId(1)
        var loadCalls = 0
        var widgetUpdates = 0

        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                FastMaskWidgetState.CreateOnly
            },
            placedWidgets = { listOf(PlacedWidget(w1, WidgetSizeClass.EXPANDED)) },
            updateWidget = { widgetUpdates++ },
            formatUpdatedLabel = { "Updated just now" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(1, widgetUpdates)

        // Freshness event on CreateOnly is short-circuited.
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(1, widgetUpdates)

        // Topology change (add/resize) invalidates publishedState and forces next pass to reload and update.
        updater.onWidgetTopologyChanged()
        assertEquals(null, updater.publishedState.value)
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.FRESHNESS)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(2, loadCalls)
        assertEquals(2, widgetUpdates)

        // Explicit refreshAll() forces a fresh load and diff reset even when state is unchanged.
        updater.refreshAll()
        assertEquals(3, loadCalls)
        assertEquals(3, widgetUpdates)
    }

    @Test
    fun `compact widget resized to expanded after skipped cache update publishes fresh state and dispatches without another event`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val initialMask = mask(
            id = "m-1",
            email = "old@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "old.example",
            createdAt = baseTime,
            lastMessageAt = baseTime,
        )
        val updatedMask = mask(
            id = "m-2",
            email = "new@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "new.example",
            createdAt = baseTime.plusSeconds(60),
            lastMessageAt = baseTime.plusSeconds(60),
        )
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = listOf(initialMask), cachedAt = baseTime),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        val w1 = TestGlanceId(1)
        var placed = listOf(PlacedWidget(w1, WidgetSizeClass.COMPACT))
        var loadCalls = 0
        val updatedIds = mutableListOf<GlanceId>()
        lateinit var updater: FastMaskWidgetUpdater
        val loader = FastMaskWidgetStateLoader(
            appLockSetting = appLockSetting,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            refreshStatusProvider = { updater.currentRefreshStatus() },
        )
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                loader.loadState()
            },
            placedWidgets = { placed },
            updateWidget = { updatedIds += it },
            formatUpdatedLabel = { "Updated ${it.epochSecond}" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(listOf(w1), updatedIds)
        assertEquals(1L, updater.refreshVersion.value)

        // Cache changes expanded entries while only a compact widget is placed -> compact dispatch skipped.
        loadCalls = 0
        updatedIds.clear()
        repo.cached = CachedMasks(masks = listOf(updatedMask), cachedAt = baseTime.plusSeconds(60))
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertTrue("Compact dispatch must remain skipped when READY projection is unchanged", updatedIds.isEmpty())
        assertEquals(1L, updater.refreshVersion.value)
        val silentPublished = updater.publishedState.value?.state as FastMaskWidgetState.Populated
        assertEquals(listOf("new.example"), silentPublished.masks.map { it.label })

        // Resize compact -> expanded without any further cache/repository events.
        loadCalls = 0
        updatedIds.clear()
        placed = listOf(PlacedWidget(w1, WidgetSizeClass.EXPANDED))
        updater.onWidgetTopologyChanged()
        assertEquals(null, updater.publishedState.value)

        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()

        assertEquals(1, loadCalls)
        assertEquals(listOf(w1), updatedIds)
        assertEquals(2L, updater.refreshVersion.value)
        val expandedPublished = updater.publishedState.value
        assertEquals(2L, expandedPublished?.version)
        val populated = expandedPublished?.state as FastMaskWidgetState.Populated
        assertEquals(listOf("new.example"), populated.masks.map { it.label })
    }

    @Test
    fun `widget deletion invalidates topology without scheduling a spurious refresh`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = false)
        val pinnedRepo = FakePinnedMasksRepository()

        val w1 = TestGlanceId(1)
        var loadCalls = 0
        var widgetUpdates = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = {
                loadCalls++
                FastMaskWidgetState.CreateOnly
            },
            placedWidgets = { listOf(PlacedWidget(w1, WidgetSizeClass.EXPANDED)) },
            updateWidget = { widgetUpdates++ },
            formatUpdatedLabel = { "Updated just now" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(1, widgetUpdates)

        updater.onWidgetTopologyChanged(scheduleRefresh = false)
        assertEquals(null, updater.publishedState.value)

        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS * 4)
        runCurrent()
        assertEquals(1, loadCalls)
        assertEquals(1, widgetUpdates)
    }
}
