@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import com.fastmask.R
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
import java.time.Instant

class ListSelectionBulkCoordinatorTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private suspend fun withScope(block: suspend (CoroutineScope) -> Unit) {
        val scope = CoroutineScope(mainDispatcherRule.dispatcher + SupervisorJob())
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `selection transitions enter toggle selectAll and exit cleanly`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(m1, m2)))
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = FakeMaskedEmailRepository(),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = {},
            )

            coordinator.enterSelectionMode("m1")
            assertTrue(uiState.value.isSelectionMode)
            assertEquals(setOf("m1"), uiState.value.selectedIds)

            coordinator.toggleSelection("m2")
            assertEquals(setOf("m1", "m2"), uiState.value.selectedIds)

            coordinator.toggleSelectAllVisible()
            assertEquals(emptySet<String>(), uiState.value.selectedIds)

            coordinator.toggleSelectAllVisible()
            assertEquals(setOf("m1", "m2"), uiState.value.selectedIds)

            coordinator.exitSelectionMode()
            assertFalse(uiState.value.isSelectionMode)
            assertTrue(uiState.value.selectedIds.isEmpty())
        }
    }

    @Test
    fun `bulkEnableSelected targets only inactive masks and exits selection on success`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkEnableSelected()
            advanceUntilIdle()

            assertEquals(mapOf("m2" to UpdateMaskedEmailParams(state = EmailState.ENABLED)), repo.lastBatchUpdates)
            assertFalse(uiState.value.isSelectionMode)
            assertTrue(uiState.value.selectedIds.isEmpty())
            assertFalse(uiState.value.isBulkUpdating)
        }
    }

    @Test
    fun `partial bulk failure retains failed ids and reports partial error`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkDisableSelected()
            advanceUntilIdle()

            assertTrue(uiState.value.isSelectionMode)
            assertEquals(setOf("m2"), uiState.value.selectedIds)
            assertEquals(R.string.list_bulk_partial_error, uiState.value.error?.message)
            assertEquals(listOf(1), uiState.value.error?.formatArgs)
        }
    }

    @Test
    fun `exiting selection mid-flight prevents stale bulk result from modifying new session`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
            repo.beforeBatchUpdate = { gate.await() }
            repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(m1, m2, m3)))
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.enterSelectionMode("m1")
            coordinator.toggleSelection("m2")
            coordinator.bulkDisableSelected()
            runCurrent()
            assertTrue(uiState.value.isBulkUpdating)

            // Exit and start a fresh selection session while the old batch is still running.
            coordinator.exitSelectionMode()
            coordinator.enterSelectionMode("m3")

            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(uiState.value.isSelectionMode)
            assertEquals(setOf("m3"), uiState.value.selectedIds)
            assertEquals(R.string.list_bulk_partial_error, uiState.value.error?.message)
        }
    }

    @Test
    fun `bulkArchiveSelected emits MasksBulkArchived with succeeded previous states`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertEquals(1, events.size)
            val event = events.single() as MaskedEmailListEvent.MasksBulkArchived
            assertEquals(mapOf("m1" to EmailState.ENABLED), event.previousStates)
        }
    }

    @Test
    fun `offline guard blocks bulk mutations and restoreMasks with network error`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1),
                    cachedAt = Instant.parse("2026-06-15T10:00:00Z"),
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkEnableSelected()
            assertEquals(0, repo.batchUpdateCalls)
            assertEquals(R.string.error_network, uiState.value.error?.message)

            uiState.update { it.copy(error = null) }
            coordinator.restoreMasks(mapOf("m1" to EmailState.ENABLED))
            assertEquals(0, repo.batchUpdateCalls)
            assertNotNull(uiState.value.error)
            assertEquals(R.string.error_network, uiState.value.error?.message)
        }
    }

    @Test
    fun `partial bulk failure with no visible failed ids exits selection mode and preserves error`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            // Simulate m2 leaving filteredEmails before the batch response lands.
            repo.beforeBatchUpdate = {
                uiState.update { it.copy(filteredEmails = listOf(m1)) }
            }
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkDisableSelected()
            advanceUntilIdle()

            assertFalse(uiState.value.isSelectionMode)
            assertTrue(uiState.value.selectedIds.isEmpty())
            assertEquals(R.string.list_bulk_partial_error, uiState.value.error?.message)
            assertEquals(listOf(1), uiState.value.error?.formatArgs)
        }
    }

    @Test
    fun `bulkPinSelected and bulkUnpinSelected work offline exclude deleted commit in one batch and support undo`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val deleted = mask("d1", state = EmailState.DELETED)
            val pinnedRepo = FakePinnedMasksRepository()
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2, deleted),
                    cachedAt = Instant.parse("2026-06-15T10:00:00Z"),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2", "d1"),
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = FakeMaskedEmailRepository(),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            assertTrue(uiState.value.canBulkPin)
            assertFalse(uiState.value.canBulkUnpin)

            coordinator.bulkPinSelected()
            advanceUntilIdle()

            assertEquals(1, pinnedRepo.batchSetPinnedCalls)
            assertEquals(setOf("m1", "m2"), pinnedRepo.state.value)
            assertFalse(uiState.value.isSelectionMode)
            assertTrue(uiState.value.selectedIds.isEmpty())
            assertEquals(
                MaskedEmailListEvent.MasksBulkPinUpdated(ids = setOf("m1", "m2"), pinned = true),
                events.single(),
            )

            // Undo pinning while offline restores unpinned state in a single batch call.
            coordinator.restorePinned(setOf("m1", "m2"), pinned = false)
            advanceUntilIdle()
            assertEquals(2, pinnedRepo.batchSetPinnedCalls)
            assertEquals(emptySet<String>(), pinnedRepo.state.value)

            // Unpin selected when m1 is pinned and deleted is ignored.
            pinnedRepo.state.value = setOf("m1", "d1")
            uiState.update {
                it.copy(
                    pinnedIds = setOf("m1", "d1"),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "d1"),
                )
            }
            assertFalse(uiState.value.canBulkPin)
            assertTrue(uiState.value.canBulkUnpin)

            coordinator.bulkUnpinSelected()
            advanceUntilIdle()
            assertEquals(3, pinnedRepo.batchSetPinnedCalls)
            assertEquals(setOf("d1"), pinnedRepo.state.value)
            assertEquals(
                MaskedEmailListEvent.MasksBulkPinUpdated(ids = setOf("m1"), pinned = false),
                events.last(),
            )
        }
    }

    @Test
    fun `in-flight bulkPinSelected sets isBulkUpdating and blocks overlapping archive and enable`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val pinnedRepo = FakePinnedMasksRepository().apply {
                beforeBatchSetPinned = { gate.await() }
            }
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkPinSelected()
            assertTrue(uiState.value.isBulkUpdating)
            runCurrent()
            assertTrue(uiState.value.isBulkUpdating)

            coordinator.bulkArchiveSelected()
            coordinator.bulkEnableSelected()
            coordinator.bulkPinSelected()
            runCurrent()

            assertEquals(0, repo.batchArchiveCalls)
            assertEquals(0, repo.batchUpdateCalls)
            assertEquals(1, pinnedRepo.batchSetPinnedCalls)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(uiState.value.isBulkUpdating)
            assertFalse(uiState.value.isSelectionMode)
            assertEquals(setOf("m1", "m2"), pinnedRepo.state.value)
            assertEquals(0, repo.batchArchiveCalls)
            assertEquals(0, repo.batchUpdateCalls)
        }
    }

    @Test
    fun `in-flight bulkArchiveSelected blocks bulkPinSelected so partial archive failure restores failed selection`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2)).apply {
                beforeBatchUpdate = { gate.await() }
                batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
            }
            val pinnedRepo = FakePinnedMasksRepository()
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            runCurrent()
            assertTrue(uiState.value.isBulkUpdating)

            coordinator.bulkPinSelected()
            runCurrent()
            assertEquals(0, pinnedRepo.batchSetPinnedCalls)

            gate.complete(Unit)
            advanceUntilIdle()

            assertFalse(uiState.value.isBulkUpdating)
            assertTrue(uiState.value.isSelectionMode)
            assertEquals(setOf("m2"), uiState.value.selectedIds)
            assertEquals(R.string.list_bulk_partial_error, uiState.value.error?.message)
        }
    }

    @Test
    fun `cancelling bulkPinSelected mid-flight clears isBulkUpdating without exiting selection or reporting error`() = runTest {
        val pinScope = CoroutineScope(mainDispatcherRule.dispatcher + SupervisorJob())
        try {
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val pinnedRepo = FakePinnedMasksRepository().apply {
                beforeBatchSetPinned = { gate.await() }
            }
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1),
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = pinScope,
                maskedEmailRepository = FakeMaskedEmailRepository(emails = listOf(m1)),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkPinSelected()
            runCurrent()
            assertTrue(uiState.value.isBulkUpdating)

            pinScope.cancel()
            advanceUntilIdle()

            assertFalse(uiState.value.isBulkUpdating)
            assertTrue(uiState.value.isSelectionMode)
            assertEquals(setOf("m1"), uiState.value.selectedIds)
            assertEquals(null, uiState.value.error)
            assertTrue(events.isEmpty())
        } finally {
            pinScope.cancel()
        }
    }

    @Test
    fun `bulkDisableMasks and bulkArchiveMasks operate on explicit ids with undo events and offline guard`() = runTest {
        withScope { scope ->
            val p1 = mask("p1", state = EmailState.PENDING)
            val e1 = mask("e1", state = EmailState.ENABLED)
            val d1 = mask("d1", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(p1, e1, d1))
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(p1, e1, d1)))
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            // Disable skips already-disabled d1 and emits previous states for p1 and e1.
            coordinator.bulkDisableMasks(setOf("p1", "e1", "d1"))
            advanceUntilIdle()

            assertEquals(
                mapOf(
                    "p1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                    "e1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                ),
                repo.lastBatchUpdates,
            )
            val disableEvent = events.last() as MaskedEmailListEvent.MasksBulkStateUpdated
            assertEquals(EmailState.DISABLED, disableEvent.targetState)
            assertEquals(mapOf("p1" to EmailState.PENDING, "e1" to EmailState.ENABLED), disableEvent.previousStates)
            assertFalse(uiState.value.isSelectionMode)

            // Archive works on explicit ids and emits MasksBulkArchived.
            coordinator.bulkArchiveMasks(setOf("p1", "d1"))
            advanceUntilIdle()
            val archiveEvent = events.last() as MaskedEmailListEvent.MasksBulkArchived
            assertEquals(mapOf("p1" to EmailState.PENDING, "d1" to EmailState.DISABLED), archiveEvent.previousStates)

            // Offline guard blocks explicit-id mutations too.
            val prevCalls = repo.batchUpdateCalls
            uiState.update { it.copy(cachedAt = Instant.parse("2026-06-15T10:00:00Z")) }
            coordinator.bulkDisableMasks(setOf("e1"))
            assertEquals(prevCalls, repo.batchUpdateCalls)
            assertEquals(R.string.error_network, uiState.value.error?.message)
        }
    }

    @Test
    fun `bulkArchiveSelected unwatches all succeeded ids in one batch and keeps failed ids watched`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3)).apply {
                batchResult = Result.success(
                    BatchMutationResult(
                        succeededIds = setOf("m1", "m2"),
                        failedIds = setOf("m3"),
                    ),
                )
            }
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 100L, "m2" to 200L, "m3" to 300L),
                currentGeneration = 5L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2, m3),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2", "m3"),
                    accountGeneration = 5L,
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { 5L },
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertEquals(1, watchedRepo.unwatchAllCalls)
            assertEquals(0, watchedRepo.setCalls)
            assertEquals(setOf("m1", "m2"), watchedRepo.lastUnwatchedIds)
            assertEquals(mapOf("m3" to 300L), watchedRepo.currentWatermarks())
        }
    }

    @Test
    fun `bulkArchiveMasks unwatches succeeded masks for Hygiene Audit bulk archive`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 10L, "m2" to 20L, "m3" to 30L),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(m1, m2, m3)))
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveMasks(setOf("m1", "m2"))
            advanceUntilIdle()

            assertEquals(mapOf("m3" to 30L), watchedRepo.currentWatermarks())
            assertEquals(1, watchedRepo.unwatchAllCalls)
            assertEquals(0, watchedRepo.setCalls)
            assertEquals(setOf("m1", "m2"), watchedRepo.lastUnwatchedIds)
        }
    }

    @Test
    fun `bulkArchiveSelected keeps masks handed off to queued restore watched`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2)).apply {
                beforeBatchUpdate = { gate.await() }
            }
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 10L, "m2" to 20L),
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                ),
            )
            val handedOff = mutableListOf<Pair<String, EmailState>>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                onHandoffRestore = { id, restore, _ ->
                    handedOff += id to restore.targetState
                    true
                },
            )

            coordinator.bulkArchiveSelected()
            runCurrent()
            coordinator.restoreMasks(mapOf("m1" to EmailState.ENABLED))

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(listOf("m1" to EmailState.ENABLED), handedOff)
            assertEquals(mapOf("m1" to 10L), watchedRepo.currentWatermarks())
        }
    }

    @Test
    fun `bulkArchiveSelected unwatches archived masks when handed-off restore fails or throws while preserving non-archived masks`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3)).apply {
                beforeBatchUpdate = { gate.await() }
                batchResult = Result.success(
                    BatchMutationResult(
                        succeededIds = setOf("m1", "m2"),
                        failedIds = setOf("m3"),
                    ),
                )
            }
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 10L, "m2" to 20L, "m3" to 30L),
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2, m3),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2", "m3"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                onHandoffRestore = { id, _, _ ->
                    when (id) {
                        "m1" -> false
                        "m2" -> throw IllegalStateException("restore exploded")
                        else -> false
                    }
                },
            )

            coordinator.bulkArchiveSelected()
            runCurrent()
            coordinator.restoreMasks(
                mapOf(
                    "m1" to EmailState.ENABLED,
                    "m2" to EmailState.ENABLED,
                    "m3" to EmailState.ENABLED,
                ),
            )

            gate.complete(Unit)
            advanceUntilIdle()

            // m1 (failed restore) and m2 (throwing restore) were archived so must be unwatched;
            // m3 failed to archive so must remain watched even though its restore failed.
            assertEquals(mapOf("m3" to 30L), watchedRepo.currentWatermarks())
        }
    }

    @Test
    fun `bulkArchiveSelected with failed handed-off restore and stale generation preserves new account masks`() = runTest {
        withScope { scope ->
            val archiveGate = CompletableDeferred<Unit>()
            val restoreGate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1)).apply {
                beforeBatchUpdate = { archiveGate.await() }
            }
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 10L),
                currentOwner = "owner-a",
                currentGeneration = 1L,
            )
            var generation = 1L
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1),
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                    accountGeneration = generation,
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                currentAccountGeneration = { generation },
                onHandoffRestore = { _, _, _ ->
                    restoreGate.await()
                    false
                },
            )

            coordinator.bulkArchiveSelected()
            runCurrent()
            coordinator.restoreMasks(mapOf("m1" to EmailState.ENABLED))

            archiveGate.complete(Unit)
            runCurrent()

            // Account switches while the handed-off restore is in flight.
            generation = 2L
            watchedRepo.switchAccount(
                newOwner = "owner-b",
                newGeneration = 2L,
                initialWatermarks = mapOf("m1" to 99L),
            )

            restoreGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(mapOf("m1" to 99L), watchedRepo.currentWatermarks())
            assertEquals(0, watchedRepo.unwatchAllCalls)
            assertEquals(0, watchedRepo.setCalls)
        }
    }

    @Test
    fun `bulkArchiveSelected swallows unwatchAll failure without failing bulk archive`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
            var attemptedIds: Set<String>? = null
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 10L, "m2" to 20L, "m3" to 30L),
            ).apply {
                beforeUnwatchAll = { ids ->
                    attemptedIds = ids
                    throw IllegalStateException("WorkManager/DataStore failure")
                }
            }
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2, m3),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2", "m3"),
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertEquals(setOf("m1", "m2", "m3"), attemptedIds)
            assertEquals(mapOf("m1" to 10L, "m2" to 20L, "m3" to 30L), watchedRepo.currentWatermarks())
            assertEquals(0, watchedRepo.setCalls)
            assertFalse(uiState.value.isSelectionMode)
            assertNull(uiState.value.error)
        }
    }

    @Test
    fun `bulkArchiveSelected does not unwatch new account masks when account switches in flight`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1)).apply {
                beforeBatchUpdate = { gate.await() }
            }
            var generation = 1L
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 100L),
                currentOwner = "owner-a",
                currentGeneration = 1L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1),
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                    accountGeneration = generation,
                ),
            )
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                currentAccountGeneration = { generation },
            )

            coordinator.bulkArchiveSelected()
            runCurrent()

            // Switch accounts while bulk archive is in flight.
            generation = 2L
            watchedRepo.switchAccount(
                newOwner = "owner-b",
                newGeneration = 2L,
                initialWatermarks = mapOf("m1" to 999L),
            )

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(0, watchedRepo.unwatchAllCalls)
            assertEquals(0, watchedRepo.setCalls)
            assertEquals(mapOf("m1" to 999L), watchedRepo.currentWatermarks())
        }
    }

    @Test
    fun `bulkArchiveSelected then undo restores prior EmailState and exact watch watermarks`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val m3 = mask("m3", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 1_100L, "m2" to -1L),
                currentOwner = "owner-a",
                currentGeneration = 7L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2, m3),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2", "m3"),
                    accountGeneration = 7L,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { 7L },
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()

            assertTrue(watchedRepo.currentWatermarks().isEmpty())
            val archivedEvent = events.single() as MaskedEmailListEvent.MasksBulkArchived
            assertEquals(mapOf("m1" to 1_100L, "m2" to -1L), archivedEvent.removedWatches?.watermarks)
            assertEquals("owner-a", archivedEvent.removedWatches?.owner)
            assertEquals(7L, archivedEvent.removedWatches?.generation)

            coordinator.restoreMasks(archivedEvent.previousStates, archivedEvent.removedWatches)
            advanceUntilIdle()

            assertEquals(1, watchedRepo.restoreWatchedCalls)
            assertEquals(mapOf("m1" to 1_100L, "m2" to -1L), watchedRepo.currentWatermarks())
            assertEquals(
                mapOf(
                    "m1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                    "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                    "m3" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                ),
                repo.lastBatchUpdates,
            )
        }
    }

    @Test
    fun `bulkArchiveSelected then undo partial failure restores watches only for succeeded ids`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 100L, "m2" to 200L),
                currentOwner = "owner-a",
                currentGeneration = 3L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                    accountGeneration = 3L,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { 3L },
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()
            assertTrue(watchedRepo.currentWatermarks().isEmpty())

            val archivedEvent = events.single() as MaskedEmailListEvent.MasksBulkArchived
            // Partial undo failure: m1 succeeds, m2 stays archived.
            repo.batchResult = Result.success(
                BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
            )

            coordinator.restoreMasks(archivedEvent.previousStates, archivedEvent.removedWatches)
            advanceUntilIdle()

            assertEquals(1, watchedRepo.restoreWatchedCalls)
            assertEquals(mapOf("m1" to 100L), watchedRepo.currentWatermarks())
            assertEquals(R.string.list_bulk_partial_error, uiState.value.error?.message)
        }
    }

    @Test
    fun `bulkArchiveSelected then undo total failure does not restore watches`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 100L, "m2" to 200L),
                currentOwner = "owner-a",
                currentGeneration = 3L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                    accountGeneration = 3L,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { 3L },
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()
            val archivedEvent = events.single() as MaskedEmailListEvent.MasksBulkArchived

            repo.batchResult = Result.failure(IllegalStateException("network down"))
            coordinator.restoreMasks(archivedEvent.previousStates, archivedEvent.removedWatches)
            advanceUntilIdle()

            assertEquals(0, watchedRepo.restoreWatchedCalls)
            assertTrue(watchedRepo.currentWatermarks().isEmpty())
        }
    }

    @Test
    fun `bulkArchiveSelected then undo after account switch rejects stale watch restoration`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1))
            var currentGen = 1L
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 100L),
                currentOwner = "owner-a",
                currentGeneration = 1L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1),
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                    accountGeneration = currentGen,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { currentGen },
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()
            val archivedEvent = events.single() as MaskedEmailListEvent.MasksBulkArchived

            // Switch to account B before Undo runs.
            currentGen = 2L
            watchedRepo.switchAccount("owner-b", newGeneration = 2L, initialWatermarks = mapOf("b1" to 900L))

            coordinator.restoreMasks(archivedEvent.previousStates, archivedEvent.removedWatches)
            advanceUntilIdle()

            assertEquals(0, watchedRepo.restoreWatchedCalls)
            assertEquals(mapOf("b1" to 900L), watchedRepo.currentWatermarks())
        }
    }

    @Test
    fun `delayed bulk mutation hands off queued bulk undo with per-ID WatchUndoSnapshot`() = runTest {
        withScope { scope ->
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2)).apply {
                beforeBatchUpdate = { gate.await() }
            }
            val watchedRepo = FakeWatchedMasksRepository(
                initial = emptyMap(),
                currentOwner = "owner-a",
                currentGeneration = 4L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    accountGeneration = 4L,
                ),
            )
            val handedOff = mutableMapOf<String, QueuedRestore>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { _, _ -> },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                currentAccountGeneration = { 4L },
                onHandoffRestore = { id, restore, _ ->
                    handedOff[id] = restore
                    true
                },
            )

            // Delayed first bulk mutation holds PendingMutationLock for m1.
            coordinator.bulkDisableMasks(setOf("m1"))
            runCurrent()

            // Bulk undo arrives while m1 is locked: m1 is queued, m2 runs immediately.
            val removedWatches = com.fastmask.domain.repository.WatchUndoSnapshot(
                owner = "owner-a",
                generation = 4L,
                watermarks = mapOf("m1" to 111L, "m2" to 222L),
            )
            repo.beforeBatchUpdate = null
            coordinator.restoreMasks(
                previousStates = mapOf("m1" to EmailState.ENABLED, "m2" to EmailState.DISABLED),
                removedWatches = removedWatches,
            )
            runCurrent()

            // m2 acquired immediately and restored its own watch watermark.
            assertEquals(mapOf("m2" to 222L), watchedRepo.currentWatermarks())

            // Release delayed first mutation -> m1 is handed off atomically with its per-ID WatchUndoSnapshot.
            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                mapOf(
                    "m1" to QueuedRestore(
                        targetState = EmailState.ENABLED,
                        removedWatch = com.fastmask.domain.repository.WatchUndoSnapshot(
                            owner = "owner-a",
                            generation = 4L,
                            watermarks = mapOf("m1" to 111L),
                        ),
                    ),
                ),
                handedOff,
            )
        }
    }

    @Test
    fun `delayed bulk watch restore holds lock and followed by rearchive or explicit unwatch ends archived and unwatched`() = runTest {
        withScope { scope ->
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.DISABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
            val watchedRepo = FakeWatchedMasksRepository(
                initial = mapOf("m1" to 1_100L, "m2" to 2_200L),
                currentOwner = "owner-a",
                currentGeneration = 7L,
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(m1, m2),
                    isSelectionMode = true,
                    selectedIds = setOf("m1", "m2"),
                    accountGeneration = 7L,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = watchedRepo,
                currentAccountGeneration = { 7L },
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkArchiveSelected()
            advanceUntilIdle()
            assertTrue(watchedRepo.currentWatermarks().isEmpty())
            val archivedEvent = events.single() as MaskedEmailListEvent.MasksBulkArchived

            // Start bulk undo with a delayed watch restoration.
            val restoreGate = CompletableDeferred<Unit>()
            watchedRepo.beforeRestoreWatched = { restoreGate.await() }
            coordinator.restoreMasks(archivedEvent.previousStates, archivedEvent.removedWatches)
            runCurrent()

            // Lock must remain held through restoreWatched so bulk rearchive cannot overlap.
            assertEquals(setOf("m1", "m2"), uiState.value.pendingMutationIds)
            assertEquals(1, repo.batchArchiveCalls)
            coordinator.bulkArchiveMasks(setOf("m1", "m2"))
            runCurrent()
            assertEquals(1, repo.batchArchiveCalls)
            assertEquals(setOf("m1", "m2"), uiState.value.pendingMutationIds)

            // Simulate out-of-band rearchive + explicit unwatch on m1 while restoreWatched is suspended.
            repo.archiveMaskedEmail("m1")
            watchedRepo.setWatched("m1", watched = false, expectedGeneration = 7L)
            runCurrent()

            // Release delayed watch restore: m1 stays archived + unwatched, m2 restores its watch, lock releases.
            watchedRepo.beforeRestoreWatched = null
            restoreGate.complete(Unit)
            advanceUntilIdle()

            assertTrue(uiState.value.pendingMutationIds.isEmpty())
            assertEquals(EmailState.DELETED, repo.getMaskedEmail("m1").getOrThrow()?.state)
            assertEquals(mapOf("m2" to 2_200L), watchedRepo.currentWatermarks())

            // Subsequent bulk rearchive on m2 succeeds and leaves both m1 and m2 archived + unwatched.
            coordinator.bulkArchiveMasks(setOf("m2"))
            advanceUntilIdle()
            assertEquals(2, repo.batchArchiveCalls)
            assertEquals(listOf("m2"), repo.lastBatchArchiveIds)
            assertEquals(EmailState.DELETED, repo.getMaskedEmail("m1").getOrThrow()?.state)
            assertTrue(watchedRepo.currentWatermarks().isEmpty())
        }
    }

    @Test
    fun `bulkDestroyMasks destroys eligible masks unwatches unpins and ignores masks with mail or offline`() = runTest {
        withScope { scope ->
            val p1 = mask("p1", state = EmailState.PENDING, lastMessageAt = null)
            val p2 = mask("p2", state = EmailState.ENABLED, lastMessageAt = Instant.parse("2026-06-01T00:00:00Z"))
            val repo = FakeMaskedEmailRepository(emails = listOf(p1, p2))
            val pinnedRepo = FakePinnedMasksRepository(initial = setOf("p1", "p2"))
            val watchedRepo = FakeWatchedMasksRepository(initial = mapOf("p1" to 10L, "p2" to 20L))
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(p1, p2)))
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkDestroyMasks(setOf("p1", "p2"))
            advanceUntilIdle()

            assertEquals(1, repo.batchDestroyCalls)
            assertEquals(listOf("p1"), repo.lastBatchDestroyIds)
            assertEquals(setOf("p2"), pinnedRepo.state.value)
            assertEquals(mapOf("p2" to 20L), watchedRepo.currentWatermarks())
            assertEquals(
                listOf(MaskedEmailListEvent.MasksBulkDestroyed(ids = setOf("p1"), failedCount = 0)),
                events,
            )

            // Offline guard blocks bulkDestroyMasks.
            uiState.update { it.copy(cachedAt = Instant.parse("2026-06-15T10:00:00Z")) }
            coordinator.bulkDestroyMasks(setOf("p1"))
            assertEquals(1, repo.batchDestroyCalls)
            assertEquals(R.string.error_network, uiState.value.error?.message)
        }
    }

    @Test
    fun `bulkDestroyMasks reports partial failure count and releases pending lock`() = runTest {
        withScope { scope ->
            val p1 = mask("p1", state = EmailState.PENDING, lastMessageAt = null)
            val p2 = mask("p2", state = EmailState.PENDING, lastMessageAt = null)
            val repo = FakeMaskedEmailRepository(emails = listOf(p1, p2)).apply {
                batchDestroyResult = Result.success(
                    BatchMutationResult(succeededIds = setOf("p1"), failedIds = setOf("p2")),
                )
            }
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(p1, p2)))
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkDestroyMasks(setOf("p1", "p2"))
            advanceUntilIdle()

            assertTrue(uiState.value.pendingMutationIds.isEmpty())
            assertFalse(uiState.value.isBulkUpdating)
            assertEquals(
                listOf(MaskedEmailListEvent.MasksBulkDestroyed(ids = setOf("p1"), failedCount = 1)),
                events,
            )
            assertEquals(R.string.list_bulk_destroy_partial_error, uiState.value.error?.message)
            assertEquals(listOf(1), uiState.value.error?.formatArgs)
        }
    }

    @Test
    fun `bulkDestroyMasks does not unpin unwatch or emit events after account switches mid-flight`() = runTest {
        withScope { scope ->
            val p1 = mask("p1", state = EmailState.PENDING, lastMessageAt = null)
            val gate = CompletableDeferred<Unit>()
            val baseRepo = FakeMaskedEmailRepository(emails = listOf(p1))
            val gatedRepo = object : MaskedEmailRepository by baseRepo {
                override suspend fun destroyMaskedEmails(
                    ids: Collection<String>,
                    expectedGeneration: Long?,
                ): Result<BatchMutationResult> {
                    gate.await()
                    return Result.success(BatchMutationResult(succeededIds = ids.toSet(), failedIds = emptySet()))
                }
            }
            var generation = 1L
            val pinnedRepo = FakePinnedMasksRepository(initial = setOf("p1"))
            val watchedRepo = FakeWatchedMasksRepository(initial = mapOf("p1" to 10L))
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    emails = listOf(p1),
                    accountGeneration = generation,
                ),
            )
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = gatedRepo,
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = watchedRepo,
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
                currentAccountGeneration = { generation },
            )

            coordinator.bulkDestroyMasks(setOf("p1"))
            runCurrent()

            // Account switches from A (gen 1) to B (gen 2) with colliding ID "p1" pinned & watched.
            generation = 2L
            watchedRepo.switchAccount(
                newOwner = "owner-b",
                newGeneration = 2L,
                initialWatermarks = mapOf("p1" to 99L),
            )

            gate.complete(Unit)
            advanceUntilIdle()

            // Account B's colliding pin and watch stay intact and no A event is emitted.
            assertEquals(setOf("p1"), pinnedRepo.state.value)
            assertEquals(mapOf("p1" to 99L), watchedRepo.currentWatermarks())
            assertTrue(events.isEmpty())
            assertEquals(null, uiState.value.error)
        }
    }

    @Test
    fun `bulkDestroyMasks shows network error rather than asserting all failed when unknownIds is non-empty`() = runTest {
        withScope { scope ->
            val p1 = mask("p1", state = EmailState.PENDING, lastMessageAt = null)
            val p2 = mask("p2", state = EmailState.PENDING, lastMessageAt = null)
            val repo = FakeMaskedEmailRepository(emails = listOf(p1, p2)).apply {
                batchDestroyResult = Result.success(
                    BatchMutationResult(
                        succeededIds = setOf("p1"),
                        failedIds = emptySet(),
                        unknownIds = setOf("p2"),
                    ),
                )
            }
            val uiState = MutableStateFlow(MaskedEmailListUiState(emails = listOf(p1, p2)))
            val events = mutableListOf<MaskedEmailListEvent>()
            val coordinator = ListSelectionBulkCoordinator(
                scope = scope,
                maskedEmailRepository = repo,
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = FakeWatchedMasksRepository(),
                uiState = uiState,
                emitEvent = { event, _ -> events.add(event) },
                clearMutationError = { uiState.update { it.copy(error = null) } },
            )

            coordinator.bulkDestroyMasks(setOf("p1", "p2"))
            advanceUntilIdle()

            assertEquals(
                listOf(MaskedEmailListEvent.MasksBulkDestroyed(ids = setOf("p1"), failedCount = 0)),
                events,
            )
            assertEquals(R.string.error_network, uiState.value.error?.message)
        }
    }
}
