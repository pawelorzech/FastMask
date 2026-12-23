package com.fastmask.ui.widget

import com.fastmask.data.local.AesGcmCrypto
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.LegacyCacheReader
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class FastMaskWidgetUpdaterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val passthroughCrypto = object : AesGcmCrypto {
        private val header = byteArrayOf(0x46, 0x4D, 0x01)
        override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
            bytes.size >= header.size && bytes.copyOf(header.size).contentEquals(header)
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = header + plaintext
        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
            envelope.copyOfRange(header.size, envelope.size)
    }

    private val noOpLegacyReader = object : LegacyCacheReader {
        override fun readBytes(file: File): ByteArray = error("unused")
    }

    @Test
    fun `refreshes widgets on repository changes, cache updates, sign out, app lock and the list switch`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )

        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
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
        cache.refresh(owner = "owner-1") { Result.success(listOf(mask(id = "1"))) }
        settleDebounce()
        assertEquals(3, updateCount)

        // 3. App Lock armed
        lockStore.setAppLockEnabled(true)
        settleDebounce()
        assertEquals(4, updateCount)

        // 4. Sign out
        sessionRepo.signOut()
        settleDebounce()
        assertEquals(5, updateCount)

        // 5. Cache clear (sign-out cleanup)
        cache.clear()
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
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        val error = WidgetRefreshError(com.fastmask.R.string.error_network, WidgetRefreshErrorAction.RETRY)

        // Begin refresh prevents overlapping starts until finished.
        org.junit.Assert.assertTrue(updater.tryBeginRefresh())
        org.junit.Assert.assertFalse(updater.tryBeginRefresh())
        org.junit.Assert.assertTrue(updater.currentRefreshStatus().isRefreshing)

        updater.finishRefreshFailure(error)
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = error), updater.currentRefreshStatus())

        // Repository mutation clears error automatically.
        repo.emitChange(MaskedEmailChange.Upserted(mask(id = "1", forDomain = "figma.com")))
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())

        // Cache update clears error automatically.
        updater.finishRefreshFailure(error)
        cache.refresh(owner = "owner-1") { Result.success(listOf(mask(id = "1"))) }
        assertEquals(WidgetRefreshStatus(isRefreshing = false, error = null), updater.currentRefreshStatus())

        // App Lock activation clears error automatically.
        updater.finishRefreshFailure(error)
        lockStore.setAppLockEnabled(true)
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
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )
        val widgetSetting = FakeWidgetSetting(show = true)
        val firstRefreshStarted = CompletableDeferred<Unit>()
        val firstRefreshGate = CompletableDeferred<Unit>()
        val observedRefreshingStates = mutableListOf<Boolean>()
        lateinit var updater: FastMaskWidgetUpdater
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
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
    fun `burst single-mask mutation coalesces cache patch and repository change into one update pass`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Seed cache snapshot first, then settle.
        cache.refresh(owner = "owner-1") { Result.success(listOf(mask(id = "1"))) }
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(2, updateCount)

        // Single-mask mutation emits both snapshotUpdates (via cache.upsert) and repository changes.
        val updated = mask(id = "2", forDomain = "stripe.com")
        cache.upsert(owner = "owner-1", mask = updated)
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
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Simulates RefreshWidgetAction: getMaskedEmails() updates cache (emitting snapshotUpdates),
        // followed immediately by updater.refreshAll().
        cache.refresh(owner = "owner-1") { Result.success(listOf(mask(id = "1"))) }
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
        val lockStore = AppLockStore(FakePreferencesDataStore())
        val cache = MaskedEmailCache(
            filesDirProvider = { temp.root },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = passthroughCrypto,
            legacyReader = noOpLegacyReader,
        )
        val widgetSetting = FakeWidgetSetting(show = true)
        var updateCount = 0
        val updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            maskedEmailCache = cache,
            sessionRepository = sessionRepo,
            appLockStore = lockStore,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { updateCount++ },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(1, updateCount)

        // Mirrors SessionRepositoryImpl.signOut(): clearAccountCaches() + widgetSetting reset + session update.
        cache.clear()
        widgetSetting.setShowAddresses(false)
        sessionRepo.signOut()

        assertEquals(1, updateCount)

        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(2, updateCount)
    }
}
