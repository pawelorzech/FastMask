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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
        assertEquals(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH, initial.appliedSearchQuery.length)
        assertEquals(
            MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH,
            ListDerivationPipeline.readInitialSearchQuery(handle).length,
        )
        assertEquals(EmailFilter.DISABLED, initial.selectedFilter)

        val invalidHandle = SavedStateHandle(mapOf("selected_filter" to "UNKNOWN_FILTER"))
        assertEquals(EmailFilter.ALL, ListDerivationPipeline.initialUiState(invalidHandle).selectedFilter)
    }

    @Test
    fun `debounces non-blank query and applies blank query immediately while persisting state`() = runTest {
        withScope { scope ->
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("m1", description = "GitHub"),
                        mask("m2", description = "Bank"),
                    ),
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

            val stateBeforeTyping = uiState.value
            pipeline.onSearchQueryChange("github")
            runCurrent()
            assertEquals("github", pipeline.searchQueryFlow.value)
            assertEquals("github", handle.get<String>("search_query"))
            assertEquals("", uiState.value.appliedSearchQuery)
            assertEquals(stateBeforeTyping, uiState.value)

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
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("e1", state = EmailState.ENABLED, description = "bank"),
                        mask("p1", state = EmailState.PENDING, description = "shop"),
                        mask("d1", state = EmailState.DISABLED, description = "bank"),
                        mask("a1", state = EmailState.DELETED, description = "old"),
                    ),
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
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("z", forDomain = "zebra.com"),
                        mask("a", forDomain = "alpha.com"),
                    ),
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
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(mask("m1", createdAt = base, lastMessageAt = base)),
                ),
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
            assertEquals(ListDerivationPipeline.minuteFloorSec(nowMs), pipeline.minuteEpochFlow.value)

            collector.cancel()
        }
    }

    @Test
    fun `emits pruning count only when selected ids are dropped during selection mode`() = runTest {
        withScope { scope ->
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("e1", state = EmailState.ENABLED, description = "bank"),
                        mask("e2", state = EmailState.ENABLED, description = "shop"),
                        mask("d1", state = EmailState.DISABLED, description = "bank"),
                    ),
                ),
            )
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(handle).copy(
                    isSelectionMode = true,
                    selectedIds = setOf("e1", "d1"),
                ),
            )
            val prunedCounts = mutableListOf<Int>()
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = handle,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { Instant.parse("2026-06-15T12:00:00Z").toEpochMilli() },
                onSelectionPruned = { count, _ -> prunedCounts.add(count) },
            )

            pipeline.start()
            advanceUntilIdle()
            assertEquals(emptyList<Int>(), prunedCounts)

            // Search "bank" keeps both e1 and d1 -> zero dropped -> no pruning notification.
            pipeline.onSearchQueryChange("bank")
            advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
            advanceUntilIdle()
            assertEquals(setOf("e1", "d1"), uiState.value.selectedIds)
            assertEquals(emptyList<Int>(), prunedCounts)

            // Filter to ENABLED drops d1 -> emits 1.
            pipeline.onFilterChange(EmailFilter.ENABLED)
            advanceUntilIdle()
            assertEquals(setOf("e1"), uiState.value.selectedIds)
            assertEquals(listOf(1), prunedCounts)

            // Narrowing query without dropping e1 emits nothing.
            pipeline.onSearchQueryChange("ba")
            advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
            advanceUntilIdle()
            assertEquals(setOf("e1"), uiState.value.selectedIds)
            assertEquals(listOf(1), prunedCounts)

            // Changing filter to DISABLED drops remaining e1 -> emits 1.
            pipeline.onFilterChange(EmailFilter.DISABLED)
            advanceUntilIdle()
            assertEquals(emptySet<String>(), uiState.value.selectedIds)
            assertEquals(listOf(1, 1), prunedCounts)
        }
    }

    @Test
    fun `appliedEmailsVersion updates after uiState commits and advances past conflated versions without uiState subscribers`() = runTest {
        withScope { scope ->
            val asyncDispatcher = StandardTestDispatcher(testScheduler)
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = emptyList()))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = asyncDispatcher,
                clockMillis = { Instant.parse("2026-06-15T12:00:00Z").toEpochMilli() },
            )

            assertEquals(-1L, pipeline.appliedEmailsVersion.value)

            pipeline.start()
            advanceUntilIdle()
            assertEquals(0L, pipeline.appliedEmailsVersion.value)
            assertEquals(0, uiState.subscriptionCount.value)

            // Emit version 1 then immediately conflate with version 2 before async derivation runs.
            val m1 = mask("m1", description = "First")
            val m2 = mask("m2", description = "Second")
            emailsFlow.value = VersionedEmails(version = 1L, emails = listOf(m1))
            emailsFlow.value = VersionedEmails(version = 2L, emails = listOf(m1, m2))
            advanceUntilIdle()

            assertEquals(2L, pipeline.appliedEmailsVersion.value)
            assertEquals(listOf("m1", "m2"), uiState.value.emails.map { it.id })
            assertEquals(listOf("m1", "m2"), uiState.value.filteredEmails.map { it.id })
            assertEquals(0, uiState.subscriptionCount.value)
        }
    }

    @Test
    fun `minute tick stops polling clock when uiState collector cancels`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            var nowMs = base.toEpochMilli()
            var clockCalls = 0
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(mask("m1", createdAt = base, lastMessageAt = base)),
                ),
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = {
                    clockCalls++
                    nowMs
                },
            )

            pipeline.start()
            runCurrent()
            assertEquals(0, uiState.subscriptionCount.value)

            val collector = scope.launch { uiState.collect {} }
            runCurrent()
            assertEquals(1, uiState.subscriptionCount.value)

            nowMs += MaskedEmailListViewModel.MINUTE_MS
            advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
            runCurrent()

            collector.cancel()
            runCurrent()
            assertEquals(0, uiState.subscriptionCount.value)

            val callsAfterCancel = clockCalls
            nowMs += 5 * MaskedEmailListViewModel.MINUTE_MS
            advanceTimeBy(5 * MaskedEmailListViewModel.MINUTE_MS)
            runCurrent()
            assertEquals(callsAfterCancel, clockCalls)
        }
    }

    @Test
    fun `computes hygieneReport on defaultDispatcher and updates reactively after mutations`() = runTest {
        withScope { scope ->
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("p1", state = EmailState.PENDING, forDomain = "a.com", createdAt = now.minusSeconds(86_400L)),
                        mask("u1", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now.minusSeconds(60)),
                        mask("d1", state = EmailState.ENABLED, forDomain = "https://dup.com", createdAt = now.minusSeconds(200 * 86_400L)),
                        mask("d2", state = EmailState.ENABLED, forDomain = "http://www.dup.com", createdAt = now.minusSeconds(10 * 86_400L)),
                    ),
                ),
            )
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(SavedStateHandle()).copy(hygieneSheetVisible = true),
            )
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
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(
                    mask("p1", state = EmailState.DISABLED, forDomain = "a.com", createdAt = now.minusSeconds(86_400L)),
                    mask("u1", state = EmailState.ENABLED, forDomain = "labeled.com", description = "Note", createdAt = now.minusSeconds(60)),
                    mask("d1", state = EmailState.DELETED, forDomain = "https://dup.com", createdAt = now.minusSeconds(200 * 86_400L)),
                    mask("d2", state = EmailState.ENABLED, forDomain = "http://www.dup.com", createdAt = now.minusSeconds(10 * 86_400L)),
                ),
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
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(
                        mask("a", forDomain = "alpha.com", createdAt = base, lastMessageAt = base),
                        mask("b", forDomain = "beta.com", createdAt = base, lastMessageAt = base),
                    ),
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
                assertEquals(
                    "Expected minuteEpochFlow to advance for row relative-time labels under $nonTimeField",
                    ListDerivationPipeline.minuteFloorSec(nowMs),
                    pipeline.minuteEpochFlow.value,
                )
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
                val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(nearDormant)))
                val uiState = MutableStateFlow(
                    ListDerivationPipeline.initialUiState(SavedStateHandle()).copy(hygieneSheetVisible = true),
                )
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
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(nearDormant)))
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(SavedStateHandle()).copy(hygieneSheetVisible = true),
            )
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

    @Test
    fun `dormancy deadline timer stays armed after backward wall-clock jump while continuously subscribed`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            val startTime = testScheduler.currentTime
            var wallClockOffsetMs = 0L
            val clockMillis = { base.toEpochMilli() + (testScheduler.currentTime - startTime) + wallClockOffsetMs }
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val nearDormant = mask(
                id = "near-dormant",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                createdAt = base.minusSeconds(thresholdSeconds - 30L),
                lastMessageAt = null,
            )
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(nearDormant)))
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(SavedStateHandle()).copy(hygieneSheetVisible = true),
            )
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = clockMillis,
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // 10s into the 30s+1ms delay, device wall clock steps backward by 60s while continuously subscribed.
            advanceTimeBy(10_000L)
            runCurrent()
            wallClockOffsetMs -= 60_000L

            // Original delay finishes at monotonic +30_001ms, when wall time is 29_999ms before the initial start.
            advanceTimeBy(20_001L)
            runCurrent()
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Advance to exact 180-day boundary under the adjusted clock (59_999ms later): still non-dormant.
            advanceTimeBy(59_999L)
            runCurrent()
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Advance 1ms past the rescheduled cutoff with no email emissions, no minute ticks, and no resubscribe.
            advanceTimeBy(1L)
            runCurrent()
            assertEquals(listOf("near-dormant"), uiState.value.hygieneReport.dormant.map { it.id })
            assertEquals(1, uiState.value.hygieneSummary.dormantCount)

            collector.cancel()
        }
    }

    @Test
    fun `dormancy deadline timer avoids busy loop on frozen clock and fires once clock resumes`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            var nowMs = base.toEpochMilli()
            var clockCalls = 0
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val nearDormant = mask(
                id = "near-dormant",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                createdAt = base.minusSeconds(thresholdSeconds),
                lastMessageAt = null,
            )
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(nearDormant)))
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(SavedStateHandle()).copy(hygieneSheetVisible = true),
            )
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = {
                    clockCalls++
                    nowMs
                },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Clock is frozen 1ms before the strict cutoff; advancing 5s should retry at bounded intervals, not every 1ms.
            val callsBeforeFreeze = clockCalls
            advanceTimeBy(5_000L)
            runCurrent()
            val callsDuringFreeze = clockCalls - callsBeforeFreeze
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)
            assert(callsDuringFreeze <= 15) { "Expected bounded retries on frozen clock, got $callsDuringFreeze clock calls" }

            // Once wall clock advances 1ms past the cutoff, the still-armed timer triggers the dormancy transition.
            nowMs = base.toEpochMilli() + 1L
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(listOf("near-dormant"), uiState.value.hygieneReport.dormant.map { it.id })
            assertEquals(1, uiState.value.hygieneSummary.dormantCount)

            collector.cancel()
        }
    }

    @Test
    fun `stale accountGeneration VersionedEmails is dropped without updating uiState or hygieneReport while advancing appliedEmailsVersion`() = runTest {
        withScope { scope ->
            var generation = 1L
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = emptyList(),
                    accountGeneration = 1L,
                ),
            )
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(
                    savedStateHandle = handle,
                    accountGeneration = 1L,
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
                currentAccountGeneration = { generation },
            )

            pipeline.start()
            advanceUntilIdle()
            assertEquals(0L, pipeline.appliedEmailsVersion.value)

            // Account switches to generation 2 before generation 1's VersionedEmails is derived.
            generation = 2L
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(mask("alice-1", state = EmailState.PENDING)),
                accountGeneration = 1L,
            )
            advanceUntilIdle()

            assertEquals(emptyList<String>(), uiState.value.emails.map { it.id })
            assertEquals(emptyList<String>(), uiState.value.filteredEmails.map { it.id })
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneSummary.EMPTY, uiState.value.hygieneSummary)
            assertEquals(1L, pipeline.appliedEmailsVersion.value)
        }
    }

    @Test
    fun `hygieneSummary remains populated when hygieneReport is cleared while sheet is closed and resets on account switch`() = runTest {
        withScope { scope ->
            var generation = 1L
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val handle = SavedStateHandle()
            val pending1 = mask("p1", state = EmailState.PENDING, forDomain = "a.com", description = "A", createdAt = now)
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(pending1),
                    accountGeneration = 1L,
                ),
            )
            val uiState = MutableStateFlow(
                ListDerivationPipeline.initialUiState(
                    savedStateHandle = handle,
                    accountGeneration = 1L,
                ),
            )
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(),
                savedStateHandle = handle,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { now.toEpochMilli() },
                currentAccountGeneration = { generation },
            )

            pipeline.start()
            advanceUntilIdle()
            assertEquals(1, uiState.value.hygieneSummary.totalFlaggedCount)
            assertTrue(uiState.value.hygieneSummary.hasFindings)

            // Simulating #319 clearing the expensive full report while the sheet is closed must preserve hygieneSummary.
            uiState.value = uiState.value.copy(
                hygieneSheetVisible = false,
                hygieneReport = com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY,
            )
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertEquals(1, uiState.value.hygieneSummary.totalFlaggedCount)
            assertTrue(uiState.value.hygieneSummary.hasFindings)

            // Adding a new finding while the sheet is closed updates hygieneSummary reactively.
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(
                    pending1,
                    mask("u1", state = EmailState.ENABLED, forDomain = null, description = null, createdAt = now),
                ),
                accountGeneration = 1L,
            )
            advanceUntilIdle()
            assertEquals(2, uiState.value.hygieneSummary.totalFlaggedCount)

            // Account switch resets both hygieneReport and hygieneSummary atomically.
            generation = 2L
            uiState.value = uiState.value.resetForGeneration(generation = 2L)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneSummary.EMPTY, uiState.value.hygieneSummary)
            assertFalse(uiState.value.hygieneSummary.hasFindings)
        }
    }

    @Test
    fun `non-boundary minute ticks under date sorts emit zero dispatches and zero uiState updates`() = runTest {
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
            val emails = List(1_000) { i ->
                val ageSeconds = when {
                    i < 250 -> 3 * 3_600L + (i % 10) * 3_600L
                    i < 500 -> 2 * 86_400L + (i % 4) * 86_400L
                    i < 750 -> 10 * 86_400L + (i % 15) * 86_400L
                    else -> 45 * 86_400L + (i % 30) * 86_400L
                }
                val moment = base.minusSeconds(ageSeconds)
                mask("m-$i", createdAt = moment, lastMessageAt = moment)
            }
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = emails))
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort.DEFAULT),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = countingDispatcher,
                clockMillis = { nowMs },
            )

            pipeline.start()
            var uiEmissions = 0
            val collector = scope.launch { uiState.collect { uiEmissions++ } }
            runCurrent()

            for (dateField in listOf(MaskSortField.LAST_ACTIVITY, MaskSortField.LAST_MESSAGE, MaskSortField.CREATED_AT)) {
                pipeline.onSortFieldChange(dateField)
                runCurrent()

                val stateBeforeTicks = uiState.value
                dispatches.set(0)
                uiEmissions = 0

                repeat(10) {
                    nowMs += MaskedEmailListViewModel.MINUTE_MS
                    advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
                    pipeline.refreshMinuteEpoch()
                    runCurrent()
                }

                assertEquals("Expected zero background dispatches on non-boundary minute ticks for $dateField", 0, dispatches.get())
                assertEquals("Expected zero uiState emissions on non-boundary minute ticks for $dateField", 0, uiEmissions)
                assertSame("Expected uiState reference to remain unchanged for $dateField", stateBeforeTicks, uiState.value)
                assertEquals(
                    "Expected minuteEpochFlow to keep advancing for row labels under $dateField",
                    ListDerivationPipeline.minuteFloorSec(nowMs),
                    pipeline.minuteEpochFlow.value,
                )
            }

            collector.cancel()
        }
    }

    @Test
    fun `minute tick recomputes at exact section boundaries and on backward clock jumps while preserving selection`() = runTest {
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
            val emailsFlow = MutableStateFlow(
                VersionedEmails(
                    version = 0L,
                    emails = listOf(mask("m1", createdAt = base, lastMessageAt = base)),
                ),
            )
            val uiState = MutableStateFlow(
                MaskedEmailListUiState(
                    isSelectionMode = true,
                    selectedIds = setOf("m1"),
                ),
            )
            val prunedCounts = mutableListOf<Int>()
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort.DEFAULT),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = countingDispatcher,
                clockMillis = { nowMs },
                onSelectionPruned = { count, _ -> prunedCounts.add(count) },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()
            assertEquals(MaskTimeSection.TODAY.titleRes, uiState.value.sections.first().titleRes)
            assertEquals(setOf("m1"), uiState.value.selectedIds)

            // Just before 1-day boundary: still TODAY, zero dispatches.
            dispatches.set(0)
            nowMs = base.plusSeconds(86_400L - 60L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(0, dispatches.get())
            assertEquals(MaskTimeSection.TODAY.titleRes, uiState.value.sections.first().titleRes)

            // Exact 1-day boundary: recomputes to THIS_WEEK and preserves selection.
            nowMs = base.plusSeconds(86_400L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(1, dispatches.get())
            assertEquals(MaskTimeSection.THIS_WEEK.titleRes, uiState.value.sections.first().titleRes)
            assertEquals(setOf("m1"), uiState.value.selectedIds)
            assertEquals(emptyList<Int>(), prunedCounts)

            // Just before 7-day boundary: still THIS_WEEK, zero dispatches.
            dispatches.set(0)
            nowMs = base.plusSeconds(7 * 86_400L - 60L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(0, dispatches.get())
            assertEquals(MaskTimeSection.THIS_WEEK.titleRes, uiState.value.sections.first().titleRes)

            // Exact 7-day boundary: recomputes to THIS_MONTH.
            nowMs = base.plusSeconds(7 * 86_400L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(1, dispatches.get())
            assertEquals(MaskTimeSection.THIS_MONTH.titleRes, uiState.value.sections.first().titleRes)

            // Exact 30-day boundary: recomputes to EARLIER.
            dispatches.set(0)
            nowMs = base.plusSeconds(30 * 86_400L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(1, dispatches.get())
            assertEquals(MaskTimeSection.EARLIER.titleRes, uiState.value.sections.first().titleRes)

            // Subsequent ticks when all masks are EARLIER (nextBoundarySec == null): zero dispatches.
            dispatches.set(0)
            nowMs = base.plusSeconds(35 * 86_400L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(0, dispatches.get())

            // Backward device clock jump (e.g. NTP adjustment): recomputes back to TODAY.
            nowMs = base.plusSeconds(12 * 3_600L).toEpochMilli()
            pipeline.refreshMinuteEpoch()
            runCurrent()
            assertEquals(1, dispatches.get())
            assertEquals(MaskTimeSection.TODAY.titleRes, uiState.value.sections.first().titleRes)

            collector.cancel()
        }
    }

    @Test
    fun `full hygieneReport analysis is gated on hygieneSheetVisible while lightweight hygieneSummary stays current`() = runTest {
        withScope { scope ->
            val base = Instant.parse("2026-06-15T12:00:00Z")
            val startTime = testScheduler.currentTime
            val clockMillis = { base.toEpochMilli() + (testScheduler.currentTime - startTime) }
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val dispatches = AtomicInteger(0)
            val countingDispatcher = object : CoroutineDispatcher() {
                private val delegate = StandardTestDispatcher(testScheduler)
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    dispatches.incrementAndGet()
                    delegate.dispatch(context, block)
                }
            }
            val nearDormant = mask(
                id = "near-dormant",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                description = "Example",
                createdAt = base.minusSeconds(thresholdSeconds - 30L),
                lastMessageAt = null,
            )
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(nearDormant)))
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(handle))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = handle,
                defaultDispatcher = countingDispatcher,
                clockMillis = clockMillis,
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()

            // Full hygiene report stays empty while sheet is hidden.
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertEquals(0, uiState.value.hygieneSummary.dormantCount)

            // Crossing the dormancy deadline while hidden updates only lightweight hygieneSummary (1 dispatch),
            // never computing the full hygieneReport.
            dispatches.set(0)
            advanceTimeBy(31_000L)
            pipeline.refreshHygieneIfDue()
            runCurrent()
            assertEquals("Expected only 1 lightweight summary dispatch across dormancy cutoff while hidden", 1, dispatches.get())
            assertEquals(1, uiState.value.hygieneSummary.dormantCount)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)

            // Opening the hygiene sheet immediately computes the full report (1 dispatch) and resolves firstNonEmptyBucket (DORMANT).
            dispatches.set(0)
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()
            assertEquals(1, dispatches.get())
            assertEquals(listOf("near-dormant"), uiState.value.hygieneReport.dormant.map { it.id })
            assertEquals(
                com.fastmask.domain.hygiene.MaskHygieneBucket.DORMANT,
                uiState.value.selectedHygieneBucket,
            )
            assertEquals(
                com.fastmask.domain.hygiene.MaskHygieneBucket.DORMANT.name,
                handle.get<String>(ListDerivationPipeline.KEY_HYGIENE_SELECTED_BUCKET),
            )

            // Closing the sheet clears and pauses full hygieneReport updates on mutations while hygieneSummary stays reactive.
            uiState.value = uiState.value.copy(hygieneSheetVisible = false)
            pipeline.setHygieneSheetVisible(false)
            runCurrent()
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(nearDormant, mask("p1", state = EmailState.PENDING, createdAt = base)),
            )
            runCurrent()
            assertEquals(0, uiState.value.hygieneReport.pending.size)
            assertEquals(1, uiState.value.hygieneSummary.pendingCount)

            collector.cancel()
        }
    }

    @Test
    fun `reopening hygiene sheet after data change while hidden clears stale report and stays loading until delayed dispatcher finishes`() = runTest {
        withScope { scope ->
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val dormantMask = mask(
                id = "dormant-1",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                description = "Example",
                createdAt = now.minusSeconds(thresholdSeconds + 86_400L),
                lastMessageAt = null,
            )
            val queuedBlocks = ArrayDeque<Runnable>()
            var pauseDefaultDispatcher = false
            val standardDispatcher = StandardTestDispatcher(testScheduler)
            val controllableDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (pauseDefaultDispatcher) {
                        queuedBlocks.addLast(block)
                    } else {
                        standardDispatcher.dispatch(context, block)
                    }
                }
            }

            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(dormantMask)))
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(handle))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = handle,
                defaultDispatcher = controllableDispatcher,
                clockMillis = { now.toEpochMilli() },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()

            // First open computes the dormant recommendation.
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()
            assertFalse(uiState.value.isHygieneReportLoading)
            assertEquals(listOf("dormant-1"), uiState.value.hygieneReport.dormant.map { it.id })

            // Dismiss clears the retained report.
            uiState.value = uiState.value.copy(hygieneSheetVisible = false)
            pipeline.setHygieneSheetVisible(false)
            runCurrent()
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertFalse(uiState.value.isHygieneReportLoading)

            // While hidden, the mask receives recent mail so it is no longer dormant.
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(dormantMask.copy(lastMessageAt = now.minusSeconds(60L))),
            )
            runCurrent()

            // Pause defaultDispatcher and reopen: stale report must NOT be exposed; loading state must be active.
            pauseDefaultDispatcher = true
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()

            assertTrue(uiState.value.isHygieneReportLoading)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)
            assertTrue(queuedBlocks.isNotEmpty())

            // Resume defaultDispatcher: fresh empty dormant report is published and loading clears.
            pauseDefaultDispatcher = false
            while (queuedBlocks.isNotEmpty()) {
                standardDispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, queuedBlocks.removeFirst())
            }
            runCurrent()

            assertFalse(uiState.value.isHygieneReportLoading)
            assertTrue(uiState.value.hygieneReport.dormant.isEmpty())

            collector.cancel()
        }
    }

    @Test
    fun `closing and reopening hygiene sheet in the same dispatcher turn recomputes without extra data or time emissions`() = runTest {
        withScope { scope ->
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val dormantMask = mask(
                id = "dormant-1",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                description = "Example",
                createdAt = now.minusSeconds(thresholdSeconds + 86_400L),
                lastMessageAt = null,
            )
            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(dormantMask)))
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(handle))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = handle,
                defaultDispatcher = mainDispatcherRule.dispatcher,
                clockMillis = { now.toEpochMilli() },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()

            // Initial open computes the dormant report.
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()
            assertFalse(uiState.value.isHygieneReportLoading)
            assertEquals(listOf("dormant-1"), uiState.value.hygieneReport.dormant.map { it.id })

            // Close and reopen within the same dispatcher turn (no runCurrent/yield, no emailsFlow or clock change).
            uiState.value = uiState.value.copy(hygieneSheetVisible = false)
            pipeline.setHygieneSheetVisible(false)
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)

            assertTrue(uiState.value.isHygieneReportLoading)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)

            // Advancing the dispatcher must recompute and clear loading without any independent trigger.
            runCurrent()
            assertFalse(uiState.value.isHygieneReportLoading)
            assertEquals(listOf("dormant-1"), uiState.value.hygieneReport.dormant.map { it.id })

            collector.cancel()
        }
    }

    @Test
    fun `older opening generation cannot publish stale report or clear loading for a newer opening`() = runTest {
        withScope { scope ->
            val now = Instant.parse("2026-06-15T12:00:00Z")
            val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
            val dormantMask = mask(
                id = "dormant-1",
                state = EmailState.ENABLED,
                forDomain = "example.com",
                description = "Example",
                createdAt = now.minusSeconds(thresholdSeconds + 86_400L),
                lastMessageAt = null,
            )
            val queuedBlocks = ArrayDeque<Runnable>()
            var pauseDefaultDispatcher = false
            val standardDispatcher = StandardTestDispatcher(testScheduler)
            val controllableDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (pauseDefaultDispatcher) {
                        queuedBlocks.addLast(block)
                    } else {
                        standardDispatcher.dispatch(context, block)
                    }
                }
            }

            val handle = SavedStateHandle()
            val emailsFlow = MutableStateFlow(VersionedEmails(version = 0L, emails = listOf(dormantMask)))
            val uiState = MutableStateFlow(ListDerivationPipeline.initialUiState(handle))
            val pipeline = ListDerivationPipeline(
                scope = scope,
                emailsFlow = emailsFlow,
                uiState = uiState,
                maskSortSetting = FakeMaskSortSetting(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)),
                savedStateHandle = handle,
                defaultDispatcher = controllableDispatcher,
                clockMillis = { now.toEpochMilli() },
            )

            pipeline.start()
            val collector = scope.launch { uiState.collect {} }
            runCurrent()

            // Start generation 1 while defaultDispatcher is paused so its work is queued.
            pauseDefaultDispatcher = true
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()
            assertEquals(1, queuedBlocks.size)
            val gen1Block = queuedBlocks.removeFirst()

            // Update mask so it is no longer dormant, then close + reopen in the same turn (generation 2).
            emailsFlow.value = VersionedEmails(
                version = 1L,
                emails = listOf(dormantMask.copy(lastMessageAt = now.minusSeconds(60L))),
            )
            uiState.value = uiState.value.copy(hygieneSheetVisible = false)
            pipeline.setHygieneSheetVisible(false)
            uiState.value = uiState.value.copy(hygieneSheetVisible = true)
            pipeline.setHygieneSheetVisible(true)
            runCurrent()
            assertTrue(queuedBlocks.isNotEmpty())

            // Run generation 1's queued block first: it must NOT publish dormant-1 or clear loading.
            standardDispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, gen1Block)
            runCurrent()
            assertTrue(uiState.value.isHygieneReportLoading)
            assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, uiState.value.hygieneReport)

            // Now release generation 2's blocks: fresh empty dormant report is published and loading clears.
            pauseDefaultDispatcher = false
            while (queuedBlocks.isNotEmpty()) {
                standardDispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, queuedBlocks.removeFirst())
            }
            runCurrent()

            assertFalse(uiState.value.isHygieneReportLoading)
            assertTrue(uiState.value.hygieneReport.dormant.isEmpty())

            collector.cancel()
        }
    }
}
