@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SortDirection
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

class ListDerivationPipelineTest {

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
    fun `restores clamped query and valid filter from SavedStateHandle`() {
        val longQuery = "a".repeat(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH + 20)
        val handle = SavedStateHandle(
            mapOf(
                "search_query" to longQuery,
                "selected_filter" to EmailFilter.DISABLED.name,
            ),
        )

        val initial = ListDerivationPipeline.initialUiState(handle)
        assertEquals(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH, initial.searchQuery.length)
        assertEquals(EmailFilter.DISABLED, initial.selectedFilter)

        val invalidHandle = SavedStateHandle(mapOf("selected_filter" to "UNKNOWN_FILTER"))
        assertEquals(EmailFilter.ALL, ListDerivationPipeline.initialUiState(invalidHandle).selectedFilter)
    }

    @Test
    fun `debounces non-blank query and applies blank query immediately while persisting state`() = runTest {
        withScope { scope ->
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(
                listOf(
                    mask("m1", description = "GitHub"),
                    mask("m2", description = "Bank"),
                ),
            )
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(handle))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = handle,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { Instant.parse("2026-06-15T12:00:00Z").toEpochMilli() },
            )

            pipeline.start()
            advanceUntilIdle()
            assertEquals(2, uiState.value.filteredEmails.size)

            pipeline.onSearchQueryChange("github")
            runCurrent()
            assertEquals("github", uiState.value.searchQuery)
            assertEquals("github", handle.get<String>("search_query"))
            assertEquals("", uiState.value.appliedSearchQuery)

            advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
            runCurrent()
            assertEquals("github", uiState.value.appliedSearchQuery)
            assertEquals(listOf("m1"), uiState.value.filteredEmails.map { it.id })

