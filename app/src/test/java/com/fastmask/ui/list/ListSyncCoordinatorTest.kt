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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
}
