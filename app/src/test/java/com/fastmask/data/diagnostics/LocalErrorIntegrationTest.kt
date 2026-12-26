package com.fastmask.data.diagnostics

import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeLocalErrorLogRepository
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.watch.WatchedMaskSyncEngine
import io.mockk.coJustRun
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalErrorIntegrationTest {

    @Test
    fun `watched mask sync engine records WATCH error when fetch fails`() = runTest {
        val localErrorRepo = FakeLocalErrorLogRepository(initialEnabled = true)
        val failingRepo = FakeMaskedEmailRepository(
            failure = RateLimitedException("Rate limited"),
        )
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = FakeWatchedMasksRepository(mapOf("m1" to 1_700_000_000_000L)),
            maskedEmailRepository = failingRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = FakeWatchedMaskAlertNotifier(),
            localErrorLogger = localErrorRepo,
        )

        engine.run()

        val entries = localErrorRepo.currentEntries()
        assertEquals(1, entries.size)
        assertEquals(LocalErrorSubsystem.WATCH, entries.first().subsystem)
        assertEquals("RateLimitedException", entries.first().exceptionClass)
    }

    @Test
    fun `session signOut clears local error logs`() = runTest {
        val localErrorRepo = FakeLocalErrorLogRepository(initialEnabled = true)
        localErrorRepo.record(
            subsystem = LocalErrorSubsystem.SYNC,
            source = "JMAP Sync",
            throwable = RuntimeException("sync failed"),
        )
        assertEquals(1, localErrorRepo.currentEntries().size)

        val tokenStorage = mockk<TokenStorage>(relaxed = true)
        val jmapApi = mockk<JmapApi>(relaxed = true)
        val sessionStore = mockk<SessionStore>(relaxed = true)
        val demoRepo = mockk<DemoMaskedEmailRepositoryImpl>(relaxed = true)
        val exportCache = mockk<ExportCache>(relaxed = true)
        val maskCache = mockk<MaskedEmailCache>(relaxed = true)
        val pinnedStore = mockk<PinnedMasksStore>(relaxed = true)
        val watchedStore = mockk<WatchedMasksStore>(relaxed = true)
        val watchScheduler = FakeWatchedMaskSyncScheduler()
        val watchNotifier = FakeWatchedMaskAlertNotifier()
        val widgetSetting = FakeWidgetSetting()

        coJustRun { tokenStorage.clearToken() }
        coJustRun { maskCache.clear() }
        coJustRun { pinnedStore.clear() }
        coJustRun { watchedStore.clear() }
        justRun { exportCache.clear() }

        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = demoRepo,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedStore,
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = watchScheduler,
            watchedMaskAlertNotifier = watchNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            localErrorLogRepository = localErrorRepo,
        )

        sessionRepo.signOut()

        assertTrue(localErrorRepo.clearCalls >= 1)
        assertTrue(localErrorRepo.currentEntries().isEmpty())
    }
}
