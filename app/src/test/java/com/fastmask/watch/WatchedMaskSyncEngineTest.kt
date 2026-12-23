package com.fastmask.watch

import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Instant

class WatchedMaskSyncEngineTest {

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
        assertEquals(1, watchedRepo.clearCalls)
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
}