            // Clearing to blank applies immediately without waiting for debounce.
            pipeline.onSearchQueryChange("")
            runCurrent()
            assertEquals("", uiState.value.appliedSearchQuery)
            assertEquals(2, uiState.value.filteredEmails.size)
        }
    }

    @Test
    fun `computes filter counts activeCount and prunes vanished selectedIds`() = runTest {
        withScope { scope ->
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(
                listOf(
                    mask("e1", state = EmailState.ENABLED, description = "bank"),
                    mask("p1", state = EmailState.PENDING, description = "shop"),
                    mask("d1", state = EmailState.DISABLED, description = "bank"),
                    mask("a1", state = EmailState.DELETED, description = "old"),
                ),
            )
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(handle).copy(
                    isSelectionMode = true,
                    selectedIds = setOf("e1", "ghost"),
                ),
            )
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = handle,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { Instant.parse("2026-06-15T12:00:00Z").toEpochMilli() },
            )

            pipeline.start()
            advanceUntilIdle()

            assertEquals(2, uiState.value.activeCount)
            assertEquals(setOf("e1"), uiState.value.selectedIds)

            pipeline.onFilterChange(EmailFilter.ENABLED)
            advanceUntilIdle()
            assertEquals(EmailFilter.ENABLED.name, handle.get<String>("selected_filter"))
            assertEquals(setOf("e1", "p1"), uiState.value.filteredEmails.map { it.id }.toSet())
        }
    }

    @Test
    fun `persists sort field and direction changes to MaskSortSetting and observes external sort`() = runTest {
        withScope { scope ->
            val sortSetting = FakeMaskSortSetting()
            val emailsFlow = MutableStateFlow(
                listOf(
                    mask("z", forDomain = "zebra.com"),
                    mask("a", forDomain = "alpha.com"),
                ),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = sortSetting,
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { Instant.parse("2026-06-15T12:00:00Z").toEpochMilli() },
            )

            pipeline.start()
            advanceUntilIdle()

            pipeline.onSortFieldChange(MaskSortField.SITE_DOMAIN)
            advanceUntilIdle()
            assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING), sortSetting.state.value)
            assertEquals(listOf("a", "z"), uiState.value.filteredEmails.map { it.id })

            pipeline.onSortDirectionChange(SortDirection.DESCENDING)
            advanceUntilIdle()
            assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.DESCENDING), sortSetting.state.value)
            assertEquals(listOf("z", "a"), uiState.value.filteredEmails.map { it.id })
        }
    }

    @Test
    fun `minute tick recomputes time sections while uiState has subscribers`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            var nowMs = base.toEpochMilli()
            val emailsFlow = MutableStateFlow<List<MaskedEmail>>(
                listOf(mask("m1", createdAt = base, lastMessageAt = base)),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { nowMs },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()
            assertEquals(MaskTimeSection.TODAY.titleRes, uiState.value.sections.first().titleRes)

            // Advance clock by 2 days and trigger next minute tick.
            nowMs = base.plusSeconds(2 * 86_400L).toEpochMilli()
            advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
            runCurrent()
            assertEquals(MaskTimeSection.THIS_WEEK.titleRes, uiState.value.sections.first().titleRes)

            collector.cancel()
        }
    }

    @Test
    fun `computes hygieneReport on defaultDispatcher and updates reactively after mutations`() = runTest {
        withScope { scope ->
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val emailsFlow = MutableStateFlow(
                listOf(
                    mask("p1", state = EmailState.PENDING, forDomain = "a.com", createdAt = now.minusSeconds(86_400L)),
                    mask("u1", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(60)),
                    mask("d1", state = EmailState.ENABLED, forDomain = "https://dup.com", createdAt = now.minusSeconds(200 * 86_400L)),
                    mask("d2", state = EmailState.ENABLED, forDomain = "http://www.dup.com", createdAt = now.minusSeconds(10 * 86_400L)),
                ),
            )
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(SavedStateHandle()))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { now.toEpochMilli() },
            )

            pipeline.start()
            advanceUntilIdle()

            val initialSummary = uiState.value.hygieneSummary
            assertEquals(1, initialSummary.pendingCount)
            assertEquals(1, initialSummary.unlabeledCount)
            assertEquals(1, initialSummary.duplicateDomainCount)
            assertEquals(2, initialSummary.duplicateMaskCount)
            assertEquals(1, initialSummary.dormantCount)

            // Simulate mutating p1 to DISABLED and labeling u1.
            emailsFlow.value = listOf(
                mask("p1", state = EmailState.DISABLED, forDomain = "a.com", createdAt = now.minusSeconds(86_400L)),
                mask("u1", state = EmailState.ENABLED, forDomain = "labeled.com", description = "Note", createdAt = now.minusSeconds(60)),
                mask("d1", state = EmailState.DELETED, forDomain = "https://dup.com", createdAt = now.minusSeconds(200 * 86_400L)),
                mask("d2", state = EmailState.ENABLED, forDomain = "http://www.dup.com", createdAt = now.minusSeconds(10 * 86_400L)),
            )
            advanceUntilIdle()

            val updatedSummary = uiState.value.hygieneSummary
            assertEquals(0, updatedSummary.pendingCount)
            assertEquals(0, updatedSummary.unlabeledCount)
            assertEquals(0, updatedSummary.duplicateDomainCount)
            assertEquals(0, updatedSummary.dormantCount)
        }
    }

    @Test
    fun `minute ticks emit zero updates and zero dispatches for non-time sorts`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            var nowMs = base.toEpochMilli()
            val dispatches = AtomicInteger(0)
            val countingDispatcher = object : CoroutineDispatcher() {
                private val delegate = StandardTestDispatcher(testScheduler)
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    dispatches.incrementAndGet()
                    delegate.dispatch(context, block)
                }
            }
            val emailsFlow = MutableStateFlow<List<MaskedEmail>>(
                listOf(
                    mask("a", forDomain = "alpha.com", createdAt = base, lastMessageAt = base),
                    mask("b", forDomain = "beta.com", createdAt = base, lastMessageAt = base),
                ),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = countingDispatcher,
                clockMillis = { nowMs },
            )

            pipeline.start()
            var uiEmissions = 0
            val collector = scope.launch {
                uiState.collect { uiEmissions++ }
            }
            runCurrent()

            for (nonTimeField in listOf(MaskSortField.STATUS, MaskSortField.SITE_DOMAIN, MaskSortField.EMAIL_ADDRESS)) {
                pipeline.onSortFieldChange(nonTimeField)
                runCurrent()

                dispatches.set(0)
                uiEmissions = 0

                // Advance 3 minutes and explicitly call refreshMinuteEpoch().
                repeat(3) {
                    nowMs += MaskedEmailListViewModel.MINUTE_MS
                    advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
                    pipeline.refreshMinuteEpoch()
                    runCurrent()
                }

                assertEquals("Expected zero background dispatches on minute ticks for $nonTimeField", 0, dispatches.get())
                assertEquals("Expected zero uiState emissions on minute ticks for $nonTimeField", 0, uiEmissions)
            }

            // Switching back to a DATE sort resumes minute-tick updates.
            pipeline.onSortFieldChange(MaskSortField.LAST_ACTIVITY)
            runCurrent()
            assertEquals(MaskTimeSection.TODAY.titleRes, uiState.value.sections.first().titleRes)

            nowMs = base.plusSeconds(2 * 86_400L).toEpochMilli()
            advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
            runCurrent()
            assertEquals(MaskTimeSection.THIS_WEEK.titleRes, uiState.value.sections.first().titleRes)

            collector.cancel()
        }
    }

    @Test
    fun `enabled mask just under 180 days becomes dormant across cutoff without email emission on non-date and date sorts`() = runTest {
        for (sortField in listOf(MaskSortField.SITE_DOMAIN, MaskSortField.LAST_ACTIVITY)) {
            withScope { scope ->
                val base = Instant.parse("2026-06-15T12:00:00Z")
                val startTime = testScheduler.currentTime
                val clockMillis = { base.toEpochMilli() + (testScheduler.currentTime - startTime) }
                val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
                val nearDormant = mask(
                    id = "near-dormant",
                    state = EmailState.ENABLED,
                    forDomain = "example.com",
                    createdAt = base.minusSeconds(thresholdSeconds - 30L),
                    lastMessageAt = null,
                )
                val emailsFlow = MutableStateFlow(listOf(nearDormant))
                val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(SavedStateHandle()))
                val pipeline = ListDerivationPipeline(
                    scope = scope,
                    emailsFlow = emailsFlow,
                    uiState = uiState,
                    maskSortSetting = FakeMaskSortSetting(MaskSort(sortField, sortField.defaultDirection)),
                    savedStateHandle = SavedStateHandle(),
                    defaultDispatcher = mainDispatcherRule.dispatcher,
                    clockMillis = clockMillis,
                )

                pipeline.start()
                val collector = scope.launch { uiState.collect {} }
                runCurrent()

                assertEquals("Expected non-dormant initially for $sortField", 0, uiState.value.hygieneSummary.dormantCount)

                // Advance virtual clock just before the 30s cutoff: still non-dormant.
                advanceTimeBy(30_000L)
                runCurrent()
                assertEquals("Expected non-dormant at exact 180d boundary for $sortField", 0, uiState.value.hygieneSummary.dormantCount)

                // Advance 1ms past the strict 180-day cutoff without any emailsFlow emission.
                advanceTimeBy(1L)
                runCurrent()
                assertEquals(
                    "Expected dormant transition without email emission for $sortField",
                    listOf("near-dormant"),
                    uiState.value.hygieneReport.dormant.map { it.id },
                )
                assertEquals(1, uiState.value.hygieneSummary.dormantCount)

                collector.cancel()
            }
        }
    }

    @Test
    fun `refreshHygieneIfDue recomputes after wall-clock jump across cutoff and does zero work before deadline`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            var nowMs = base.toEpochMilli()
            val dispatches = AtomicInteger(0)
            val countingDispatcher = object : CoroutineDispatcher() {
                private val delegate = StandardTestDispatcher(testScheduler)
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    dispatches.incrementAndGet()
                    delegate.dispatch(context, block)
                }
            }
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val nearDormant = mask(
                id = "near-dormant",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                createdAt = base.minusSeconds(thresholdSeconds - 86_400L),
                lastMessageAt = null,
            )
            val emailsFlow = MutableStateFlow(listOf(nearDormant))
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(SavedStateHandle()))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = countingDispatcher,
                clockMillis = { nowMs },
            )

            pipeline.start()
            runCurrent()
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Before the deadline, refreshHygieneIfDue must be a zero-dispatch no-op.
            dispatches.set(0)
            nowMs = base.plusSeconds(3_600L).toEpochMilli()
            pipeline.refreshHygieneIfDue()
            runCurrent()
            assertEquals(0, dispatches.get())
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Simulate wall clock jumping past 180 days (e.g. device sleep + resume / sheet open) without email emission.
            nowMs = base.plusSeconds(2 * 86_400L).toEpochMilli()
            pipeline.refreshHygieneIfDue()
            runCurrent()
            assertEquals(listOf("near-dormant"), uiState.value.hygieneReport.dormant.map { it.id })
            assertEquals(1, uiState.value.hygieneSummary.dormantCount)
        }
    }
}
