package com.fastmask.ui.widget

import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
}
