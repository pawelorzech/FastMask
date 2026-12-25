@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import com.fastmask.R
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
            repo.emitChange(MaskedEmailChange.FullRefresh)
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
            val destroyedCallbacks = mutableListOf<Pair<String, Long?>>()
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
                currentAccountGeneration = { generation },
                onDestroyed = { id, gen -> destroyedCallbacks += id to gen },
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
}
