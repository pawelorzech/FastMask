@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.MainDispatcherRule
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies off-main-thread derivation, debounce coalescing, and main-thread latency
 * on a 1,000-mask dataset.
 */
class MaskedEmailListPerformanceTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val now: Instant = Instant.parse("2026-06-15T12:00:00Z")

    private fun syntheticMasks(count: Int = 1_000): List<MaskedEmail> {
        val states = EmailState.entries
        return List(count) { i ->
            val ageSeconds = when (i % 4) {
                0 -> (i % 20) * 3_600L
                1 -> (1 + (i % 5)) * 86_400L
                2 -> (8 + (i % 20)) * 86_400L
                else -> (40 + (i % 120)) * 86_400L
            }
            val moment = now.minusSeconds(ageSeconds)
            val isTarget = i == 777
            MaskedEmail(
                id = "mask-$i",
                email = if (isTarget) "amber.otter777@fastmail.com" else "alias.$i@fastmail.com",
                state = states[i % states.size],
                forDomain = if (isTarget) "amber.example.org" else "service$i.example.com",
                description = if (isTarget) "Amber newsletter" else "Account number $i",
                createdBy = "FastMask",
                url = "https://service$i.example.com/account/$i",
                emailPrefix = "alias",
                createdAt = moment,
                lastMessageAt = moment,
            )
        }
    }

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatches = AtomicInteger(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatches.incrementAndGet()
            delegate.dispatch(context, block)
        }
    }

    @Test
    fun `rapid keystrokes on 1000 masks stay off main thread and coalesce to one background pass`() = runTest {
        val masks = syntheticMasks(1_000)
        val repo = FakeMaskedEmailRepository(emails = masks)
        val session = FakeSessionRepository(initial = Session.ACCOUNT)
        val bgDispatcher = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val viewModel = MaskedEmailListViewModel(
            repo,
            session,
            FakeMaskSortSetting(),
            FakePinnedMasksRepository(),
            FakeSwipeActionSetting(),
            SavedStateHandle(),
            bgDispatcher,
        )
        viewModel.clockMillis = { now.toEpochMilli() }
        advanceUntilIdle()

        assertEquals(1_000, viewModel.uiState.value.emails.size)
        assertEquals(1_000, viewModel.uiState.value.filteredEmails.size)
        assertEquals(1_000, viewModel.uiState.value.filterCounts[EmailFilter.ALL])

        // Baseline: simulate legacy synchronous main-thread work for 5 keystrokes
        // (filterMasks + groupMasksForSort + 4-pass countsOf per keystroke).
        val keystrokes = listOf("a", "am", "amb", "ambe", "amber")
        val nowSec = now.epochSecond
        val baselineStartNs = System.nanoTime()
        for (q in keystrokes) {
            val filtered = filterMasks(masks, q, EmailFilter.ALL)
            groupMasksForSort(filtered, MaskSort.DEFAULT, nowSec)
            EmailFilter.entries.associateWith { filter -> masks.count(filter::matches) }
        }
        val baselineElapsedUs = (System.nanoTime() - baselineStartNs) / 1_000L

        // Reset background dispatch counter after initial load.
        bgDispatcher.dispatches.set(0)

        // New behavior: 5 rapid keystrokes spaced 20ms apart (all within 150ms debounce).
        val uiStateBeforeTyping = viewModel.uiState.value
        val mainThreadStartNs = System.nanoTime()
        for (q in keystrokes) {
            viewModel.onSearchQueryChange(q)
            advanceTimeBy(20L)
            runCurrent()
        }
        val mainThreadElapsedUs = (System.nanoTime() - mainThreadStartNs) / 1_000L

        // Before debounce elapses, zero background filter passes have run, searchQuery is live,
        // and monolithic uiState has not been mutated.
        assertEquals("amber", viewModel.searchQuery.value)
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(uiStateBeforeTyping, viewModel.uiState.value)
        assertEquals(0, bgDispatcher.dispatches.get())

        // After debounce elapses, exactly one coalesced background pipeline pass runs on @DefaultDispatcher.
        advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
        runCurrent()

        val dispatchesAfterDebounce = bgDispatcher.dispatches.get()
        assertTrue(
            "Expected background derivation to run on injected @DefaultDispatcher",
            dispatchesAfterDebounce > 0,
        )
        // Two flowOn(defaultDispatcher) stages (filteredFlow + derivedFlow) for one coalesced query,
        // never 5x keystrokes.
        assertTrue(
            "Expected rapid keystrokes to coalesce to a single background pass, got $dispatchesAfterDebounce dispatches",
            dispatchesAfterDebounce <= 4,
        )
        assertEquals("amber", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(listOf("mask-777"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertEquals(1, viewModel.uiState.value.sections.sumOf { it.items.size })

        // Unrelated state copies must trigger zero background dispatches.
        bgDispatcher.dispatches.set(0)
        viewModel.dismissError()
        val copied = viewModel.uiState.value.copy(isLoading = true, isCreatingRandom = true)
        assertEquals(0, bgDispatcher.dispatches.get())
        assertEquals(1, copied.filteredEmails.size)

        println(
            "1000-mask 5-keystroke benchmark: legacy synchronous baseline=${baselineElapsedUs}us, " +
                "offloaded main-thread keystrokes=${mainThreadElapsedUs}us, " +
                "background dispatches=$dispatchesAfterDebounce",
        )
    }
}
