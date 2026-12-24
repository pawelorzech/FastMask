package com.fastmask.watch

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WatchAccountSnapshot
import com.fastmask.domain.repository.WatchedMaskAlertNotifier
import com.fastmask.domain.repository.WatchedMasksRepository
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant

class WatchedMaskSyncEngineTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val t1 = Instant.parse("2026-06-01T10:00:00Z")
    private val t2 = Instant.parse("2026-06-01T11:00:00Z")

    private fun engine(
        session: Session = Session.ACCOUNT,
        watched: Map<String, Long> = emptyMap(),
        repo: FakeMaskedEmailRepository = FakeMaskedEmailRepository(),
        appLockEnabled: Boolean = false,
        scheduler: FakeWatchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
        notifier: FakeWatchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
    ): Triple<WatchedMaskSyncEngine, FakeWatchedMasksRepository, FakeWatchedMaskAlertNotifier> {
        val watchedRepo = FakeWatchedMasksRepository(watched)
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = session),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = repo,
            appLockSetting = FakeAppLockSetting(enabled = appLockEnabled),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )
        return Triple(engine, watchedRepo, notifier)
    }

    @Test
    fun `cancels work and skips network when not signed into a real account`() = runTest {
        val scheduler = FakeWatchedMaskSyncScheduler()
        val repo = FakeMaskedEmailRepository()
        val (engine, watchedRepo, notifier) = engine(
            session = Session.DEMO,
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = repo,
            scheduler = scheduler,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertEquals(1, scheduler.cancelCalls)
        assertEquals(0, watchedRepo.clearCalls)
        assertEquals(0, repo.getCalls)
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `cancels work and skips network when no masks are watched`() = runTest {
        val scheduler = FakeWatchedMaskSyncScheduler()
        val repo = FakeMaskedEmailRepository()
        val (engine, _, notifier) = engine(
            watched = emptyMap(),
            repo = repo,
            scheduler = scheduler,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertEquals(1, scheduler.cancelCalls)
        assertEquals(0, repo.getCalls)
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `seeded watermark does not trigger alert when lastMessageAt is unchanged`() = runTest {
        val m1 = mask("m1", forDomain = "bank.example", lastMessageAt = t1)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val (engine, _, notifier) = engine(
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = repo,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `detects new mail from null watermark and from older watermark, advancing watermarks before alerting`() = runTest {
        val m1 = mask("m1", forDomain = "shop.example", lastMessageAt = t2)
        val m2 = mask("m2", forDomain = "news.example", lastMessageAt = t1)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val (engine, watchedRepo, notifier) = engine(
            watched = mapOf("m1" to t1.toEpochMilli(), "m2" to -1L),
            repo = repo,
            appLockEnabled = true,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertEquals(
            mapOf("m1" to t2.toEpochMilli(), "m2" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
        assertEquals(setOf("m1", "m2"), notifier.posted.map { it.mask.id }.toSet())
        assertTrue(notifier.posted.all { it.appLockEnabled })
    }

    @Test
    fun `prunes archived and destroyed masks without alerting`() = runTest {
        val archived = mask("m1", state = EmailState.DELETED, lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(archived))
        val (engine, watchedRepo, notifier) = engine(
            watched = mapOf("m1" to t1.toEpochMilli(), "m-destroyed" to t1.toEpochMilli()),
            repo = repo,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `stops cleanly on AuthRejectedException without alerting`() = runTest {
        val repo = FakeMaskedEmailRepository(failure = AuthRejectedException())
        val (engine, _, notifier) = engine(
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = repo,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.FAILURE, outcome)
        assertTrue(notifier.posted.isEmpty())
    }

    @Test
    fun `returns RETRY on RateLimitedException and network errors without alerting`() = runTest {
        val rateLimitedRepo = FakeMaskedEmailRepository(failure = RateLimitedException("429"))
        val (engine1, _, notifier1) = engine(
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = rateLimitedRepo,
        )
        assertEquals(WatchSyncOutcome.RETRY, engine1.run())
        assertTrue(notifier1.posted.isEmpty())

        val ioRepo = FakeMaskedEmailRepository(failure = IOException("offline"))
        val (engine2, _, notifier2) = engine(
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = ioRepo,
        )
        assertEquals(WatchSyncOutcome.RETRY, engine2.run())
        assertTrue(notifier2.posted.isEmpty())
    }

    @Test
    fun `delayed account A fetch after account B sign-in preserves B watches and posts no A alert`() = runTest {
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val accountAMask = mask(
            id = "mask-a",
            forDomain = "account-a-secret.example",
            description = "Account A bank",
            lastMessageAt = t2,
        )
        val delayedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<com.fastmask.domain.model.MaskedEmail>> {
                fetchStarted.complete(Unit)
                releaseFetch.await()
                return Result.success(listOf(accountAMask))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("mask-a" to t1.toEpochMilli()),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = delayedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )

        val syncJob = launch {
            assertEquals(WatchSyncOutcome.SUCCESS, engine.run())
        }
        fetchStarted.await()

        // While account A's fetch is still in flight, user switches to account B (still Session.ACCOUNT)
        // and watches a new mask on account B.
        watchedRepo.switchAccount(
            newOwner = "owner-b",
            newGeneration = 2L,
            initialWatermarks = mapOf("mask-b" to t1.toEpochMilli()),
        )
        releaseFetch.complete(Unit)
        syncJob.join()

        assertEquals(
            "Account B's watches must be preserved intact",
            mapOf("mask-b" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
        assertTrue("No alert from stale account A may be posted", notifier.posted.isEmpty())
        assertEquals("Stale A sync must not cancel B's schedule", 0, scheduler.cancelCalls)
    }

    @Test
    fun `account switch completing before alert publication mutex prevents stale A alert after cancelAllAlerts`() = runTest {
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
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-sync"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val events = mutableListOf<String>()
        val recordingNotifier = object : WatchedMaskAlertNotifier {
            override fun showActivityAlert(
                mask: MaskedEmail,
                appLockEnabled: Boolean,
                accountOwner: String?,
            ): Boolean {
                events += "showActivityAlert:${mask.id}"
                return true
            }

            override fun showDisablePending(maskId: String, accountOwner: String?) = Unit
            override fun showDisableFailure(maskId: String, accountOwner: String, unconfirmed: Boolean) = Unit
            override fun showDisableRequiresUnlock(maskId: String, accountOwner: String?) = Unit
            override fun cancelAlert(maskId: String, accountOwner: String?) = Unit
            override fun cancelAllAlerts() {
                events += "cancelAllAlerts"
            }
        }
        val cacheDir = temp.newFolder("export-cache")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = recordingNotifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        assertTrue(sessionRepo.signIn("token-a").isSuccess)
        events.clear()
        watchedRepo.setWatched("mask-a", true, lastMessageAt = t1)

        val appLockReadStarted = CompletableDeferred<Unit>()
        val releaseAppLockRead = CompletableDeferred<Unit>()
        val gatedAppLock = object : AppLockSetting by FakeAppLockSetting(enabled = false) {
            override val appLockEnabled: Flow<Boolean> = flow {
                appLockReadStarted.complete(Unit)
                releaseAppLockRead.await()
                emit(false)
            }
        }
        val engine = WatchedMaskSyncEngine(
            sessionRepository = sessionRepo,
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = FakeMaskedEmailRepository(
                emails = listOf(mask("mask-a", forDomain = "a-secret.example", lastMessageAt = t2)),
            ),
            appLockSetting = gatedAppLock,
            syncScheduler = scheduler,
            alertNotifier = recordingNotifier,
        )

        val syncJob = launch {
            assertEquals(WatchSyncOutcome.SUCCESS, engine.run())
        }
        appLockReadStarted.await()

        // Account A has already fetched and claimed the watermark; now B signs in and
        // cancels all alerts before A's publication enters runIfCurrentAccount.
        assertTrue(sessionRepo.signIn("token-b").isSuccess)
        releaseAppLockRead.complete(Unit)
        syncJob.join()

        assertEquals(
            "No stale A alert may be posted after cancelAllAlerts",
            listOf("cancelAllAlerts"),
            events,
        )
    }

    @Test
    fun `non-account worker gated before cleanup preserves B watch and schedule after B signs in`() = runTest {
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
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-non-account"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val cacheDir = temp.newFolder("export-cache-non-account")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = notifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        val nonAccountObserved = CompletableDeferred<Unit>()
        val releaseStaleWorker = CompletableDeferred<Unit>()
        val gatedSessionRepo = object : SessionRepository by sessionRepo {
            override suspend fun current(): Session {
                val result = sessionRepo.current()
                if (result != Session.ACCOUNT) {
                    nonAccountObserved.complete(Unit)
                    releaseStaleWorker.await()
                }
                return result
            }
        }
        val emailRepo = FakeMaskedEmailRepository()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = gatedSessionRepo,
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = emailRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )

        val syncJob = launch {
            assertEquals(WatchSyncOutcome.SUCCESS, engine.run())
        }
        nonAccountObserved.await()

        // While the stale worker is paused after observing SIGNED_OUT, account B signs in
        // and adds a watched mask (which schedules periodic sync).
        assertTrue(sessionRepo.signIn("token-b").isSuccess)
        watchedRepo.setWatched("mask-b", true, lastMessageAt = t1)
        val cancelsBeforeRelease = scheduler.cancelCalls

        releaseStaleWorker.complete(Unit)
        syncJob.join()

        assertEquals(
            "Stale non-account worker must not erase account B's watched masks",
            mapOf("mask-b" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
        assertEquals(
            "Stale non-account worker must not cancel account B's newly scheduled work",
            cancelsBeforeRelease,
            scheduler.cancelCalls,
        )
        assertEquals(1, scheduler.scheduledIntervals.size)
        assertEquals(0, emailRepo.getCalls)
    }

    @Test
    fun `empty-snapshot worker gated while same account adds first watch preserves newly scheduled work`() = runTest {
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
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-empty-race"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val cacheDir = temp.newFolder("export-cache-empty-race")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = notifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        assertTrue(sessionRepo.signIn("token-a").isSuccess)

        val emptySnapshotCaptured = CompletableDeferred<Unit>()
        val releaseEmptyWorker = CompletableDeferred<Unit>()
        val gatedWatchedRepo = object : WatchedMasksRepository by watchedRepo {
            override suspend fun currentAccountSnapshot(): WatchAccountSnapshot? {
                val snapshot = watchedRepo.currentAccountSnapshot()
                if (snapshot != null && snapshot.watermarks.isEmpty()) {
                    emptySnapshotCaptured.complete(Unit)
                    releaseEmptyWorker.await()
                }
                return snapshot
            }
        }
        val emailRepo = FakeMaskedEmailRepository()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = sessionRepo,
            watchedMasksRepository = gatedWatchedRepo,
            maskedEmailRepository = emailRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )

        val syncJob = launch {
            assertEquals(WatchSyncOutcome.SUCCESS, engine.run())
        }
        emptySnapshotCaptured.await()

        // Same account (same owner + generation) adds its first watched mask while the
        // worker is paused after capturing an empty snapshot.
        watchedRepo.setWatched("mask-a", true, lastMessageAt = t1)
        assertEquals(1, scheduler.scheduledIntervals.size)
        val cancelsBeforeRelease = scheduler.cancelCalls

        releaseEmptyWorker.complete(Unit)
        syncJob.join()

        assertEquals(
            "Stale empty-snapshot worker must not cancel newly scheduled work for the same account",
            cancelsBeforeRelease,
            scheduler.cancelCalls,
        )
        assertEquals(
            mapOf("mask-a" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
        assertEquals(0, emailRepo.getCalls)
    }

    @Test
    fun `does not advance watermarks when showActivityAlert returns false`() = runTest {
        val m1 = mask("m1", forDomain = "shop.example", lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val notifier = FakeWatchedMaskAlertNotifier().apply {
            showActivityAlertResult = { false }
        }
        val (engine, watchedRepo, _) = engine(
            watched = mapOf("m1" to t1.toEpochMilli()),
            repo = repo,
            notifier = notifier,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertTrue(notifier.posted.isEmpty())
        assertEquals(
            "Watermark must remain at t1 when alert could not post",
            mapOf("m1" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
    }

    @Test
    fun `advances watermarks only for masks where showActivityAlert returns true`() = runTest {
        val m1 = mask("m1", forDomain = "one.example", lastMessageAt = t2)
        val m2 = mask("m2", forDomain = "two.example", lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val notifier = FakeWatchedMaskAlertNotifier().apply {
            showActivityAlertResult = { it.id == "m1" }
        }
        val (engine, watchedRepo, _) = engine(
            watched = mapOf("m1" to t1.toEpochMilli(), "m2" to t1.toEpochMilli()),
            repo = repo,
            notifier = notifier,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertEquals(listOf("m1"), notifier.posted.map { it.mask.id })
        assertEquals(
            mapOf("m1" to t2.toEpochMilli(), "m2" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
    }

    @Test
    fun `prunes deleted and destroyed masks even when showActivityAlert returns false`() = runTest {
        val active = mask("m-active", forDomain = "live.example", lastMessageAt = t2)
        val archived = mask("m-archived", state = EmailState.DELETED, lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(active, archived))
        val notifier = FakeWatchedMaskAlertNotifier().apply {
            showActivityAlertResult = { false }
        }
        val (engine, watchedRepo, _) = engine(
            watched = mapOf(
                "m-active" to t1.toEpochMilli(),
                "m-archived" to t1.toEpochMilli(),
                "m-destroyed" to t1.toEpochMilli(),
            ),
            repo = repo,
            notifier = notifier,
        )

        val outcome = engine.run()

        assertEquals(WatchSyncOutcome.SUCCESS, outcome)
        assertTrue(notifier.posted.isEmpty())
        assertEquals(
            mapOf("m-active" to t1.toEpochMilli()),
            watchedRepo.currentWatermarks(),
        )
    }

    @Test
    fun `concurrent runs serialize and do not duplicate alerts`() = runTest {
        val firstFetchStarted = CompletableDeferred<Unit>()
        val releaseFirstFetch = CompletableDeferred<Unit>()
        var fetchCount = 0
        val m1 = mask("m1", forDomain = "bank.example", lastMessageAt = t2)
        val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetchCount++
                if (fetchCount == 1) {
                    firstFetchStarted.complete(Unit)
                    releaseFirstFetch.await()
                }
                return Result.success(listOf(m1))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(mapOf("m1" to t1.toEpochMilli()))
        val notifier = FakeWatchedMaskAlertNotifier()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = notifier,
        )

        val job1 = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine.run()) }
        firstFetchStarted.await()
        val job2 = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine.run()) }
        releaseFirstFetch.complete(Unit)
        job1.join()
        job2.join()

        assertEquals(1, notifier.posted.size)
        assertEquals("m1", notifier.posted.single().mask.id)
        assertEquals(mapOf("m1" to t2.toEpochMilli()), watchedRepo.currentWatermarks())
    }

    @Test
    fun `blocked fetch followed by unwatch skips alert delivery and does not re-add mask`() = runTest {
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val m1 = mask("m1", forDomain = "secret-bank.example", lastMessageAt = t2)
        val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetchStarted.complete(Unit)
                releaseFetch.await()
                return Result.success(listOf(m1))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(mapOf("m1" to t1.toEpochMilli()))
        val notifier = FakeWatchedMaskAlertNotifier()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = notifier,
        )

        val syncJob = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine.run()) }
        fetchStarted.await()

        // User opts out while fetch is still in flight.
        watchedRepo.setWatched("m1", false)
        releaseFetch.complete(Unit)
        syncJob.join()

        assertTrue("Unwatched mask must not post an alert", notifier.posted.isEmpty())
        assertTrue("Unwatched mask must not be re-added", watchedRepo.currentWatermarks().isEmpty())
    }

    @Test
    fun `blocked fetch followed by unwatch and rewatch with newer watermark skips alert delivery`() = runTest {
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val m1 = mask("m1", forDomain = "shop.example", lastMessageAt = t2)
        val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetchStarted.complete(Unit)
                releaseFetch.await()
                return Result.success(listOf(m1))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(mapOf("m1" to t1.toEpochMilli()))
        val notifier = FakeWatchedMaskAlertNotifier()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = notifier,
        )

        val syncJob = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine.run()) }
        fetchStarted.await()

        // User unwatches and rewatches after already seeing t2.
        watchedRepo.setWatched("m1", false)
        watchedRepo.setWatched("m1", true, lastMessageAt = t2)
        releaseFetch.complete(Unit)
        syncJob.join()

        assertTrue("Rewatched mask already at t2 must not post duplicate alert", notifier.posted.isEmpty())
        assertEquals(mapOf("m1" to t2.toEpochMilli()), watchedRepo.currentWatermarks())
    }

    @Test
    fun `blocked fetch followed by unwatch and rewatch with older watermark delivers alert and advances watermark`() = runTest {
        val fetchStarted = CompletableDeferred<Unit>()
        val releaseFetch = CompletableDeferred<Unit>()
        val m1 = mask("m1", forDomain = "shop.example", lastMessageAt = t2)
        val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetchStarted.complete(Unit)
                releaseFetch.await()
                return Result.success(listOf(m1))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(mapOf("m1" to t1.toEpochMilli()))
        val notifier = FakeWatchedMaskAlertNotifier()
        val engine = WatchedMaskSyncEngine(
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = FakeWatchedMaskSyncScheduler(),
            alertNotifier = notifier,
        )

        val syncJob = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine.run()) }
        fetchStarted.await()

        // User unwatches and immediately rewatches with an older watermark (< t2).
        watchedRepo.setWatched("m1", false)
        watchedRepo.setWatched("m1", true, lastMessageAt = t1)
        releaseFetch.complete(Unit)
        syncJob.join()

        assertEquals(listOf("m1"), notifier.posted.map { it.mask.id })
        assertEquals(mapOf("m1" to t2.toEpochMilli()), watchedRepo.currentWatermarks())
    }

    @Test
    fun `concurrent claims across separate engines deliver at most once and allow retry after failed delivery`() = runTest {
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
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-concurrent-claim"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val notifier = FakeWatchedMaskAlertNotifier()
        val cacheDir = temp.newFolder("export-cache-concurrent-claim")
        val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = notifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )

        assertTrue(sessionRepo.signIn("token-a").isSuccess)
        watchedRepo.setWatched("m1", true, lastMessageAt = t1)

        val m1 = mask("m1", forDomain = "bank.example", lastMessageAt = t2)
        val fetch1Started = CompletableDeferred<Unit>()
        val fetch2Started = CompletableDeferred<Unit>()
        val releaseFetches = CompletableDeferred<Unit>()
        val gatedRepo1 = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetch1Started.complete(Unit)
                releaseFetches.await()
                return Result.success(listOf(m1))
            }
        }
        val gatedRepo2 = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun getMaskedEmails(): Result<List<MaskedEmail>> {
                fetch2Started.complete(Unit)
                releaseFetches.await()
                return Result.success(listOf(m1))
            }
        }

        // First attempt returns false (blocked), second attempt returns true; only one alert
        // should be posted and watermark should advance only on the successful delivery.
        var attempts = 0
        notifier.showActivityAlertResult = {
            attempts++
            attempts > 1
        }

        val engine1 = WatchedMaskSyncEngine(
            sessionRepository = sessionRepo,
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo1,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )
        val engine2 = WatchedMaskSyncEngine(
            sessionRepository = sessionRepo,
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo2,
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )

        val job1 = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine1.run()) }
        val job2 = launch { assertEquals(WatchSyncOutcome.SUCCESS, engine2.run()) }
        fetch1Started.await()
        fetch2Started.await()
        releaseFetches.complete(Unit)
        job1.join()
        job2.join()

        assertEquals(2, attempts)
        assertEquals(1, notifier.posted.size)
        assertEquals("m1", notifier.posted.single().mask.id)
        assertEquals(mapOf("m1" to t2.toEpochMilli()), watchedRepo.currentWatermarks())

        // A third run after the committed claim must not re-alert.
        val engine3 = WatchedMaskSyncEngine(
            sessionRepository = sessionRepo,
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = FakeMaskedEmailRepository(emails = listOf(m1)),
            appLockSetting = FakeAppLockSetting(enabled = false),
            syncScheduler = scheduler,
            alertNotifier = notifier,
        )
        assertEquals(WatchSyncOutcome.SUCCESS, engine3.run())
        assertEquals(2, attempts)
        assertEquals(1, notifier.posted.size)
    }
}
