@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import com.fastmask.R
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class ListSyncCoordinatorTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val t1: Instant = Instant.parse("2026-01-01T10:00:00Z")
    private val t2: Instant = Instant.parse("2026-02-01T10:00:00Z")
    private val t3: Instant = Instant.parse("2026-03-01T10:00:00Z")

    private suspend fun withScope(block: suspend (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(mainDispatcherRule.dispatcher + SupervisorJob())
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `start loads emails sorted most recent first and refreshes minute epoch`() = runTest {
        withScope { scope ->
            val repo = FakeMaskedEmailRepository(
                emails = listOf(
                    mask("old", createdAt = t1, lastMessageAt = t1),
                    mask("mid", createdAt = t2, lastMessageAt = null),
                    mask("new", createdAt = t1, lastMessageAt = t3),
                ),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            var epochRefreshes = 0
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 10_000L },
                onRefreshMinuteEpoch = { epochRefreshes++ },
            )

            coordinator.start()
            advanceUntilIdle()

            assertEquals(listOf("new", "mid", "old"), coordinator.emailsFlow.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertNull(uiState.value.error)
            assertEquals(1, epochRefreshes)
        }
    }

    @Test
    fun `refreshIfStale skips fresh fetches and refreshes once stale threshold passes`() = runTest {
        withScope { scope ->
            val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            var now = 1_000L
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { now },
            )

            coordinator.start()
            advanceUntilIdle()
            assertEquals(1, repo.getCalls)

            now += MaskedEmailListViewModel.STALE_AFTER_MS - 1L
            coordinator.refreshIfStale()
            advanceUntilIdle()
            assertEquals(1, repo.getCalls)

            now += 2L
            coordinator.refreshIfStale()
            advanceUntilIdle()
            assertEquals(2, repo.getCalls)
        }
    }

    @Test
    fun `in-flight deltas are reconciled onto fetched snapshot`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", createdAt = t2, lastMessageAt = t2)
            val m3 = mask("m3", createdAt = t3, lastMessageAt = t3)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.beforeGet = { gate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            repo.emitChange(MaskedEmailChange.Upserted(m3))
            repo.emitChange(MaskedEmailChange.Destroyed("m1"))
            runCurrent()

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("m3", "m2"), coordinator.emailsFlow.value.emails.map { it.id })
        }
    }

    @Test
    fun `full refresh change triggers silent refresh without clearing existing data`() = runTest {
        withScope { scope ->
            val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            advanceUntilIdle()
            assertEquals(1, repo.getCalls)

            repo.emails = listOf(mask("m1"), mask("m2"))
            repo.emitChange(MaskedEmailChange.FullRefresh())
            advanceUntilIdle()

            assertEquals(2, repo.getCalls)
            assertEquals(setOf("m1", "m2"), coordinator.emailsFlow.value.emails.map { it.id }.toSet())
        }
    }

    @Test
    fun `io failure falls back to cached masks silently and subsequent io failure keeps offline state`() = runTest {
        withScope { scope ->
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                failure = IOException("offline"),
                cached = CachedMasks(masks = listOf(mask("cached-1")), cachedAt = cachedTime),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            advanceUntilIdle()

            assertEquals(listOf("cached-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(cachedTime, uiState.value.cachedAt)
            assertNull(uiState.value.error)

            // Manual refresh while already offline with IOException must not stack an error banner.
            coordinator.loadMaskedEmails()
            advanceUntilIdle()

            assertFalse(uiState.value.isLoading)
            assertEquals(cachedTime, uiState.value.cachedAt)
            assertNull(uiState.value.error)
        }
    }

    @Test
    fun `non-io failure with cached masks surfaces error alongside cached snapshot`() = runTest {
        withScope { scope ->
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                failure = IllegalStateException("server error"),
                cached = CachedMasks(masks = listOf(mask("cached-1")), cachedAt = cachedTime),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            advanceUntilIdle()

            assertEquals(listOf("cached-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(cachedTime, uiState.value.cachedAt)
            assertNotNull(uiState.value.error)
            assertEquals(UiErrorAction.RETRY, uiState.value.error?.action)
        }
    }

    @Test
    fun `applyDelta upserts replaces and destroys without mutating original list`() {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.DISABLED)
        val initial = listOf(m1, m2)

        val updatedM1 = m1.copy(state = EmailState.DELETED)
        val afterReplace = initial.applyDelta(MaskedEmailChange.Upserted(updatedM1))
        assertEquals(listOf(updatedM1, m2), afterReplace)
        assertEquals(EmailState.ENABLED, initial.first().state)

        val m3 = mask("m3")
        val afterInsert = afterReplace.applyDelta(MaskedEmailChange.Upserted(m3))
        assertEquals(listOf("m3", "m1", "m2"), afterInsert.map { it.id })

        val afterDestroy = afterInsert.applyDelta(MaskedEmailChange.Destroyed("m1"))
        assertEquals(listOf("m3", "m2"), afterDestroy.map { it.id })
        assertTrue(afterDestroy.applyDelta(MaskedEmailChange.Destroyed("missing")) === afterDestroy)
    }

    @Test
    fun `silent refresh preserves non-retryable mutation error`() = runTest {
        withScope { scope ->
            val m1 = mask("m1")
            val repo = FakeMaskedEmailRepository(emails = listOf(m1))
            val mutationError = UiError(R.string.error_update_mask, UiErrorAction.NONE)
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(m1), error = mutationError))
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.refreshMaskedEmails()
            advanceUntilIdle()

            assertEquals(mutationError, uiState.value.error)
        }
    }

    @Test
    fun `batchUpserted updates masks in place without triggering getMaskedEmails or re-sorting when lastActivityAt is unchanged`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val m3 = mask("m3", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            advanceUntilIdle()
            assertEquals(1, repo.getCalls)
            assertEquals(listOf("m1", "m2", "m3"), coordinator.emailsFlow.value.emails.map { it.id })

            repo.emitChange(
                MaskedEmailChange.BatchUpserted(
                    listOf(
                        m1.copy(state = EmailState.DISABLED),
                        m3.copy(state = EmailState.DELETED),
                    ),
                ),
            )
            advanceUntilIdle()

            assertEquals(1, repo.getCalls)
            assertEquals(listOf("m1", "m2", "m3"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(EmailState.DISABLED, coordinator.emailsFlow.value.emails[0].state)
            assertEquals(EmailState.ENABLED, coordinator.emailsFlow.value.emails[1].state)
            assertEquals(EmailState.DELETED, coordinator.emailsFlow.value.emails[2].state)
        }
    }

    @Test
    fun `batchUpserted re-sorts when lastActivityAt changes or a new mask is present`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            advanceUntilIdle()
            assertEquals(listOf("m2", "m1"), coordinator.emailsFlow.value.emails.map { it.id })

            val m1Bumped = m1.copy(state = EmailState.DISABLED, lastMessageAt = t3)
            val m3New = mask("m3", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2.plusSeconds(10))
            repo.emitChange(MaskedEmailChange.BatchUpserted(listOf(m1Bumped, m3New)))
            advanceUntilIdle()

            assertEquals(1, repo.getCalls)
            assertEquals(listOf("m1", "m3", "m2"), coordinator.emailsFlow.value.emails.map { it.id })
        }
    }

    @Test
    fun `in-flight batchUpserted is reconciled onto fetched snapshot`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.beforeGet = { gate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            repo.emitChange(
                MaskedEmailChange.BatchUpserted(
                    listOf(
                        m1.copy(state = EmailState.DELETED),
                        m2.copy(state = EmailState.DISABLED),
                    ),
                ),
            )
            runCurrent()

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("m2", "m1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(EmailState.DISABLED, coordinator.emailsFlow.value.emails[0].state)
            assertEquals(EmailState.DELETED, coordinator.emailsFlow.value.emails[1].state)
        }
    }

    @Test
    fun `applyDelta handles BatchUpserted without mutating original list`() {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.ENABLED)
        val initial = listOf(m1, m2)

        val updatedM1 = m1.copy(state = EmailState.DISABLED)
        val newM3 = mask("m3", state = EmailState.ENABLED)
        val result = initial.applyDelta(MaskedEmailChange.BatchUpserted(listOf(updatedM1, newM3)))

        assertEquals(listOf("m3", "m1", "m2"), result.map { it.id })
        assertEquals(EmailState.DISABLED, result[1].state)
        assertEquals(EmailState.ENABLED, initial.first().state)
    }

    @Test
    fun `emailsFlow version increments monotonically on fetch and delta changes`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val m3 = mask("m3", state = EmailState.ENABLED, createdAt = t3, lastMessageAt = t3)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            assertEquals(0L, coordinator.emailsFlow.value.version)

            coordinator.start()
            advanceUntilIdle()
            assertEquals(1L, coordinator.emailsFlow.value.version)

            repo.emitChange(MaskedEmailChange.Upserted(m3))
            advanceUntilIdle()
            assertEquals(2L, coordinator.emailsFlow.value.version)

            repo.emitChange(MaskedEmailChange.BatchUpserted(listOf(m1.copy(state = EmailState.DISABLED))))
            advanceUntilIdle()
            assertEquals(3L, coordinator.emailsFlow.value.version)

            repo.emitChange(MaskedEmailChange.Destroyed("m2"))
            advanceUntilIdle()
            assertEquals(4L, coordinator.emailsFlow.value.version)

            // Destroying an absent id leaves the list and version unchanged.
            repo.emitChange(MaskedEmailChange.Destroyed("missing"))
            advanceUntilIdle()
            assertEquals(4L, coordinator.emailsFlow.value.version)

            repo.emails = listOf(m1, m3, mask("m4", createdAt = t3, lastMessageAt = t3))
            coordinator.refreshMaskedEmails()
            advanceUntilIdle()
            assertEquals(5L, coordinator.emailsFlow.value.version)
        }
    }

    @Test
    fun `applyFetchedEmails awaits current version even when reconciled matches current emailsFlow content`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val awaitGate = CompletableDeferred<Unit>()
            val awaitedVersions = mutableListOf<Long>()
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1))
            repo.beforeGet = { fetchGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                awaitEmailsApplied = { targetVersion ->
                    awaitedVersions.add(targetVersion)
                    awaitGate.await()
                },
            )

            coordinator.start()
            runCurrent()
            assertTrue(uiState.value.isLoading)

            // Delta arrives during fetch and sets _emailsFlow to the exact same content the fetch will reconcile to.
            repo.emitChange(MaskedEmailChange.Upserted(m1))
            runCurrent()
            assertEquals(1L, coordinator.emailsFlow.value.version)

            // Complete fetch: reconciled equals current _emailsFlow.value.emails, yet isLoading must wait for version 1.
            fetchGate.complete(Unit)
            runCurrent()
            assertEquals(listOf(1L), awaitedVersions)
            assertTrue(uiState.value.isLoading)

            awaitGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(uiState.value.isLoading)
        }
    }

    @Test
    fun `upsertMostRecentFirst maintains descending order without full sort`() {
        val m3 = mask("m3", createdAt = t3, lastMessageAt = t3)
        val m2 = mask("m2", createdAt = t2, lastMessageAt = t2)
        val m1 = mask("m1", createdAt = t1, lastMessageAt = t1)
        val mNull = mask("mNull", createdAt = null, lastMessageAt = null)
        val sorted = listOf(m3, m2, m1, mNull)

        // Updating with unchanged lastActivityAt keeps exact index.
        val toggledM2 = m2.copy(state = EmailState.DISABLED)
        val afterInPlace = sorted.upsertMostRecentFirst(toggledM2)
        assertEquals(listOf("m3", "m2", "m1", "mNull"), afterInPlace.map { it.id })
        assertEquals(EmailState.DISABLED, afterInPlace[1].state)

        // Bumping lastActivityAt moves existing mask up.
        val bumpedM1 = m1.copy(lastMessageAt = t3.plusSeconds(60))
        assertEquals(listOf("m1", "m3", "m2", "mNull"), sorted.upsertMostRecentFirst(bumpedM1).map { it.id })

        // Inserting a new mask with middle timestamp lands in sorted position.
        val newMid = mask("newMid", createdAt = t2.plusSeconds(30), lastMessageAt = t2.plusSeconds(30))
        assertEquals(listOf("m3", "newMid", "m2", "m1", "mNull"), sorted.upsertMostRecentFirst(newMid).map { it.id })

        // Inserting a new mask with null timestamp lands before existing null masks at the tail.
        val newNull = mask("newNull", createdAt = null, lastMessageAt = null)
        assertEquals(listOf("m3", "m2", "m1", "newNull", "mNull"), sorted.upsertMostRecentFirst(newNull).map { it.id })
    }

    @Test
    fun `batchUpserted and pendingDeltas reconciliation run on defaultDispatcher`() = runTest {
        withScope { scope ->
            val bgDispatches = AtomicInteger(0)
            val bgDispatcher = object : CoroutineDispatcher() {
                private val delegate = StandardTestDispatcher(testScheduler)
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    bgDispatches.incrementAndGet()
                    delegate.dispatch(context, block)
                }
            }
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", createdAt = t2, lastMessageAt = t2)
            val m3 = mask("m3", createdAt = t3, lastMessageAt = t3)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.beforeGet = { gate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = bgDispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            // Emit an in-flight Upserted delta, then complete fetch.
            repo.emitChange(MaskedEmailChange.Upserted(m3))
            runCurrent()
            bgDispatches.set(0)

            gate.complete(Unit)
            advanceUntilIdle()
            assertTrue("Expected pendingDeltas reconciliation to run on defaultDispatcher", bgDispatches.get() >= 1)
            assertEquals(listOf("m3", "m2", "m1"), coordinator.emailsFlow.value.emails.map { it.id })

            // Emit BatchUpserted and verify it runs on defaultDispatcher.
            bgDispatches.set(0)
            val m1Bumped = m1.copy(lastMessageAt = t3.plusSeconds(10))
            repo.emitChange(MaskedEmailChange.BatchUpserted(listOf(m1Bumped)))
            advanceUntilIdle()
            assertTrue("Expected BatchUpserted to run on defaultDispatcher", bgDispatches.get() >= 1)
            assertEquals(listOf("m1", "m3", "m2"), coordinator.emailsFlow.value.emails.map { it.id })
        }
    }

    @Test
    fun `in-flight batchUpserted suspended on defaultDispatcher still applies after failing refresh with existing data`() = runTest {
        withScope { scope ->
            var holdBgDispatch = false
            val heldTasks = mutableListOf<Pair<CoroutineContext, Runnable>>()
            val delegate = StandardTestDispatcher(testScheduler)
            val bgDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (holdBgDispatch) {
                        heldTasks.add(context to block)
                    } else {
                        delegate.dispatch(context, block)
                    }
                }
            }
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t1)
            val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = bgDispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            // Initial load populates existing displayed data.
            coordinator.start()
            advanceUntilIdle()
            assertEquals(listOf("m2", "m1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("m2", "m1"), uiState.value.emails.map { it.id })

            // Start a gated refresh that will fail on the no-cache/error path.
            val fetchGate = CompletableDeferred<Unit>()
            repo.failure = IOException("network error")
            repo.beforeGet = { fetchGate.await() }
            coordinator.refreshMaskedEmails()
            runCurrent()

            // Emit a BatchUpserted while the failing refresh is in flight and suspend its background sort.
            holdBgDispatch = true
            repo.emitChange(
                MaskedEmailChange.BatchUpserted(
                    listOf(
                        m1.copy(state = EmailState.DISABLED),
                        m2.copy(state = EmailState.DELETED),
                    ),
                ),
            )
            runCurrent()
            assertEquals("Expected BatchUpserted work to be suspended on defaultDispatcher", 1, heldTasks.size)

            // Complete the failing refresh so fetchOnce() exits and clears fetchInFlight/pendingDeltas.
            fetchGate.complete(Unit)
            runCurrent()

            // Resume the suspended BatchUpserted work; it must still update _emailsFlow.
            holdBgDispatch = false
            heldTasks.forEach { (ctx, block) -> delegate.dispatch(ctx, block) }
            heldTasks.clear()
            advanceUntilIdle()

            assertEquals(listOf("m2", "m1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(EmailState.DELETED, coordinator.emailsFlow.value.emails[0].state)
            assertEquals(EmailState.DISABLED, coordinator.emailsFlow.value.emails[1].state)
        }
    }

    @Test
    fun `gated account A Destroyed event delivered after switching to account B does not remove B colliding ID or invoke onDestroyed`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
            val gate = CompletableDeferred<Unit>()
            val rawChanges = kotlinx.coroutines.flow.MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 8)
            val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository(emails = listOf(m1)) {
                override val changes: kotlinx.coroutines.flow.Flow<MaskedEmailChange> = kotlinx.coroutines.flow.flow {
                    rawChanges.collect { change ->
                        gate.await()
                        emit(change)
                    }
                }
            }
            var generation = 1L
            val destroyedCallbacks = mutableListOf<Pair<Set<String>, Long?>>()
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
                onDestroyed = { ids, gen -> destroyedCallbacks += ids to gen },
            )

            coordinator.start()
            runCurrent()
            assertEquals(listOf("m1"), coordinator.emailsFlow.value.emails.map { it.id })

            // Account A emits a single Destroyed event for m1, buffered behind the gate.
            assertTrue(rawChanges.tryEmit(MaskedEmailChange.Destroyed(id = "m1", accountGeneration = 1L)))
            runCurrent()

            // Switch to Account B (generation 2) which has a colliding mask ID "m1".
            generation = 2L

            // Deliver Account A's buffered Destroyed event after the switch.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("m1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertTrue(destroyedCallbacks.isEmpty())
        }
    }

    @Test
    fun `BatchDestroyed invokes onDestroyed once with full id set and skips empty or stale batches`() = runTest {
        withScope { scope ->
            val masks = listOf("m1", "m2", "m3", "m4").map {
                mask(it, state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
            }
            val repo = FakeMaskedEmailRepository(emails = masks)
            var generation = 3L
            val destroyedCallbacks = mutableListOf<Pair<Set<String>, Long?>>()
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
                onDestroyed = { ids, gen -> destroyedCallbacks += ids to gen },
            )

            coordinator.start()
            advanceUntilIdle()

            // Empty batch and stale-generation batch must be ignored.
            repo.emitChange(MaskedEmailChange.BatchDestroyed(ids = emptySet(), accountGeneration = 3L))
            repo.emitChange(MaskedEmailChange.BatchDestroyed(ids = setOf("m1", "m2"), accountGeneration = 2L))
            advanceUntilIdle()
            assertTrue(destroyedCallbacks.isEmpty())
            assertEquals(listOf("m1", "m2", "m3", "m4"), coordinator.emailsFlow.value.emails.map { it.id })

            // Valid multi-mask batch invokes onDestroyed once with the whole set.
            repo.emitChange(MaskedEmailChange.BatchDestroyed(ids = setOf("m1", "m2", "m3"), accountGeneration = 3L))
            advanceUntilIdle()

            assertEquals(listOf("m4"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf(setOf("m1", "m2", "m3") to 3L), destroyedCallbacks)

            // Single Destroyed invokes onDestroyed once with a singleton set.
            repo.emitChange(MaskedEmailChange.Destroyed(id = "m4", accountGeneration = 3L))
            advanceUntilIdle()

            assertTrue(coordinator.emailsFlow.value.emails.isEmpty())
            assertEquals(
                listOf(
                    setOf("m1", "m2", "m3") to 3L,
                    setOf("m4") to 3L,
                ),
                destroyedCallbacks,
            )
        }
    }

    @Test
    fun `gated account A Upserted event delivered after switching to account B does not leak into emailsFlow`() = runTest {
        withScope { scope ->
            val b1 = mask("b1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
            val aliceMask = mask("alice-1", state = EmailState.ENABLED, createdAt = t2, lastMessageAt = t2)
            val gate = CompletableDeferred<Unit>()
            val rawChanges = kotlinx.coroutines.flow.MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 8)
            val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository(emails = listOf(b1)) {
                override val changes: kotlinx.coroutines.flow.Flow<MaskedEmailChange> = kotlinx.coroutines.flow.flow {
                    rawChanges.collect { change ->
                        gate.await()
                        emit(change)
                    }
                }
            }
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            assertEquals(listOf("b1"), coordinator.emailsFlow.value.emails.map { it.id })

            // Account A emits an Upserted event buffered behind the gate.
            assertTrue(rawChanges.tryEmit(MaskedEmailChange.Upserted(mask = aliceMask, accountGeneration = 1L)))
            runCurrent()

            // Switch to Account B / Demo Mode (generation 2).
            generation = 2L

            // Deliver Account A's buffered Upserted event after the switch.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("b1"), coordinator.emailsFlow.value.emails.map { it.id })
        }
    }

    @Test
    fun `gated account A BatchUpserted event delivered after switching to account B does not leak into emailsFlow`() = runTest {
        withScope { scope ->
            val b1 = mask("b1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
            val aliceMask = mask("alice-1", state = EmailState.DISABLED, createdAt = t2, lastMessageAt = t2)
            val collidingMask = mask("b1", state = EmailState.DELETED, createdAt = t2, lastMessageAt = t2)
            val gate = CompletableDeferred<Unit>()
            val rawChanges = kotlinx.coroutines.flow.MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 8)
            val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by FakeMaskedEmailRepository(emails = listOf(b1)) {
                override val changes: kotlinx.coroutines.flow.Flow<MaskedEmailChange> = kotlinx.coroutines.flow.flow {
                    rawChanges.collect { change ->
                        gate.await()
                        emit(change)
                    }
                }
            }
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            assertEquals(listOf("b1"), coordinator.emailsFlow.value.emails.map { it.id })

            // Account A emits a BatchUpserted event buffered behind the gate.
            assertTrue(
                rawChanges.tryEmit(
                    MaskedEmailChange.BatchUpserted(
                        masks = listOf(aliceMask, collidingMask),
                        accountGeneration = 1L,
                    ),
                ),
            )
            runCurrent()

            // Switch to Account B / Demo Mode (generation 2).
            generation = 2L

            // Deliver Account A's buffered BatchUpserted event after the switch.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("b1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(EmailState.ENABLED, coordinator.emailsFlow.value.emails.single().state)
        }
    }

    @Test
    fun `gated account A FullRefresh event delivered after switching to account B does not trigger refresh`() = runTest {
        withScope { scope ->
            val b1 = mask("b1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
            val baseRepo = FakeMaskedEmailRepository(emails = listOf(b1))
            val gate = CompletableDeferred<Unit>()
            val rawChanges = kotlinx.coroutines.flow.MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 8)
            val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by baseRepo {
                override val changes: kotlinx.coroutines.flow.Flow<MaskedEmailChange> = kotlinx.coroutines.flow.flow {
                    rawChanges.collect { change ->
                        gate.await()
                        emit(change)
                    }
                }
            }
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            assertEquals(1, baseRepo.getCalls)

            // Account A emits FullRefresh buffered behind the gate.
            assertTrue(rawChanges.tryEmit(MaskedEmailChange.FullRefresh(accountGeneration = 1L)))
            runCurrent()

            // Switch to Account B / Demo Mode (generation 2).
            generation = 2L

            // Deliver Account A's buffered FullRefresh after the switch.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, baseRepo.getCalls)
        }
    }

    @Test
    fun `start pre-seeds cached masks while initial sync is in flight and replaces them on success`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val cachedOld = mask("cached-old", createdAt = t1, lastMessageAt = t1)
            val cachedNew = mask("cached-new", createdAt = t2, lastMessageAt = t2)
            val freshMask = mask("fresh-1", createdAt = t3, lastMessageAt = t3)
            val repo = FakeMaskedEmailRepository(
                emails = listOf(freshMask),
                cached = CachedMasks(masks = listOf(cachedOld, cachedNew), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val freshFetches = mutableListOf<Pair<List<String>, Long>>()
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { 7L },
                onFreshFetch = { emails, generation -> freshFetches += emails.map { it.id } to generation },
            )

            coordinator.start()
            runCurrent()

            // Pre-seeded from cache while JMAP fetch is still in flight.
            assertEquals(listOf("cached-new", "cached-old"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("cached-new", "cached-old"), uiState.value.emails.map { it.id })
            assertTrue(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)
            assertNull(uiState.value.error)
            assertTrue(freshFetches.isEmpty())

            // Complete initial JMAP fetch: fresh data replaces cache and runs onFreshFetch.
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("fresh-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("fresh-1"), uiState.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)
            assertNull(uiState.value.error)
            assertEquals(listOf(listOf("fresh-1") to 7L), freshFetches)
        }
    }

    @Test
    fun `io failure over pre-seeded cached masks transitions to offline banner without error`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val cachedMask = mask("cached-1", createdAt = t1, lastMessageAt = t1)
            val repo = FakeMaskedEmailRepository(
                failure = IOException("offline"),
                cached = CachedMasks(masks = listOf(cachedMask), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            // During active sync: cached masks visible, refresh indicator on, OfflineBanner hidden.
            assertEquals(listOf("cached-1"), uiState.value.emails.map { it.id })
            assertTrue(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)
            assertNull(uiState.value.error)

            // Initial sync fails with IOException: keep cached masks, stop loading, show OfflineBanner.
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("cached-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("cached-1"), uiState.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertEquals(cachedTime, uiState.value.cachedAt)
            assertNull(uiState.value.error)
            assertNull(uiState.value.inlineError)
        }
    }

    @Test
    fun `non-io failure over pre-seeded cached masks surfaces inline error while keeping cached masks`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val cachedMask = mask("cached-1", createdAt = t1, lastMessageAt = t1)
            val repo = FakeMaskedEmailRepository(
                failure = IllegalStateException("server error"),
                cached = CachedMasks(masks = listOf(cachedMask), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            assertEquals(listOf("cached-1"), uiState.value.emails.map { it.id })
            assertTrue(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)

            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("cached-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("cached-1"), uiState.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertEquals(cachedTime, uiState.value.cachedAt)
            assertNotNull(uiState.value.error)
            assertEquals(uiState.value.error, uiState.value.inlineError)
            assertEquals(UiErrorAction.RETRY, uiState.value.error?.action)
        }
    }

    @Test
    fun `delayed cache read never overwrites faster live network response`() = runTest {
        withScope { scope ->
            val cacheGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("fresh-1", createdAt = t2, lastMessageAt = t2)),
                cached = CachedMasks(masks = listOf(mask("stale-cached", createdAt = t1, lastMessageAt = t1)), cachedAt = cachedTime),
            )
            repo.beforeCachedRead = { cacheGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            assertEquals(listOf("fresh-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)

            // Unblock slow cache read after live fetch already completed.
            cacheGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("fresh-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(listOf("fresh-1"), uiState.value.emails.map { it.id })
            assertNull(uiState.value.cachedAt)
        }
    }

    @Test
    fun `cache seed is discarded when account generation changes during cache read`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cacheGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("account-b-mask", createdAt = t2, lastMessageAt = t2)),
                cached = CachedMasks(masks = listOf(mask("account-a-cached", createdAt = t1, lastMessageAt = t1)), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            repo.beforeCachedRead = { cacheGate.await() }
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            assertTrue(uiState.value.emails.isEmpty())

            // Account switches before the cache read finishes.
            generation = 2L
            cacheGate.complete(Unit)
            runCurrent()

            assertTrue(coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue(uiState.value.emails.isEmpty())
            assertTrue(uiState.value.isLoading)

            fetchGate.complete(Unit)
            advanceUntilIdle()

            // The generation-1 fetch must also be discarded after switching to generation 2.
            assertTrue(coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue(uiState.value.emails.isEmpty())

            // A fresh fetch started under generation 2 loads account B's masks.
            repo.beforeGet = null
            coordinator.loadMaskedEmails()
            advanceUntilIdle()

            assertEquals(listOf("account-b-mask"), coordinator.emailsFlow.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
        }
    }

    @Test
    fun `cache seed reconciles pending deltas without clearing them for the in-flight server fetch`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cacheGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val c1 = mask("c1", createdAt = t1, lastMessageAt = t1)
            val c2 = mask("c2", createdAt = t2, lastMessageAt = t2)
            val mNew = mask("mNew", createdAt = t3, lastMessageAt = t3)
            val repo = FakeMaskedEmailRepository(
                emails = listOf(c1, c2),
                cached = CachedMasks(masks = listOf(c1, c2), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            repo.beforeCachedRead = { cacheGate.await() }
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            coordinator.start()
            runCurrent()

            // Deltas arrive while both cache read and network fetch are in flight.
            repo.emitChange(MaskedEmailChange.Upserted(mNew))
            repo.emitChange(MaskedEmailChange.Destroyed("c1"))
            runCurrent()

            // Cache read finishes first: must reflect both pending deltas.
            cacheGate.complete(Unit)
            runCurrent()

            assertEquals(listOf("mNew", "c2"), coordinator.emailsFlow.value.emails.map { it.id })
            assertTrue(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)

            // Network fetch finishes later: pending deltas must still be reconciled onto server snapshot.
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("mNew", "c2"), coordinator.emailsFlow.value.emails.map { it.id })
            assertFalse(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)
        }
    }

    @Test
    fun `in-flight fetch completing after account generation changes is discarded without leaking masks or invoking onFreshFetch`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1, lastMessageAt = t1)),
            )
            repo.beforeGet = { fetchGate.await() }
            var generation = 1L
            val freshFetches = mutableListOf<Pair<List<String>, Long>>()
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
                onFreshFetch = { emails, gen -> freshFetches += emails.map { it.id } to gen },
            )

            coordinator.start()
            runCurrent()

            // Account switches while generation-1 fetch is in flight.
            generation = 2L
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertTrue("Stale fetch must not leak masks into emailsFlow", coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue("Stale fetch must not leak masks into uiState", uiState.value.emails.isEmpty())
            assertTrue("Stale fetch must not invoke onFreshFetch", freshFetches.isEmpty())
            assertNull(uiState.value.error)
        }
    }

    @Test
    fun `applyFetchedEmails discards stale fetch when account generation changes during background reconciliation`() = runTest {
        withScope { scope ->
            var holdBgDispatch = false
            val heldTasks = mutableListOf<Pair<CoroutineContext, Runnable>>()
            val delegate = StandardTestDispatcher(testScheduler)
            val bgDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (holdBgDispatch) {
                        heldTasks.add(context to block)
                    } else {
                        delegate.dispatch(context, block)
                    }
                }
            }
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1, lastMessageAt = t1)),
            )
            var generation = 1L
            val freshFetches = mutableListOf<Pair<List<String>, Long>>()
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = bgDispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
                onFreshFetch = { emails, gen -> freshFetches += emails.map { it.id } to gen },
            )

            holdBgDispatch = true
            coordinator.start()
            runCurrent()
            assertEquals("Expected reconciliation work to be suspended on defaultDispatcher", 1, heldTasks.size)

            // Account switches while background delta reconciliation/sorting is suspended.
            generation = 2L
            holdBgDispatch = false
            heldTasks.forEach { (ctx, block) -> delegate.dispatch(ctx, block) }
            heldTasks.clear()
            advanceUntilIdle()

            assertTrue("Stale fetch must not update emailsFlow after reconciliation", coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue("Stale fetch must not update uiState after reconciliation", uiState.value.emails.isEmpty())
            assertTrue("Stale fetch must not invoke onFreshFetch after reconciliation", freshFetches.isEmpty())
        }
    }

    @Test
    fun `stale fetch failure after account switch exits without error banner, cache fallback, or clearing lastFetchStartedAt`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                failure = IOException("network error"),
                cached = CachedMasks(masks = listOf(mask("alice-cached", createdAt = t1)), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            var generation = 1L
            var now = 1_000L
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { now },
                currentAccountGeneration = { generation },
            )

            coordinator.loadMaskedEmails()
            runCurrent()
            assertEquals(1, repo.getCalls)

            // Account switches before the failing fetch completes.
            generation = 2L
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertTrue("Stale failure must not fall back to old cached snapshot", coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue("Stale failure must not populate uiState emails", uiState.value.emails.isEmpty())
            assertNull("Stale failure must not set cachedAt", uiState.value.cachedAt)
            assertNull("Stale failure must not surface an error banner", uiState.value.error)

            // lastFetchStartedAt must NOT have been cleared by the stale failure: refreshIfStale within threshold skips.
            now += MaskedEmailListViewModel.STALE_AFTER_MS - 1L
            coordinator.refreshIfStale()
            advanceUntilIdle()
            assertEquals(1, repo.getCalls)
        }
    }

    @Test
    fun `StaleAccountException failure exits without error banner or cached fallback`() = runTest {
        withScope { scope ->
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                failure = StaleAccountException(),
                cached = CachedMasks(masks = listOf(mask("alice-cached", createdAt = t1)), cachedAt = cachedTime),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { 1L },
            )

            coordinator.loadMaskedEmails()
            advanceUntilIdle()

            assertTrue(coordinator.emailsFlow.value.emails.isEmpty())
            assertTrue(uiState.value.emails.isEmpty())
            assertNull(uiState.value.cachedAt)
            assertNull(uiState.value.error)
        }
    }

    @Test
    fun `paused onFreshFetch followed by account switch A to B does not publish A reconciled masks under B`() = runTest {
        withScope { scope ->
            val freshFetchEntered = CompletableDeferred<Unit>()
            val releaseFreshFetch = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1, lastMessageAt = t1)),
            )
            var generation = 1L
            var epochRefreshes = 0
            val uiState = MutableStateFlow(MaskedEmailListUiState(accountGeneration = 1L))
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                onRefreshMinuteEpoch = { epochRefreshes++ },
                currentAccountGeneration = { generation },
                onFreshFetch = { _, _ ->
                    freshFetchEntered.complete(Unit)
                    releaseFreshFetch.await()
                },
            )

            coordinator.start()
            runCurrent()
            freshFetchEntered.await()

            // Switch from Account A (generation 1) to Account B (generation 2) while onFreshFetch is suspended.
            generation = 2L
            releaseFreshFetch.complete(Unit)
            advanceUntilIdle()

            assertTrue("Account A's reconciled masks must not leak into emailsFlow under B", coordinator.emailsFlow.value.emails.isEmpty())
            assertEquals(2L, coordinator.emailsFlow.value.accountGeneration)
            assertTrue("Account A's reconciled masks must not leak into uiState under B", uiState.value.emails.isEmpty())
            assertFalse(uiState.value.isLoading)
            assertEquals(2L, uiState.value.accountGeneration)
            assertEquals(0, epochRefreshes)

            // Account B can now load its own masks cleanly.
            repo.emails = listOf(mask("bob-1", createdAt = t2, lastMessageAt = t2))
            coordinator.loadMaskedEmails()
            advanceUntilIdle()

            assertEquals(listOf("bob-1"), coordinator.emailsFlow.value.emails.map { it.id })
            assertEquals(2L, coordinator.emailsFlow.value.accountGeneration)
            assertEquals(listOf("bob-1"), uiState.value.emails.map { it.id })
            assertEquals(2L, uiState.value.accountGeneration)
            assertFalse(uiState.value.isLoading)
        }
    }

    @Test
    fun `account switch during awaitEmailsApplied on fresh fetch resets stale UI emissions`() = runTest {
        withScope { scope ->
            val awaitEntered = CompletableDeferred<Unit>()
            val releaseAwait = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1, lastMessageAt = t1)),
            )
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState(accountGeneration = 1L))
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                awaitEmailsApplied = {
                    awaitEntered.complete(Unit)
                    releaseAwait.await()
                },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            awaitEntered.await()

            // Switch from Account A (generation 1) to Account B (generation 2) while awaiting UI derivation.
            generation = 2L
            releaseAwait.complete(Unit)
            advanceUntilIdle()

            assertTrue("Stale emailsFlow must be reset after A->B switch during awaitEmailsApplied", coordinator.emailsFlow.value.emails.isEmpty())
            assertEquals(2L, coordinator.emailsFlow.value.accountGeneration)
            assertTrue("Stale uiState emails must be empty after A->B switch", uiState.value.emails.isEmpty())
            assertFalse(uiState.value.isLoading)
            assertNull(uiState.value.cachedAt)
            assertNull(uiState.value.error)
            assertEquals(2L, uiState.value.accountGeneration)
        }
    }

    @Test
    fun `account switch during awaitEmailsApplied on pre-seeded failure fallback does not publish A cachedAt or error under B`() = runTest {
        withScope { scope ->
            val fetchGate = CompletableDeferred<Unit>()
            val awaitEntered = CompletableDeferred<Unit>()
            val releaseAwait = CompletableDeferred<Unit>()
            val cachedTime = Instant.parse("2026-03-01T08:00:00Z")
            val repo = FakeMaskedEmailRepository(
                failure = IllegalStateException("server error"),
                cached = CachedMasks(masks = listOf(mask("alice-cached", createdAt = t1)), cachedAt = cachedTime),
            )
            repo.beforeGet = { fetchGate.await() }
            var generation = 1L
            val uiState = MutableStateFlow(MaskedEmailListUiState(accountGeneration = 1L))
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                awaitEmailsApplied = {
                    awaitEntered.complete(Unit)
                    releaseAwait.await()
                },
                currentAccountGeneration = { generation },
            )

            coordinator.start()
            runCurrent()
            assertEquals(listOf("alice-cached"), coordinator.emailsFlow.value.emails.map { it.id })

            // Fail Account A's fetch so it enters the pre-seeded failure fallback and pauses in awaitEmailsApplied.
            fetchGate.complete(Unit)
            runCurrent()
            awaitEntered.await()

            // Switch from Account A (generation 1) to Account B (generation 2) while suspended in awaitEmailsApplied.
            generation = 2L
            releaseAwait.complete(Unit)
            advanceUntilIdle()

            assertTrue("Account A's pre-seeded cache must be cleared after A->B switch", coordinator.emailsFlow.value.emails.isEmpty())
            assertEquals(2L, coordinator.emailsFlow.value.accountGeneration)
            assertTrue(uiState.value.emails.isEmpty())
            assertNull("Account A's cachedAt must not be published under B", uiState.value.cachedAt)
            assertNull("Account A's fallback error must not be published under B", uiState.value.error)
            assertFalse(uiState.value.isLoading)
            assertEquals(2L, uiState.value.accountGeneration)
        }
    }
}
