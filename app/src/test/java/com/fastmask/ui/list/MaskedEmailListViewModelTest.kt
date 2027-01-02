@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.list

import androidx.lifecycle.SavedStateHandle
import com.fastmask.R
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
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.PinnedMasksRepository
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.flowOf
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.SortDirection
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MaskedEmailListViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val session = FakeSessionRepository(initial = Session.ACCOUNT)

    private fun vm(
        repo: FakeMaskedEmailRepository,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        sortSetting: FakeMaskSortSetting = FakeMaskSortSetting(),
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
        watchedRepo: com.fastmask.testutil.FakeWatchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        swipeSetting: SwipeActionSetting = FakeSwipeActionSetting(),
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.dispatcher,
        recentSearchesRepo: com.fastmask.testutil.FakeRecentSearchesRepository = com.fastmask.testutil.FakeRecentSearchesRepository(),
    ) = MaskedEmailListViewModel(repo, session, sortSetting, pinnedRepo, watchedRepo, swipeSetting, savedStateHandle, defaultDispatcher, recentSearchesRepo)

    private val t1: Instant = Instant.parse("2026-01-01T10:00:00Z")
    private val t2: Instant = Instant.parse("2026-02-01T10:00:00Z")
    private val t3: Instant = Instant.parse("2026-03-01T10:00:00Z")

    // --- sorting -----------------------------------------------------------

    @Test
    fun `list sorts by lastMessageAt desc with createdAt fallback`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("oldMail", createdAt = t1, lastMessageAt = t1),
                mask("noMailButNewer", createdAt = t2, lastMessageAt = null),
                mask("newestMail", createdAt = t1, lastMessageAt = t3),
            )
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val ids = viewModel.uiState.value.emails.map { it.id }
        assertEquals(listOf("newestMail", "noMailButNewer", "oldMail"), ids)
    }

    // --- filtering (regression: Active chip count vs filtered list) --------

    @Test
    fun `active filter includes pending masks matching the chip count`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("enabled", state = EmailState.ENABLED),
                mask("pending", state = EmailState.PENDING),
                mask("off", state = EmailState.DISABLED),
                mask("archived", state = EmailState.DELETED),
            )
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onFilterChange(EmailFilter.ENABLED)
        advanceUntilIdle()

        val ids = viewModel.uiState.value.filteredEmails.map { it.id }.toSet()
        // Previously PENDING was excluded here while the chip counted it.
        assertEquals(setOf("enabled", "pending"), ids)
    }

    // --- search ------------------------------------------------------------

    @Test
    fun `search matches email description and domain case-insensitively`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", description = "GitHub notifications"),
                mask("m2", forDomain = "shop.example.com"),
                mask("m3"),
            )
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onSearchQueryChange("github")
        advanceUntilIdle()
        assertEquals(listOf("m1"), viewModel.uiState.value.filteredEmails.map { it.id })

        viewModel.onSearchQueryChange("SHOP.EX")
        advanceUntilIdle()
        assertEquals(listOf("m2"), viewModel.uiState.value.filteredEmails.map { it.id })

        viewModel.onSearchQueryChange("m3@")
        advanceUntilIdle()
        assertEquals(listOf("m3"), viewModel.uiState.value.filteredEmails.map { it.id })
    }

    @Test
    fun `search matches URL case-insensitively and respects state filter`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(
            mask("active", state = EmailState.ENABLED, url = "https://example.com/UniquePath"),
            mask("off", state = EmailState.DISABLED, url = "https://example.com/UniquePath"),
            mask("unrelated", state = EmailState.ENABLED),
        ))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onSearchQueryChange("uniquepath")
        advanceUntilIdle()
        assertEquals(setOf("active", "off"), viewModel.uiState.value.filteredEmails.map { it.id }.toSet())
        viewModel.onFilterChange(EmailFilter.ENABLED)
        advanceUntilIdle()
        assertEquals(listOf("active"), viewModel.uiState.value.filteredEmails.map { it.id })
    }

    @Test
    fun `oversized search paste is bounded before filtering`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository(emails = listOf(mask("m1"))))
        advanceUntilIdle()

        viewModel.onSearchQueryChange("x".repeat(500_000))

        assertEquals(
            MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH,
            viewModel.searchQuery.value.length,
        )
    }

    @Test
    fun `filtering preserves the server list activity order`() = runTest {
        val viewModel = vm(
            FakeMaskedEmailRepository(
                emails = listOf(
                    mask("old", description = "match", createdAt = t1),
                    mask("new", description = "match", createdAt = t3),
                    mask("middle", description = "other", createdAt = t2),
                ),
            ),
        )
        advanceUntilIdle()

        viewModel.onSearchQueryChange("match")
        advanceUntilIdle()

        assertEquals(listOf("new", "old"), viewModel.uiState.value.filteredEmails.map { it.id })
    }

    // --- duplicate fetch guard (regression: double fetch on first entry) ---

    // A refresh while the init load is in flight is not discarded: the init fetch may predate
    // a mask that was just created, so one re-run follows (init + first + ONE queued re-run).
    @Test
    fun `two same-frame refreshes coalesce into a single queued re-run`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle() // init load → getCalls == 1

        // Both calls land before either coroutine dispatches. The synchronous
        // in-flight guard stops the second from starting a concurrent fetch and
        // remembers it: init + the first + ONE queued re-run (not two).
        viewModel.refreshMaskedEmails()
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(3, repo.getCalls)
    }

    @Test
    fun `refresh after load completes does fetch again`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(2, repo.getCalls)
    }

    // --- change signal and resume throttle -------------------------------

    @Test
    fun `a create mutation patches the list via typed delta with zero full-list downloads`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", createdAt = t1)))
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        repo.createMaskedEmail(CreateMaskedEmailParams(description = "new mask"))
        advanceUntilIdle()

        assertEquals("single-mask create must not trigger getMaskedEmails", 1, repo.getCalls)
        assertEquals(setOf("m1", "created"), viewModel.uiState.value.emails.map { it.id }.toSet())
        assertEquals(false, viewModel.uiState.value.isLoading)
    }

    @Test
    fun `update archive and destroy patch the list via typed deltas with zero getMaskedEmails calls`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "old", createdAt = t2),
                mask("m2", state = EmailState.ENABLED, description = "other", createdAt = t1),
            )
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(state = EmailState.DISABLED, description = "edited"))
        advanceUntilIdle()
        assertEquals("update must not trigger getMaskedEmails", 1, repo.getCalls)
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)
        assertEquals("edited", viewModel.uiState.value.emails.first { it.id == "m1" }.description)

        repo.archiveMaskedEmail("m1")
        advanceUntilIdle()
        assertEquals("archive must not trigger getMaskedEmails", 1, repo.getCalls)
        assertEquals(EmailState.DELETED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)

        repo.destroyMaskedEmail("m1")
        advanceUntilIdle()
        assertEquals("destroy must not trigger getMaskedEmails", 1, repo.getCalls)
        assertEquals(listOf("m2"), viewModel.uiState.value.emails.map { it.id })

        repo.failure = IOException("offline")
        repo.archiveMaskedEmail("m2")
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.first { it.id == "m2" }.state)
    }

    @Test
    fun `FullRefresh and pull-to-refresh still call getMaskedEmails`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        repo.emails = listOf(mask("m1"), mask("m2"))
        repo.emitChange(MaskedEmailChange.FullRefresh())
        advanceUntilIdle()
        assertEquals(2, repo.getCalls)
        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.emails.map { it.id }.toSet())

        viewModel.loadMaskedEmails()
        advanceUntilIdle()
        assertEquals(3, repo.getCalls)
    }

    @Test
    fun `delta upsert re-sorts list and respects active filter`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("old", state = EmailState.ENABLED, createdAt = t1),
                mask("mid", state = EmailState.ENABLED, createdAt = t2),
            )
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        viewModel.onFilterChange(EmailFilter.ENABLED)

        // Updating "old" with a newer lastMessageAt promotes it to the top.
        repo.emitChange(MaskedEmailChange.Upserted(mask("old", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = t3)))
        advanceUntilIdle()
        assertEquals(listOf("old", "mid"), viewModel.uiState.value.filteredEmails.map { it.id })

        // Disabling "old" removes it from the ENABLED filter without calling getMaskedEmails.
        repo.emitChange(MaskedEmailChange.Upserted(mask("old", state = EmailState.DISABLED, createdAt = t1, lastMessageAt = t3)))
        advanceUntilIdle()
        assertEquals(listOf("mid"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertEquals(1, repo.getCalls)
    }

    @Test
    fun `stale in-flight list snapshot completing after an upsert preserves the confirmed mutation`() = runTest {
        val preMutationM1 = mask("m1", state = EmailState.ENABLED, description = "before", createdAt = t1)
        val preMutationM2 = mask("m2", state = EmailState.ENABLED, description = "other", createdAt = t2)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(preMutationM1, preMutationM2))
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        // Start a refresh whose response will carry the pre-mutation snapshot.
        repo.beforeGet = {
            if (repo.getCalls == 2) {
                val snapshot = repo.emails
                gate.await()
                repo.emails = snapshot
            }
        }
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()
        assertEquals(2, repo.getCalls)

        // Confirmed mutations arrive while the list load is still in flight.
        val updatedM1 = preMutationM1.copy(state = EmailState.DISABLED, description = "after")
        val createdM3 = mask("m3", state = EmailState.ENABLED, description = "created", createdAt = t3)
        repo.emitChange(MaskedEmailChange.Upserted(updatedM1))
        repo.emitChange(MaskedEmailChange.Upserted(createdM3))
        advanceUntilIdle()

        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)
        assertEquals("after", viewModel.uiState.value.emails.first { it.id == "m1" }.description)
        assertEquals(listOf("m3", "m2", "m1"), viewModel.uiState.value.emails.map { it.id })

        // Now the stale pre-mutation snapshot finishes: confirmed mutations must win.
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("replaying deltas must not trigger an extra getMaskedEmails", 2, repo.getCalls)
        assertEquals(listOf("m3", "m2", "m1"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)
        assertEquals("after", viewModel.uiState.value.emails.first { it.id == "m1" }.description)
    }

    @Test
    fun `stale in-flight list snapshot completing after a destroy keeps the mask removed`() = runTest {
        val m1 = mask("m1", state = EmailState.DELETED, createdAt = t2)
        val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t1)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.beforeGet = {
            if (repo.getCalls == 2) {
                val snapshot = repo.emails
                gate.await()
                repo.emails = snapshot
            }
        }
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()
        assertEquals(2, repo.getCalls)

        repo.destroyMaskedEmail("m1")
        advanceUntilIdle()
        assertEquals(listOf("m2"), viewModel.uiState.value.emails.map { it.id })

        // Stale snapshot still contains m1; confirmed Destroy must win.
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, repo.getCalls)
        assertEquals(listOf("m2"), viewModel.uiState.value.emails.map { it.id })
    }

    @Test
    fun `multiple in-flight mutations replay in order onto a stale snapshot`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED, description = "orig", createdAt = t2)
        val m2 = mask("m2", state = EmailState.ENABLED, description = "orig2", createdAt = t1)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        repo.beforeGet = { if (repo.getCalls == 1) gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle() // init fetch parked on gate with pre-mutation snapshot [m1, m2]
        assertEquals(1, repo.getCalls)

        // Mutate m1 through several states ending in Destroyed, and m2 through two updates.
        repo.emitChange(MaskedEmailChange.Upserted(m1.copy(state = EmailState.DISABLED)))
        repo.emitChange(MaskedEmailChange.Upserted(m1.copy(state = EmailState.DELETED)))
        repo.emitChange(MaskedEmailChange.Destroyed("m1"))
        repo.emitChange(MaskedEmailChange.Upserted(m2.copy(state = EmailState.DISABLED, description = "mid")))
        repo.emitChange(MaskedEmailChange.Upserted(m2.copy(state = EmailState.ENABLED, description = "final")))
        advanceUntilIdle()

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.getCalls)
        assertEquals(listOf("m2"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals("final", viewModel.uiState.value.emails.single().description)
    }

    @Test
    fun `a cold start fetches once even though the screen resumes right after`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        viewModel.refreshIfStale() // the first resume, before the init fetch has even run
        advanceUntilIdle()
        viewModel.refreshIfStale()
        advanceUntilIdle()

        assertEquals(1, repo.getCalls)
    }

    @Test
    fun `resume refreshes again once the last fetch is older than the throttle`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        var now = 1_000_000L
        viewModel.clockMillis = { now }
        // The init fetch already stamped the real clock. Queue one more fetch so the last stamp
        // is the fake clock's, and the throttle below never depends on how long this test took.
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()
        assertEquals("init fetch plus the queued re-run", 2, repo.getCalls)

        now += MaskedEmailListViewModel.STALE_AFTER_MS - 1_000
        viewModel.refreshIfStale()
        advanceUntilIdle()
        assertEquals(2, repo.getCalls)

        now += 2_000
        viewModel.refreshIfStale()
        advanceUntilIdle()
        assertEquals(3, repo.getCalls)
    }

    @Test
    fun `resume retries straight away after a failed fetch`() = runTest {
        val repo = FakeMaskedEmailRepository(failure = IOException("offline"))
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        viewModel.refreshIfStale()
        advanceUntilIdle()

        assertEquals(2, repo.getCalls)
    }

    // --- error mapping -----------------------------------------------------

    @Test
    fun `restoreMask re-enables an archived mask in place without reloading full list`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED))
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.ENABLED, repo.lastUpdateParams?.state)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals("restore must patch in place without calling getMaskedEmails", 1, repo.getCalls)
    }

    @Test
    fun `restoreMask restores the pre-archive state not blindly ENABLED`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED))
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        // The mask was DISABLED before archiving — undo must not re-enable it.
        viewModel.restoreMask("m1", restoreTo = EmailState.DISABLED)
        advanceUntilIdle()

        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }

    @Test
    fun `restoreMask failure surfaces an error instead of silently keeping the mask archived`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED))
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline now")
        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        advanceUntilIdle()

        // Undo appearing to work while the mask stays archived is a silent
        // data-state lie — the failure must reach the UI.
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        // The banner's Retry would reload the list, not redo the undo.
        assertEquals(UiErrorAction.NONE, viewModel.uiState.value.error?.action)
    }

    @Test
    fun `soft refresh with cached data suppresses error`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline now")
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        // Old data stays, no error banner over a working list.
        assertEquals(null, viewModel.uiState.value.error?.message)
        assertEquals(listOf("m1"), viewModel.uiState.value.emails.map { it.id })
    }

    // Device audit: a mask created while the initial / resume fetch was in flight
    // never appeared, because the refresh that should have picked it up was
    // dropped on the floor. It is now remembered and runs once the fetch ends.
    @Test
    fun `a refresh requested while a fetch is in flight runs once after it`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        repo.beforeGet = { if (repo.getCalls == 1) gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle() // init fetch is parked on the gate
        assertEquals(1, repo.getCalls)

        repo.emails = listOf(mask("m1"), mask("created"))
        viewModel.refreshMaskedEmails()
        viewModel.refreshMaskedEmails() // coalesced: still just one re-run
        advanceUntilIdle()
        assertEquals("never two fetches at once", 1, repo.getCalls)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, repo.getCalls)
        assertEquals(listOf("m1", "created").toSet(), viewModel.uiState.value.emails.map { it.id }.toSet())
    }

    // A user-initiated load must still report failure even with data on
    // screen — unlike the silent refresh, the user is waiting on this one.
    @Test
    fun `pull-to-refresh surfaces an error even with cached data`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline now")
        viewModel.loadMaskedEmails()
        advanceUntilIdle()

        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        assertEquals(R.string.error_network, viewModel.uiState.value.inlineError?.message)
        assertEquals(UiErrorAction.RETRY, viewModel.uiState.value.inlineError?.action)
        assertEquals(listOf("m1"), viewModel.uiState.value.emails.map { it.id })
    }

    @Test
    fun `successful background refresh clears an earlier visible refresh error`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline now")
        viewModel.loadMaskedEmails()
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.inlineError?.message)

        repo.failure = null
        repo.emails = listOf(mask("fresh"))
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(null, viewModel.uiState.value.inlineError?.message)
        assertEquals(listOf("fresh"), viewModel.uiState.value.emails.map { it.id })
    }

    // --- mutation errors and refresh feedback -----------------------------

    // A failed toggle / archive / undo has no Retry, so without a dismiss the banner stayed until
    // some later load happened to succeed.
    @Test
    fun `a failed mutation error can be dismissed`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val viewModel = vm(repo)
        advanceUntilIdle()
        repo.failure = IOException("offline now")
        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        viewModel.dismissError()

        assertEquals(null, viewModel.uiState.value.error)
        assertEquals(listOf("m1"), viewModel.uiState.value.emails.map { it.id })
    }

    @Test
    fun `starting the next mutation clears the previous mutation error`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1"), mask("m2")))
        val viewModel = vm(repo)
        advanceUntilIdle()
        repo.failure = IOException("offline now")
        viewModel.toggleMaskState(mask("m1"))
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        repo.failure = null
        viewModel.toggleMaskState(mask("m2"))

        // Straight away, not whenever the follow-up refetch happens to land.
        assertEquals(null, viewModel.uiState.value.error)
        advanceUntilIdle()
        assertEquals(null, viewModel.uiState.value.error)
    }

    // Pull-to-refresh while a silent refresh is in flight is queued; the queued run raised the
    // loading flag only when it started, so the indicator snapped back the moment it appeared.
    @Test
    fun `pull-to-refresh during a silent refresh shows the loading state straight away`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        repo.beforeGet = { if (repo.getCalls == 2) gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()
        viewModel.refreshMaskedEmails()
        advanceUntilIdle() // the silent refresh is parked on the gate
        assertEquals(2, repo.getCalls)
        assertEquals(false, viewModel.uiState.value.isLoading)

        viewModel.loadMaskedEmails()

        assertEquals(true, viewModel.uiState.value.isLoading)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(3, repo.getCalls)
        assertEquals(false, viewModel.uiState.value.isLoading)
    }

    // The Offline banner already says the snapshot is stale; an error banner as well was two
    // banners for one problem.
    @Test
    fun `a manual refresh that fails offline over the cached snapshot adds no error banner`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(cachedAt, viewModel.uiState.value.cachedAt)

        viewModel.loadMaskedEmails()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(null, state.error)
        assertEquals(cachedAt, state.cachedAt)
        assertEquals(false, state.isLoading)
        assertEquals(listOf("cached1"), state.emails.map { it.id })
    }

    @Test
    fun `a refused token during a manual refresh over the cached snapshot still asks to sign in`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = com.fastmask.testutil.failureForStatus(401)
        viewModel.loadMaskedEmails()
        advanceUntilIdle()

        assertEquals(UiErrorAction.REAUTHENTICATE, viewModel.uiState.value.error?.action)
    }

    // --- offline cache (B1) ------------------------------------------------

    private val cachedAt: Instant = Instant.parse("2026-07-24T09:00:00Z")

    /**
     * The commonest reason to open this app is to read back an address you
     * already created. That must not require a connection.
     */
    @Test
    fun `an offline first load falls back to the cached snapshot`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("cached1"), mask("cached2")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("cached1", "cached2"), state.emails.map { it.id }.sorted())
        // Marked stale rather than passed off as current.
        assertEquals(cachedAt, state.cachedAt)
        // No error banner over a usable list.
        assertEquals(null, state.error)
    }

    @Test
    fun `an offline load with no cache still reports the network error`() = runTest {
        val repo = FakeMaskedEmailRepository(failure = IOException("offline"), cached = null)
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        assertEquals(null, viewModel.uiState.value.inlineError?.message)
        assertEquals(null, viewModel.uiState.value.cachedAt)
    }

    @Test
    fun `an empty cache is not treated as a usable snapshot`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(emptyList(), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        assertEquals(null, viewModel.uiState.value.cachedAt)
    }

    /** A later successful fetch must drop the stale marker. */
    @Test
    fun `a successful fetch clears the cached marker`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(cachedAt, viewModel.uiState.value.cachedAt)

        repo.failure = null
        repo.emails = listOf(mask("fresh1"))
        viewModel.loadMaskedEmails()
        advanceUntilIdle()

        assertEquals(listOf("fresh1"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(null, viewModel.uiState.value.cachedAt)
    }

    @Test
    fun `cold start with cached masks surfaces HTTP 401 as inline reauthenticate error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = com.fastmask.testutil.failureForStatus(401),
            cached = CachedMasks(listOf(mask("cached1"), mask("cached2")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("cached1", "cached2"), state.emails.map { it.id }.sorted())
        assertEquals(cachedAt, state.cachedAt)
        assertEquals(R.string.error_auth, state.error?.message)
        assertEquals(UiErrorAction.REAUTHENTICATE, state.error?.action)
        assertEquals(state.error, state.inlineError)
        assertEquals(false, state.isLoading)

        // Dismissing the inline error keeps cachedAt so OfflineBanner still marks the list stale.
        viewModel.dismissError()
        val dismissed = viewModel.uiState.value
        assertEquals(null, dismissed.error)
        assertEquals(null, dismissed.inlineError)
        assertEquals(cachedAt, dismissed.cachedAt)
        assertEquals(listOf("cached1", "cached2"), dismissed.emails.map { it.id }.sorted())
    }

    @Test
    fun `cold start with cached masks surfaces HTTP 403 missing scope as inline reauthenticate error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = com.fastmask.testutil.failureForStatus(403),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("cached1"), state.emails.map { it.id })
        assertEquals(cachedAt, state.cachedAt)
        assertEquals(R.string.error_auth, state.error?.message)
        assertEquals(UiErrorAction.REAUTHENTICATE, state.error?.action)
        assertEquals(state.error, state.inlineError)
        assertEquals(false, state.isLoading)
    }

    @Test
    fun `cold start with cached masks surfaces HTTP 500 server error as inline retryable error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = com.fastmask.testutil.failureForStatus(500),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("cached1"), state.emails.map { it.id })
        assertEquals(cachedAt, state.cachedAt)
        assertEquals(R.string.error_server, state.error?.message)
        assertEquals(UiErrorAction.RETRY, state.error?.action)
        assertEquals(state.error, state.inlineError)
        assertEquals(false, state.isLoading)
    }

    @Test
    fun `cold start with cached masks falls back to offline banner without inline error on IOException`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("cached1"), state.emails.map { it.id })
        assertEquals(cachedAt, state.cachedAt)
        assertEquals(null, state.error)
        assertEquals(null, state.inlineError)
        assertEquals(false, state.isLoading)
    }

    @Test
    fun `cold start with cached masks transitions out of loading mode before initial sync completes`() = runTest {
        val fetchGate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("fresh1")),
            cached = CachedMasks(listOf(mask("cached1"), mask("cached2")), cachedAt),
        )
        repo.beforeGet = { fetchGate.await() }
        val viewModel = vm(repo)
        runCurrent()

        val duringSync = viewModel.uiState.value
        assertEquals(ListContentMode.LIST, duringSync.contentMode())
        assertEquals(listOf("cached1", "cached2"), duringSync.emails.map { it.id }.sorted())
        assertEquals(listOf("cached1", "cached2"), duringSync.filteredEmails.map { it.id }.sorted())
        assertEquals(true, duringSync.isLoading)
        assertEquals(null, duringSync.cachedAt)
        assertEquals(null, duringSync.error)

        fetchGate.complete(Unit)
        advanceUntilIdle()

        val afterSync = viewModel.uiState.value
        assertEquals(ListContentMode.LIST, afterSync.contentMode())
        assertEquals(listOf("fresh1"), afterSync.emails.map { it.id })
        assertEquals(listOf("fresh1"), afterSync.filteredEmails.map { it.id })
        assertEquals(false, afterSync.isLoading)
        assertEquals(null, afterSync.cachedAt)
        assertEquals(null, afterSync.error)
    }

    /** With masks already on screen a background failure changes nothing. */
    @Test
    fun `a silent refresh failure does not swap good data for the cache`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("live1")),
            cached = CachedMasks(listOf(mask("cached1")), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline now")
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(listOf("live1"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(null, viewModel.uiState.value.cachedAt)
    }

    // --- state continuity (fold / unfold / process death) -----------------

    @Test
    fun `search query and filter survive recreation via SavedStateHandle`() = runTest {
        val handle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "GitHub"),
                mask("m2", state = EmailState.DISABLED, description = "GitHub old"),
            ),
        )
        val first = vm(repo, handle)
        advanceUntilIdle()
        first.onSearchQueryChange("github")
        first.onFilterChange(EmailFilter.DISABLED)

        val restored = vm(repo, handle)
        advanceUntilIdle()

        assertEquals("github", restored.searchQuery.value)
        assertEquals(EmailFilter.DISABLED, restored.uiState.value.selectedFilter)
        assertEquals(listOf("m2"), restored.uiState.value.filteredEmails.map { it.id })
    }

    // --- multi-select and bulk actions ------------------------------------

    @Test
    fun `selection mode enters toggles selects all visible and exits cleanly`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "shop"),
                mask("m2", state = EmailState.DISABLED, description = "shop"),
                mask("m3", state = EmailState.ENABLED, description = "bank"),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onSearchQueryChange("shop")
        advanceUntilIdle()
        viewModel.enterSelectionMode("m1")
        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertEquals(setOf("m1"), viewModel.uiState.value.selectedIds)

        viewModel.toggleSelectAllVisible()
        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.selectedIds)
        assertTrue(viewModel.uiState.value.allVisibleSelected)

        viewModel.toggleSelectAllVisible()
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())
        assertFalse(viewModel.uiState.value.allVisibleSelected)

        viewModel.toggleSelection("m2")
        assertEquals(setOf("m2"), viewModel.uiState.value.selectedIds)

        viewModel.exitSelectionMode()
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())
    }

    @Test
    fun `refresh prunes selected ids that are no longer present`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1"), mask("m2")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.selectedIds)

        repo.emails = listOf(mask("m1"))
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(setOf("m1"), viewModel.uiState.value.selectedIds)
    }

    @Test
    fun `bulk disable and enable update only eligible masks in one batch and exit selection`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("active1", state = EmailState.ENABLED),
                mask("pending1", state = EmailState.PENDING),
                mask("off1", state = EmailState.DISABLED),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("active1")
        viewModel.toggleSelection("pending1")
        viewModel.toggleSelection("off1")
        viewModel.bulkDisableSelected()
        advanceUntilIdle()

        assertEquals(1, repo.batchUpdateCalls)
        assertEquals(
            mapOf(
                "active1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "pending1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())

        viewModel.enterSelectionMode("off1")
        viewModel.bulkEnableSelected()
        advanceUntilIdle()

        assertEquals(2, repo.batchUpdateCalls)
        assertEquals(
            mapOf("off1" to UpdateMaskedEmailParams(state = EmailState.ENABLED)),
            repo.lastBatchUpdates,
        )
    }

    @Test
    fun `bulk archive emits exact prior states and restoreMasks restores each mask`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.PENDING),
                mask("m3", state = EmailState.DISABLED),
                mask("m4", state = EmailState.DELETED),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collector = launch { viewModel.events.collect { events += it } }

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.toggleSelection("m3")
        viewModel.toggleSelection("m4")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()

        assertEquals(1, repo.batchArchiveCalls)
        assertEquals(setOf("m1", "m2", "m3"), repo.lastBatchArchiveIds?.toSet())
        val archivedEvent = events.filterIsInstance<MaskedEmailListEvent.MasksBulkArchived>().single()
        assertEquals(
            mapOf(
                "m1" to EmailState.ENABLED,
                "m2" to EmailState.PENDING,
                "m3" to EmailState.DISABLED,
            ),
            archivedEvent.previousStates,
        )

        viewModel.restoreMasks(archivedEvent.previousStates)
        advanceUntilIdle()

        assertEquals(1, repo.batchUpdateCalls)
        assertEquals(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.ENABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.PENDING),
                "m3" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
            repo.lastBatchUpdates,
        )
        collector.cancel()
    }

    @Test
    fun `partial bulk failure keeps failed ids selected and shows inline error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
                mask("m3", state = EmailState.ENABLED),
            ),
        )
        repo.batchResult = Result.success(
            BatchMutationResult(succeededIds = setOf("m1", "m3"), failedIds = setOf("m2")),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.toggleSelection("m3")
        viewModel.bulkDisableSelected()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertEquals(setOf("m2"), viewModel.uiState.value.selectedIds)
        assertEquals(R.string.list_bulk_partial_error, viewModel.uiState.value.inlineError?.message)
        assertEquals(listOf(1), viewModel.uiState.value.inlineError?.formatArgs)
    }

    @Test
    fun `bulk actions while viewing offline cached snapshot report network error without mutating`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("m1", state = EmailState.ENABLED)), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.bulkDisableSelected()
        advanceUntilIdle()

        assertEquals(0, repo.batchUpdateCalls)
        assertEquals(R.string.error_network, viewModel.uiState.value.inlineError?.message)
    }

    @Test
    fun `exiting selection during bulk work does not leak failed ids into the next selection`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
                mask("m3", state = EmailState.ENABLED),
            ),
        )
        repo.beforeBatchUpdate = { gate.await() }
        repo.batchResult = Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isBulkUpdating)

        // User exits selection mode (e.g. via system Back) before the bulk request finishes.
        viewModel.exitSelectionMode()
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())

        // Partial response lands after selection was exited.
        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isBulkUpdating)
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())
        assertEquals(R.string.list_bulk_partial_error, viewModel.uiState.value.inlineError?.message)

        // Next long-press must start a clean selection containing only the newly chosen mask.
        viewModel.enterSelectionMode("m3")
        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertEquals(setOf("m3"), viewModel.uiState.value.selectedIds)

        repo.beforeBatchUpdate = null
        repo.batchResult = null
        viewModel.bulkDisableSelected()
        advanceUntilIdle()
        assertEquals(mapOf("m3" to UpdateMaskedEmailParams(state = EmailState.DISABLED)), repo.lastBatchUpdates)
    }

    @Test
    fun `starting a new selection before an in-flight bulk result lands preserves the new selection`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
                mask("m3", state = EmailState.ENABLED),
            ),
        )
        repo.beforeBatchUpdate = { gate.await() }
        repo.batchResult = Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkDisableSelected()
        advanceUntilIdle()

        // Exit and immediately begin a brand-new selection while the first request is still running.
        viewModel.exitSelectionMode()
        viewModel.enterSelectionMode("m3")
        assertEquals(setOf("m3"), viewModel.uiState.value.selectedIds)

        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertEquals(setOf("m3"), viewModel.uiState.value.selectedIds)
        assertEquals(R.string.list_bulk_partial_error, viewModel.uiState.value.inlineError?.message)
    }

    @Test
    fun `changing filter or search prunes hidden selected ids and prevents mutating hidden masks`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "shop"),
                mask("m2", state = EmailState.DISABLED, description = "shop"),
                mask("m3", state = EmailState.ENABLED, description = "bank"),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.toggleSelection("m3")
        assertEquals(setOf("m1", "m2", "m3"), viewModel.uiState.value.selectedIds)

        // Switching to Enabled filter prunes disabled mask m2.
        viewModel.onFilterChange(EmailFilter.ENABLED)
        advanceUntilIdle()
        assertEquals(setOf("m1", "m3"), viewModel.uiState.value.selectedIds)
        assertEquals(listOf("m1", "m3"), viewModel.uiState.value.selectedEmails.map { it.id })
        assertFalse(viewModel.uiState.value.canBulkEnable)

        // Narrowing by search query prunes m3 so only visible m1 is mutated.
        viewModel.onSearchQueryChange("shop")
        advanceUntilIdle()
        assertEquals(setOf("m1"), viewModel.uiState.value.selectedIds)

        viewModel.bulkDisableSelected()
        advanceUntilIdle()
        assertEquals(1, repo.batchUpdateCalls)
        assertEquals(
            mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED)),
            repo.lastBatchUpdates,
        )

        // Search with zero matches clears selection cleanly without crashing.
        viewModel.onFilterChange(EmailFilter.ALL)
        viewModel.onSearchQueryChange("")
        advanceUntilIdle()
        viewModel.enterSelectionMode("m3")
        assertEquals(setOf("m3"), viewModel.uiState.value.selectedIds)

        viewModel.onSearchQueryChange("no-such-mask")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())
        assertTrue(viewModel.uiState.value.selectedEmails.isEmpty())
    }

    @Test
    fun `enterSelectionMode and toggleSelection ignore masks hidden by active filters`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.DISABLED),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onFilterChange(EmailFilter.ENABLED)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m2")
        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())

        viewModel.toggleSelection("m2")
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())

        viewModel.toggleSelection("m1")
        assertEquals(setOf("m1"), viewModel.uiState.value.selectedIds)
    }

    @Test
    fun `bulk enable and disable emit MasksBulkStateUpdated with exact prior states including partial failures`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.PENDING),
                mask("m3", state = EmailState.DISABLED),
                mask("m4", state = EmailState.DELETED),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collector = launch { viewModel.events.collect { events += it } }

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkDisableSelected()
        advanceUntilIdle()

        val disabledEvent = events.filterIsInstance<MaskedEmailListEvent.MasksBulkStateUpdated>().single()
        assertEquals(EmailState.DISABLED, disabledEvent.targetState)
        assertEquals(
            mapOf("m1" to EmailState.ENABLED, "m2" to EmailState.PENDING),
            disabledEvent.previousStates,
        )

        // Partial failure during bulk enable still emits undo for succeededIds and keeps failedIds selected.
        repo.batchResult = Result.success(
            BatchMutationResult(succeededIds = setOf("m3"), failedIds = setOf("m4")),
        )
        viewModel.enterSelectionMode("m3")
        viewModel.toggleSelection("m4")
        viewModel.bulkEnableSelected()
        advanceUntilIdle()

        val enabledEvent = events.filterIsInstance<MaskedEmailListEvent.MasksBulkStateUpdated>().last()
        assertEquals(EmailState.ENABLED, enabledEvent.targetState)
        assertEquals(mapOf("m3" to EmailState.DISABLED), enabledEvent.previousStates)
        assertTrue(viewModel.uiState.value.isSelectionMode)
        assertEquals(setOf("m4"), viewModel.uiState.value.selectedIds)
        assertEquals(R.string.list_bulk_partial_error, viewModel.uiState.value.inlineError?.message)
        collector.cancel()
    }

    @Test
    fun `restoreMasks while offline reports network error without mutating`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("m1", state = EmailState.DISABLED)), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.restoreMasks(mapOf("m1" to EmailState.ENABLED))
        advanceUntilIdle()

        assertEquals(0, repo.batchUpdateCalls)
        assertEquals(R.string.error_network, viewModel.uiState.value.inlineError?.message)
    }

    @Test
    fun `bulk archive while viewing offline cached snapshot reports network error without mutating`() = runTest {
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(listOf(mask("m1", state = EmailState.ENABLED)), cachedAt),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()

        assertEquals(0, repo.batchArchiveCalls)
        assertEquals(R.string.error_network, viewModel.uiState.value.inlineError?.message)
    }

    @Test
    fun `bulk archive is ignored while another bulk mutation is already running`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        repo.beforeBatchUpdate = { gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isBulkUpdating)
        assertEquals(1, repo.batchArchiveCalls)

        viewModel.bulkArchiveSelected()
        advanceUntilIdle()
        assertEquals(1, repo.batchArchiveCalls)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isBulkUpdating)
    }

    @Test
    fun `bulk archive total failure maps to delete error without emitting archived event`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED)),
        )
        repo.batchResult = Result.failure(IllegalStateException("server rejected archive"))
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collector = launch { viewModel.events.collect { events += it } }

        viewModel.enterSelectionMode("m1")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()

        assertEquals(1, repo.batchArchiveCalls)
        assertFalse(viewModel.uiState.value.isBulkUpdating)
        assertEquals(R.string.email_detail_error_delete, viewModel.uiState.value.inlineError?.message)
        assertEquals(UiErrorAction.NONE, viewModel.uiState.value.inlineError?.action)
        assertTrue(events.filterIsInstance<MaskedEmailListEvent.MasksBulkArchived>().isEmpty())
        collector.cancel()
    }
    // --- persisted sort ---------------------------------------------------

    @Test
    fun `changing sort field and direction reorders in memory and persists without network calls`() = runTest {
        val sortSetting = FakeMaskSortSetting()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", email = "zebra@fastmail.com", forDomain = "zebra.com", createdAt = t3),
                mask("m2", email = "alpha@fastmail.com", forDomain = "alpha.com", createdAt = t1),
                mask("m3", email = "mid@fastmail.com", forDomain = null, createdAt = t2),
            ),
        )
        val viewModel = vm(repo, sortSetting = sortSetting)
        advanceUntilIdle()
        assertEquals(1, repo.getCalls)

        viewModel.onSortFieldChange(MaskSortField.SITE_DOMAIN)
        advanceUntilIdle()

        assertEquals(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING), viewModel.uiState.value.sort)
        assertEquals(listOf("m2", "m1", "m3"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertEquals(listOf(MaskSort(MaskSortField.SITE_DOMAIN, SortDirection.ASCENDING)), sortSetting.setCalls)
        assertEquals("sorting must not refetch from JMAP", 1, repo.getCalls)

        viewModel.onSortDirectionChange(SortDirection.DESCENDING)
        advanceUntilIdle()

        assertEquals(listOf("m1", "m2", "m3"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertEquals(1, repo.getCalls)
    }

    @Test
    fun `persisted sort is restored on startup in both online and offline cached modes`() = runTest {
        val persisted = MaskSort(MaskSortField.CREATED_AT, SortDirection.ASCENDING)
        val sortSetting = FakeMaskSortSetting(initial = persisted)
        val repo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(
                masks = listOf(
                    mask("newest", createdAt = t3),
                    mask("oldest", createdAt = t1),
                    mask("middle", createdAt = t2),
                ),
                cachedAt = cachedAt,
            ),
        )
        val viewModel = vm(repo, sortSetting = sortSetting)
        advanceUntilIdle()

        assertEquals(persisted, viewModel.uiState.value.sort)
        assertEquals(listOf("oldest", "middle", "newest"), viewModel.uiState.value.filteredEmails.map { it.id })
    }

    // --- debouncing, immediate clear, reference reuse, and minute ticks ----

    @Test
    fun `search query updates synchronously while filtering debounces and clearing is immediate`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", description = "GitHub"),
                mask("m2", description = "GitLab"),
                mask("m3", description = "Stripe"),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onSearchQueryChange("g")
        assertEquals("g", viewModel.searchQuery.value)
        // Still pending debounce: appliedSearchQuery stays blank so TalkBack does not flash stale counts.
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(3, viewModel.uiState.value.filteredEmails.size)

        advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)

        viewModel.onSearchQueryChange("github")
        advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals("github", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(listOf("m1"), viewModel.uiState.value.filteredEmails.map { it.id })

        // Clearing emits immediately without waiting for debounce.
        viewModel.onSearchQueryChange("")
        runCurrent()
        assertEquals("", viewModel.searchQuery.value)
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(3, viewModel.uiState.value.filteredEmails.size)
    }

    @Test
    fun `filterCounts scope to applied search query while activeCount stays account-wide`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("active1", state = EmailState.ENABLED, description = "GitHub"),
                mask("active2", state = EmailState.PENDING, description = "Bank alert"),
                mask("archived", state = EmailState.DELETED, description = "Old bank"),
            ),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.activeCount)
        assertEquals(3, viewModel.uiState.value.filterCounts[EmailFilter.ALL])
        assertEquals(2, viewModel.uiState.value.filterCounts[EmailFilter.ENABLED])
        assertEquals(1, viewModel.uiState.value.filterCounts[EmailFilter.DELETED])

        viewModel.onSearchQueryChange("bank")
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.activeCount)
        assertEquals(2, viewModel.uiState.value.filterCounts[EmailFilter.ALL])
        assertEquals(1, viewModel.uiState.value.filterCounts[EmailFilter.ENABLED])
        assertEquals(0, viewModel.uiState.value.filterCounts[EmailFilter.DISABLED])
        assertEquals(1, viewModel.uiState.value.filterCounts[EmailFilter.DELETED])

        viewModel.onSearchQueryChange("")
        runCurrent()

        assertEquals(2, viewModel.uiState.value.activeCount)
        assertEquals(3, viewModel.uiState.value.filterCounts[EmailFilter.ALL])
        assertEquals(2, viewModel.uiState.value.filterCounts[EmailFilter.ENABLED])
    }

    @Test
    fun `unrelated state mutations reuse filteredEmails sections and filterCounts references`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "Alpha"),
                mask("m2", state = EmailState.DISABLED, description = "Beta"),
            ),
        )
        repo.beforeGet = { if (repo.getCalls == 2) gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        val initial = viewModel.uiState.value
        val initialFiltered = initial.filteredEmails
        val initialSections = initial.sections
        val initialCounts = initial.filterCounts

        // 1. isLoading toggle via pull-to-refresh
        viewModel.loadMaskedEmails()
        runCurrent()
        assertEquals(true, viewModel.uiState.value.isLoading)
        assertSame(initialFiltered, viewModel.uiState.value.filteredEmails)
        assertSame(initialSections, viewModel.uiState.value.sections)
        assertSame(initialCounts, viewModel.uiState.value.filterCounts)

        // 2. error mutation + dismissError
        repo.failure = IOException("offline")
        viewModel.toggleMaskState(mask("m1"))
        runCurrent()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        assertSame(initialFiltered, viewModel.uiState.value.filteredEmails)
        assertSame(initialSections, viewModel.uiState.value.sections)
        assertSame(initialCounts, viewModel.uiState.value.filterCounts)

        viewModel.dismissError()
        assertSame(initialFiltered, viewModel.uiState.value.filteredEmails)
        assertSame(initialSections, viewModel.uiState.value.sections)
        assertSame(initialCounts, viewModel.uiState.value.filterCounts)

        // 3. Direct copy for cachedAt and isCreatingRandom
        val copied = initial.copy(cachedAt = cachedAt, isCreatingRandom = true)
        assertSame(initialFiltered, copied.filteredEmails)
        assertSame(initialSections, copied.sections)
        assertSame(initialCounts, copied.filterCounts)

        repo.failure = null
        gate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `minute-aligned clock tick regroups sections while uiState is collected`() = runTest {
        var nowMs = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()
        val maskNearBoundary = mask(
            "boundary",
            // 23 hours 59 minutes 30 seconds before 12:00:00Z -> TODAY at 12:00:00Z, THIS_WEEK at 12:01:00Z.
            createdAt = Instant.ofEpochMilli(nowMs).minusSeconds(24 * 3_600L - 30L),
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(maskNearBoundary))
        val viewModel = vm(repo)
        viewModel.clockMillis = { nowMs }
        // Trigger a refresh so the initial minute tick uses our fake clock.
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        val collector = backgroundScope.launch { viewModel.uiState.collect() }
        runCurrent()
        assertEquals(listOf(MaskTimeSection.TODAY.titleRes), viewModel.uiState.value.sections.map { it.titleRes })

        nowMs += MaskedEmailListViewModel.MINUTE_MS
        advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
        runCurrent()

        assertEquals(listOf(MaskTimeSection.THIS_WEEK.titleRes), viewModel.uiState.value.sections.map { it.titleRes })
        collector.cancel()
    }

    // --- local pinned masks ------------------------------------------------

    @Test
    fun `togglePin updates pinnedIds filter counts and leading Pinned section`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, createdAt = t3),
                mask("m2", state = EmailState.DISABLED, createdAt = t2),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = vm(repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        assertEquals(0, viewModel.uiState.value.filterCounts[EmailFilter.PINNED])

        viewModel.togglePin(mask("m2", state = EmailState.DISABLED, createdAt = t2))
        advanceUntilIdle()

        assertEquals(setOf("m2"), viewModel.uiState.value.pinnedIds)
        assertEquals(1, viewModel.uiState.value.filterCounts[EmailFilter.PINNED])
        assertEquals(R.string.list_section_pinned, viewModel.uiState.value.sections.first().titleRes)
        assertEquals(listOf("m2"), viewModel.uiState.value.sections.first().items.map { it.id })

        viewModel.togglePin(mask("m2", state = EmailState.DISABLED, createdAt = t2))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.pinnedIds.isEmpty())
        assertEquals(0, viewModel.uiState.value.filterCounts[EmailFilter.PINNED])
    }

    @Test
    fun `togglePin succeeds offline when showing cached masks without network error`() = runTest {
        val cachedMask = mask("m1", state = EmailState.ENABLED, createdAt = t1)
        val repo = FakeMaskedEmailRepository(
            emails = listOf(cachedMask),
            cached = CachedMasks(masks = listOf(cachedMask), cachedAt = t1),
            failure = IOException("offline"),
        )
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = vm(repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.cachedAt != null)
        viewModel.dismissError()

        viewModel.togglePin(cachedMask)
        advanceUntilIdle()

        assertEquals(setOf("m1"), viewModel.uiState.value.pinnedIds)
        assertEquals(null, viewModel.uiState.value.error)
    }

    @Test
    fun `live refresh prunes stale pinned IDs while cached seed preserves them`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1)
        val repo = FakeMaskedEmailRepository(
            emails = listOf(m1),
            cached = CachedMasks(masks = listOf(m1), cachedAt = t1),
            failure = IOException("offline"),
        )
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "stale"))
        val viewModel = vm(repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        // Cached load only (network failed): must NOT prune "stale" yet.
        assertEquals(setOf("m1", "stale"), pinnedRepo.pinnedIds.value)

        // Now go online and refresh: live refresh prunes "stale".
        repo.failure = null
        viewModel.refreshMaskedEmails()
        advanceUntilIdle()

        assertEquals(setOf("m1"), pinnedRepo.pinnedIds.value)
        assertEquals(setOf("m1"), viewModel.uiState.value.pinnedIds)
    }

    @Test
    fun `pinned filter combines with search and excludes deleted masks`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", description = "Bank", state = EmailState.ENABLED, createdAt = t3),
                mask("m2", description = "Shop", state = EmailState.DISABLED, createdAt = t2),
                mask("m3", description = "Bank archived", state = EmailState.DELETED, createdAt = t1),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "m2", "m3"))
        val viewModel = vm(repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.filterCounts[EmailFilter.PINNED])

        viewModel.onFilterChange(EmailFilter.PINNED)
        advanceUntilIdle()
        assertEquals(listOf("m1", "m2"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertTrue(viewModel.uiState.value.sections.none { it.titleRes == R.string.list_section_pinned })

        viewModel.onSearchQueryChange("bank")
        advanceUntilIdle()
        assertEquals(listOf("m1"), viewModel.uiState.value.filteredEmails.map { it.id })
    }

    @Test
    fun `destroyed mask delta prunes its pinned ID`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED, createdAt = t1)),
        )
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        repo.destroyMaskedEmail("m1")
        advanceUntilIdle()

        assertTrue(pinnedRepo.pinnedIds.value.isEmpty())
    }

    // --- per-row pending state, duplicate guards, and single-row undo ------

    @Test
    fun `toggleMaskState tracks pending ID ignores duplicates and emits MaskStateUpdated on success`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.DISABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        repo.beforeUpdate = {
            if (repo.lastUpdateId == "m1") gate.await()
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.toggleMaskState(m1)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()
        assertEquals(1, repo.updateCalls)

        // Duplicate trigger for the same mask is ignored while in flight.
        viewModel.toggleMaskState(m1)
        runCurrent()
        assertEquals("duplicate trigger must not send overlapping request", 1, repo.updateCalls)
        assertTrue(events.isEmpty())

        // A different mask can still toggle concurrently.
        viewModel.toggleMaskState(m2)
        runCurrent()
        assertEquals(2, repo.updateCalls)
        assertFalse("m2" in viewModel.uiState.value.pendingMutationIds)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        assertEquals(
            listOf(
                MaskedEmailListEvent.MaskStateUpdated(
                    id = "m2",
                    targetState = EmailState.ENABLED,
                    previousState = EmailState.DISABLED,
                ),
            ),
            events,
        )

        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(
            MaskedEmailListEvent.MaskStateUpdated(
                id = "m1",
                targetState = EmailState.DISABLED,
                previousState = EmailState.ENABLED,
            ),
            events.last(),
        )
        collectJob.cancel()
    }

    @Test
    fun `toggleMaskState preserves PENDING previousState for undo`() = runTest {
        val pendingMask = mask("m1", state = EmailState.PENDING)
        val repo = FakeMaskedEmailRepository(emails = listOf(pendingMask))
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.toggleMaskState(pendingMask)
        advanceUntilIdle()

        assertEquals(
            listOf(
                MaskedEmailListEvent.MaskStateUpdated(
                    id = "m1",
                    targetState = EmailState.DISABLED,
                    previousState = EmailState.PENDING,
                ),
            ),
            events,
        )
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `toggleMaskState clears pendingMutationIds on failure without emitting MaskStateUpdated`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        repo.beforeUpdate = { gate.await() }
        repo.failure = IOException("offline")
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        viewModel.toggleMaskState(m1)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()

        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertTrue(events.isEmpty())
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        collectJob.cancel()
    }

    @Test
    fun `toggleMaskState clears pendingMutationIds when coroutine is cancelled`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        repo.beforeUpdate = { throw kotlinx.coroutines.CancellationException("cancelled") }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.toggleMaskState(m1)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
    }

    @Test
    fun `restoreMask tracks pendingMutationIds guards duplicates and clears on completion or failure`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DISABLED)))
        repo.beforeUpdate = { gate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()
        assertEquals(1, repo.updateCalls)

        // Duplicate restoreMask or toggleMaskState for the same mask is ignored while restore is in flight.
        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        viewModel.toggleMaskState(mask("m1", state = EmailState.DISABLED))
        runCurrent()
        assertEquals(1, repo.updateCalls)

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)

        // Failure also clears pendingMutationIds in finally and surfaces error.
        repo.beforeUpdate = null
        repo.failure = IOException("offline")
        viewModel.restoreMask("m1", restoreTo = EmailState.DISABLED)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
    }

    @Test
    fun `restoreMask tapped while a pending second toggle fails runs after failure and restores previous state`() = runTest {
        val secondToggleGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val queuedRestoreGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        // First toggle succeeds: ENABLED -> DISABLED, producing Undo to ENABLED.
        viewModel.toggleMaskState(m1)
        advanceUntilIdle()
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(1, events.size)

        // Second toggle starts on the now-DISABLED mask, parks on secondToggleGate, and will fail.
        val disabledM1 = viewModel.uiState.value.emails.single()
        repo.beforeUpdate = {
            when (repo.updateCalls) {
                2 -> {
                    secondToggleGate.await()
                    repo.failure = IOException("second toggle failed")
                }
                3 -> {
                    repo.failure = null
                    queuedRestoreGate.await()
                }
            }
        }
        viewModel.toggleMaskState(disabledM1)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()
        assertEquals(2, repo.updateCalls)

        // User taps Undo from the first snackbar while the second toggle is still in flight.
        viewModel.restoreMask("m1", restoreTo = EmailState.ENABLED)
        runCurrent()
        assertEquals("queued restore waits for in-flight toggle to finish", 2, repo.updateCalls)

        // Second toggle fails: queued restore must take over without releasing pending state.
        secondToggleGate.complete(Unit)
        runCurrent()
        assertEquals("queued restore executes after failed second toggle", 3, repo.updateCalls)
        assertTrue("m1 stays pending while queued restore runs", "m1" in viewModel.uiState.value.pendingMutationIds)

        // Queued restore succeeds: mask is restored to ENABLED with no stale error or extra event.
        queuedRestoreGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(null, viewModel.uiState.value.error)
        assertEquals(1, events.size)
        collectJob.cancel()
    }

    @Test
    fun `restoreMask tapped while a pending second toggle succeeds avoids redundant write when states match and restores when they differ`() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val pendingM1 = mask("m1", state = EmailState.PENDING)
        val repo = FakeMaskedEmailRepository(emails = listOf(pendingM1))
        val viewModel = vm(repo)
        advanceUntilIdle()

        // First toggle: PENDING -> DISABLED.
        viewModel.toggleMaskState(pendingM1)
        advanceUntilIdle()
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.single().state)

        // Second toggle: DISABLED -> ENABLED (succeeds), while Undo wants PENDING (differs from ENABLED).
        val disabledM1 = viewModel.uiState.value.emails.single()
        repo.beforeUpdate = {
            if (repo.updateCalls == 2) gate.await()
        }
        viewModel.toggleMaskState(disabledM1)
        runCurrent()
        assertEquals(2, repo.updateCalls)

        viewModel.restoreMask("m1", restoreTo = EmailState.PENDING)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(3, repo.updateCalls)
        assertEquals(EmailState.PENDING, viewModel.uiState.value.emails.single().state)
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
    }

    @Test
    fun `delayed toggle cannot race or overwrite a subsequent archive for the same mask`() = runTest {
        val toggleGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val archiveGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        repo.beforeUpdate = { toggleGate.await() }
        repo.beforeArchive = { archiveGate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        // Start a delayed toggle; archive for the same ID must be rejected while toggle is pending.
        viewModel.toggleMaskState(m1)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()
        assertEquals(1, repo.updateCalls)

        viewModel.archiveMask(m1)
        runCurrent()
        assertEquals("archive must not start while toggle is pending", 0, repo.archiveCalls)
        assertTrue(events.isEmpty())

        // Delayed toggle finishes cleanly.
        toggleGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(
            listOf(
                MaskedEmailListEvent.MaskStateUpdated(
                    id = "m1",
                    targetState = EmailState.DISABLED,
                    previousState = EmailState.ENABLED,
                ),
            ),
            events,
        )

        // Now archive starts; toggle and duplicate archive for the same ID must be blocked while archive is pending.
        val disabledM1 = viewModel.uiState.value.emails.single()
        viewModel.archiveMask(disabledM1)
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)
        runCurrent()
        assertEquals(1, repo.archiveCalls)

        viewModel.toggleMaskState(disabledM1)
        viewModel.archiveMask(disabledM1)
        runCurrent()
        assertEquals("toggle must not race an in-flight archive", 1, repo.updateCalls)
        assertEquals("duplicate archive must be ignored while pending", 1, repo.archiveCalls)

        archiveGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(EmailState.DELETED, viewModel.uiState.value.emails.single().state)
        assertEquals(
            MaskedEmailListEvent.MaskArchived(id = "m1", previousState = EmailState.DISABLED),
            events.last(),
        )
        collectJob.cancel()
    }

    @Test
    fun `archiveMask clears pendingMutationIds on failure and cancellation`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val viewModel = vm(repo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = launch { viewModel.events.collect { events += it } }

        repo.failure = IOException("offline")
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertTrue(events.isEmpty())
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        repo.failure = null
        repo.beforeArchive = { throw kotlinx.coroutines.CancellationException("cancelled") }
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertTrue(events.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun `bulk mutations respect pendingMutationIds and lock target ids against single-row mutations`() = runTest {
        val toggleGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val batchGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        repo.beforeUpdate = { toggleGate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        // While m1 has a pending single-row toggle, bulk actions targeting m1 are disabled and blocked.
        viewModel.toggleMaskState(m1)
        runCurrent()
        assertTrue("m1" in viewModel.uiState.value.pendingMutationIds)

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        assertFalse(viewModel.uiState.value.canBulkDisable)
        assertFalse(viewModel.uiState.value.canBulkArchive)

        viewModel.bulkDisableSelected()
        viewModel.bulkArchiveSelected()
        runCurrent()
        assertEquals(0, repo.batchUpdateCalls)
        assertEquals(0, repo.batchArchiveCalls)

        toggleGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertTrue(viewModel.uiState.value.canBulkArchive)

        // Start a bulk archive on {m1, m2}, then exit selection mode while it is still in flight.
        repo.beforeUpdate = null
        repo.beforeBatchUpdate = { batchGate.await() }
        viewModel.bulkArchiveSelected()
        runCurrent()
        assertEquals(1, repo.batchArchiveCalls)
        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.pendingMutationIds)

        viewModel.exitSelectionMode()
        assertFalse(viewModel.uiState.value.isSelectionMode)

        // Single-row toggle and archive for masks locked by the in-flight bulk mutation are blocked.
        viewModel.toggleMaskState(viewModel.uiState.value.emails.first { it.id == "m1" })
        viewModel.archiveMask(viewModel.uiState.value.emails.first { it.id == "m2" })
        runCurrent()
        assertEquals("single-row toggle must not race in-flight bulk archive", 1, repo.updateCalls)
        assertEquals("single-row archive must not race in-flight bulk archive", 0, repo.archiveCalls)

        batchGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
    }

    @Test
    fun `restoreMasks acquires pending locks for idle ids and queues pending ids without overlapping`() = runTest {
        val toggleGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val batchGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        repo.beforeUpdate = {
            if (repo.updateCalls == 1) toggleGate.await()
        }
        repo.beforeBatchUpdate = { batchGate.await() }
        val viewModel = vm(repo)
        advanceUntilIdle()

        // m1 has an in-flight toggle (ENABLED -> DISABLED).
        viewModel.toggleMaskState(m1)
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Bulk restore targets both m1 (pending) and m2 (idle).
        viewModel.restoreMasks(mapOf("m1" to EmailState.ENABLED, "m2" to EmailState.DISABLED))
        runCurrent()

        assertEquals(1, repo.batchUpdateCalls)
        assertEquals(
            mapOf("m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED)),
            repo.lastBatchUpdates,
        )
        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.pendingMutationIds)

        // While bulk restore is in flight for m2, single-row archive on m2 is blocked.
        viewModel.archiveMask(m2)
        runCurrent()
        assertEquals(0, repo.archiveCalls)

        // Finishing the batch releases m2; finishing m1's toggle hands off to m1's queued restore.
        batchGate.complete(Unit)
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        toggleGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, repo.updateCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
    }

    // --- concurrent derivation handoff (monotonic version tokens) ----------

    @Test
    fun `concurrent Upserted during async derivation clears isLoading and keeps subsequent refreshes unblocked`() = runTest {
        val m1 = mask("m1", description = "Initial", createdAt = t1, lastMessageAt = t1)
        val m2 = mask("m2", description = "Concurrent", createdAt = t2, lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val derivationScheduler = TestCoroutineScheduler()
        val derivationDispatcher = StandardTestDispatcher(derivationScheduler)
        var nowMs = 1_000_000L
        var clockCalls = 0
        val viewModel = vm(repo, defaultDispatcher = derivationDispatcher)
        viewModel.clockMillis = {
            clockCalls++
            nowMs
        }

        fun drainAll() {
            repeat(20) {
                derivationScheduler.advanceUntilIdle()
                advanceUntilIdle()
            }
        }

        // Advance fetch through getMaskedEmails -> mostRecentFirst -> _emailsFlow = v1,
        // pausing before ListDerivationPipeline finishes deriving v1 on derivationDispatcher.
        runCurrent()
        derivationScheduler.runCurrent() // completes rawEmails.mostRecentFirst()
        runCurrent() // sets _emailsFlow = v1 and suspends on awaitEmailsApplied(1)
        assertTrue(viewModel.uiState.value.isLoading)

        // Concurrent Upserted overwrites _emailsFlow with v2 while derivation for v1 is still pending.
        repo.emitChange(MaskedEmailChange.Upserted(m2))
        runCurrent()

        drainAll()

        assertFalse("isLoading must clear after conflated version is applied", viewModel.uiState.value.isLoading)
        assertEquals(listOf("m2", "m1"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(listOf("m2", "m1"), viewModel.uiState.value.filteredEmails.map { it.id })
        assertEquals(1, repo.getCalls)

        // Verify SingleFlight is not wedged: loadMaskedEmails, refreshIfStale, and FullRefresh all fetch.
        viewModel.loadMaskedEmails()
        drainAll()
        assertEquals(2, repo.getCalls)
        assertFalse(viewModel.uiState.value.isLoading)

        nowMs += MaskedEmailListViewModel.STALE_AFTER_MS + 1L
        viewModel.refreshIfStale()
        drainAll()
        assertEquals(3, repo.getCalls)

        repo.emitChange(MaskedEmailChange.FullRefresh())
        drainAll()
        assertEquals(4, repo.getCalls)

        // Verify no leaked _uiState subscriber keeps observeMinuteTick running with no UI collector.
        val callsAfterSync = clockCalls
        nowMs += 5 * MaskedEmailListViewModel.MINUTE_MS
        advanceTimeBy(5 * MaskedEmailListViewModel.MINUTE_MS)
        runCurrent()
        assertEquals(callsAfterSync, clockCalls)
    }

    @Test
    fun `concurrent Destroyed during async derivation clears isLoading and keeps subsequent refreshes unblocked`() = runTest {
        val m1 = mask("m1", description = "First", createdAt = t1, lastMessageAt = t1)
        val m2 = mask("m2", description = "Second", createdAt = t2, lastMessageAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val derivationScheduler = TestCoroutineScheduler()
        val derivationDispatcher = StandardTestDispatcher(derivationScheduler)
        val viewModel = vm(repo, defaultDispatcher = derivationDispatcher)

        fun drainAll() {
            repeat(20) {
                derivationScheduler.advanceUntilIdle()
                advanceUntilIdle()
            }
        }

        // Pause after _emailsFlow = v1 is emitted and awaitEmailsApplied(1) is suspended.
        runCurrent()
        derivationScheduler.runCurrent()
        runCurrent()
        assertTrue(viewModel.uiState.value.isLoading)

        // Concurrent Destroyed overwrites _emailsFlow with v2 before v1 finishes deriving.
        repo.emitChange(MaskedEmailChange.Destroyed("m1"))
        runCurrent()

        drainAll()

        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(listOf("m2"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(listOf("m2"), viewModel.uiState.value.filteredEmails.map { it.id })

        // Subsequent refresh still executes normally.
        viewModel.loadMaskedEmails()
        drainAll()
        assertEquals(2, repo.getCalls)
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `initial load transitions directly from LOADING to LIST without intermediate EMPTY flash`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", createdAt = t1)))
        val derivationScheduler = TestCoroutineScheduler()
        val derivationDispatcher = StandardTestDispatcher(derivationScheduler)
        val viewModel = vm(repo, defaultDispatcher = derivationDispatcher)

        val observedModes = mutableListOf<ListContentMode>()
        val collector = backgroundScope.launch {
            viewModel.uiState.collect { state ->
                val mode = state.contentMode()
                if (observedModes.lastOrNull() != mode) {
                    observedModes.add(mode)
                }
            }
        }

        repeat(20) {
            derivationScheduler.runCurrent()
            runCurrent()
        }
        collector.cancel()

        assertEquals(listOf(ListContentMode.LOADING, ListContentMode.LIST), observedModes)
    }

    @Test
    fun `initial empty load transitions directly from LOADING to EMPTY`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = emptyList())
        val derivationScheduler = TestCoroutineScheduler()
        val derivationDispatcher = StandardTestDispatcher(derivationScheduler)
        val viewModel = vm(repo, defaultDispatcher = derivationDispatcher)

        val observedModes = mutableListOf<ListContentMode>()
        val collector = backgroundScope.launch {
            viewModel.uiState.collect { state ->
                val mode = state.contentMode()
                if (observedModes.lastOrNull() != mode) {
                    observedModes.add(mode)
                }
            }
        }

        repeat(20) {
            derivationScheduler.runCurrent()
            runCurrent()
        }
        collector.cancel()

        assertEquals(listOf(ListContentMode.LOADING, ListContentMode.EMPTY), observedModes)
    }

    @Test
    fun `fresh list prune delayed across account switch preserves B watch and schedule`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("list-vm-gated-prune").toFile()
        try {
            val dispatcher = mainDispatcherRule.dispatcher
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
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { File(tempDir, "watched.preferences_pb") },
            )
            val store = WatchedMasksStore(dataStore)
            val scheduler = FakeWatchedMaskSyncScheduler()
            val notifier = FakeWatchedMaskAlertNotifier()
            val cacheDir = File(tempDir, "export-cache").apply { mkdirs() }
            val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
            val sessionRepo = SessionRepositoryImpl(
                tokenStorage = tokenStorage,
                jmapApi = jmapApi,
                store = sessionStore,
                demoRepository = DemoMaskedEmailRepositoryImpl(),
                exportCache = ExportCache(mockContext, dispatcher),
                maskCache = mockk<MaskedEmailCache>(relaxed = true),
                pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
                watchedMasksStore = store,
                watchedMaskSyncScheduler = scheduler,
                watchedMaskAlertNotifier = notifier,
                widgetSetting = FakeWidgetSetting(),
                ioDispatcher = dispatcher,
            )
            val watchedRepo = WatchedMasksRepositoryImpl(
                store = store,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = scheduler,
                ioDispatcher = dispatcher,
            )

            assertTrue(sessionRepo.signIn("token-a").isSuccess)
            watchedRepo.setWatched("mask-a", true, t1)

            val pinnedPrunePaused = CompletableDeferred<Unit>()
            val releasePinnedPrune = CompletableDeferred<Unit>()
            val delegatePinned = FakePinnedMasksRepository()
            val gatedPinnedRepo = object : PinnedMasksRepository by delegatePinned {
                override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
                    pinnedPrunePaused.complete(Unit)
                    releasePinnedPrune.await()
                    delegatePinned.prune(validIds, expectedGeneration)
                }
            }

            val repo = FakeMaskedEmailRepository(emails = listOf(mask("mask-a", createdAt = t1)))
            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = gatedPinnedRepo,
                watchedMasksRepository = watchedRepo,
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = dispatcher,
            )

            // Wait until account A's onFreshFetch is suspended inside pinnedMasksRepository.prune,
            // right before watchedMasksRepository.prune runs with A's nonArchivedIds.
            runCurrent()
            pinnedPrunePaused.await()

            // Account B signs in and adds its own watch while A's onFreshFetch is paused.
            repo.emails = listOf(mask("mask-b", createdAt = t2))
            assertTrue(sessionRepo.signIn("token-b").isSuccess)
            watchedRepo.setWatched("mask-b", true, t2)
            val cancelsBeforeRelease = scheduler.cancelCalls
            val schedulesBeforeRelease = scheduler.scheduledIntervals.size
            assertEquals(mapOf("mask-b" to t2.toEpochMilli()), watchedRepo.currentWatermarks())

            // Release A's stale onFreshFetch; its generation-bound watch prune must be rejected.
            releasePinnedPrune.complete(Unit)
            advanceUntilIdle()

            assertEquals(
                "Account B's watched mask must survive delayed account A fresh-fetch prune",
                mapOf("mask-b" to t2.toEpochMilli()),
                watchedRepo.currentWatermarks(),
            )
            assertEquals(
                "Delayed account A fresh-fetch prune must not cancel account B's schedule",
                cancelsBeforeRelease,
                scheduler.cancelCalls,
            )
            assertEquals(
                schedulesBeforeRelease,
                scheduler.scheduledIntervals.size,
            )
            assertFalse(viewModel.uiState.value.isLoading)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `single-mask archiveMask and restoreMask preserve exact watch watermark and guard failures and account switches`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.DISABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1_234L, "m2" to 5_678L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(
            repo = repo,
            watchedRepo = watchedRepo,
        )
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        // Archive m1 -> unwatches and emits MaskArchived with exact WatchUndoSnapshot.
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertEquals(mapOf("m2" to 5_678L), watchedRepo.currentWatermarks())
        val archivedM1 = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().single()
        assertEquals("m1", archivedM1.id)
        assertEquals(EmailState.ENABLED, archivedM1.previousState)
        assertEquals(
            com.fastmask.domain.repository.WatchUndoSnapshot(
                owner = "owner-a",
                generation = generation,
                watermarks = mapOf("m1" to 1_234L),
            ),
            archivedM1.removedWatch,
        )

        // Failed Undo does NOT restore the watch.
        repo.updateFailure = IOException("offline")
        viewModel.restoreMask(archivedM1.id, archivedM1.previousState, archivedM1.removedWatch)
        advanceUntilIdle()
        assertEquals(mapOf("m2" to 5_678L), watchedRepo.currentWatermarks())

        // Successful Undo restores exact watermark.
        repo.updateFailure = null
        viewModel.restoreMask(archivedM1.id, archivedM1.previousState, archivedM1.removedWatch)
        advanceUntilIdle()
        assertEquals(mapOf("m1" to 1_234L, "m2" to 5_678L), watchedRepo.currentWatermarks())

        // Archive m2, then switch accounts before Undo -> stale generation/owner snapshot must NOT restore into new account.
        viewModel.archiveMask(m2)
        advanceUntilIdle()
        val archivedM2 = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().last()
        assertEquals("m2", archivedM2.id)

        watchedRepo.switchAccount(newOwner = "owner-b", newGeneration = generation + 1L, initialWatermarks = emptyMap())
        viewModel.restoreMask(archivedM2.id, archivedM2.previousState, archivedM2.removedWatch)
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `delayed first mutation then queued single-mask undo preserves and restores watch watermark`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 4_321L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        // Archive m1 to capture the exact WatchUndoSnapshot and unwatch it.
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val archived = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().single()

        // Hold PendingMutationLock with a delayed first mutation (e.g., holdWhile or in-flight mutation).
        val hold = launch { viewModel.holdWhile("m1") }
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Queue single-mask Undo while PendingMutationLock is held.
        viewModel.restoreMask(archived.id, archived.previousState, archived.removedWatch)
        runCurrent()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())

        // Release the first mutation -> queued restore runs and restores both EmailState and watch watermark.
        hold.cancel()
        advanceUntilIdle()

        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(mapOf("m1" to 4_321L), watchedRepo.currentWatermarks())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())

        // Also verify queuing behind a delayed bulkEnable targeting the SAME state (ENABLED).
        viewModel.archiveMask(viewModel.uiState.value.emails.single())
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val secondArchived = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().last()

        viewModel.onFilterChange(EmailFilter.DELETED)
        advanceUntilIdle()
        repo.beforeBatchUpdate = { gate.await() }
        viewModel.enterSelectionMode("m1")
        viewModel.bulkEnableSelected()
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Queue single-mask undo while delayed bulkEnable is in flight on m1 (same targetState ENABLED).
        viewModel.restoreMask(secondArchived.id, secondArchived.previousState, secondArchived.removedWatch)
        runCurrent()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(mapOf("m1" to 4_321L), watchedRepo.currentWatermarks())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `delayed first mutation then queued bulk undo restores EmailState and exact per-ID watch watermarks`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.DISABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1_111L, "m2" to 2_222L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        // Bulk archive m1 and m2 -> unwatches both and emits MasksBulkArchived with WatchUndoSnapshot.
        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val bulkArchived = events.filterIsInstance<MaskedEmailListEvent.MasksBulkArchived>().single()

        // Start a delayed first mutation holding m1's PendingMutationLock.
        repo.beforeBatchUpdate = { gate.await() }
        viewModel.enterSelectionMode("m1")
        viewModel.bulkDisableSelected()
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Bulk undo arrives while m1 is locked: m1 is queued, m2 executes immediately.
        repo.beforeBatchUpdate = null
        viewModel.restoreMasks(bulkArchived.previousStates, bulkArchived.removedWatches)
        runCurrent()
        assertEquals(mapOf("m2" to 2_222L), watchedRepo.currentWatermarks())

        // Release delayed first mutation -> m1's queued restore hands off atomically with its watch watermark.
        gate.complete(Unit)
        advanceUntilIdle()

        val byId = viewModel.uiState.value.emails.associateBy { it.id }
        assertEquals(EmailState.ENABLED, byId.getValue("m1").state)
        assertEquals(EmailState.DISABLED, byId.getValue("m2").state)
        assertEquals(mapOf("m1" to 1_111L, "m2" to 2_222L), watchedRepo.currentWatermarks())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `delayed single-mask watch restore holds lock and followed by rearchive or unwatch ends archived and unwatched`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 9_001L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        // Archive m1 -> unwatches and emits WatchUndoSnapshot.
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val archived = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().single()

        // 1. Delayed watch restore keeps PendingMutationLock held so list rearchive cannot race ahead.
        val restoreGate1 = CompletableDeferred<Unit>()
        watchedRepo.beforeRestoreWatched = { restoreGate1.await() }
        viewModel.restoreMask(archived.id, archived.previousState, archived.removedWatch)
        runCurrent()

        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Attempting to rearchive from the list while restoreWatched is suspended is blocked by the lock.
        viewModel.archiveMask(viewModel.uiState.value.emails.single())
        runCurrent()
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)

        // Release watch restore -> lock clears, then rearchive succeeds and ends archived + unwatched.
        watchedRepo.beforeRestoreWatched = null
        restoreGate1.complete(Unit)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        assertEquals(mapOf("m1" to 9_001L), watchedRepo.currentWatermarks())

        viewModel.archiveMask(viewModel.uiState.value.emails.single())
        advanceUntilIdle()
        assertEquals(EmailState.DELETED, viewModel.uiState.value.emails.single().state)
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val secondArchived = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().last()

        // 2. Concurrent out-of-band rearchive + explicit unwatch while restoreWatched is suspended:
        // releasing the delayed restore must NOT re-watch the archived mask.
        val restoreGate2 = CompletableDeferred<Unit>()
        watchedRepo.beforeRestoreWatched = { restoreGate2.await() }
        viewModel.restoreMask(secondArchived.id, secondArchived.previousState, secondArchived.removedWatch)
        runCurrent()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // Out-of-band same-account rearchive + explicit unwatch (e.g. from detail screen) runs while restore is pending.
        repo.archiveMaskedEmail("m1")
        watchedRepo.setWatched("m1", watched = false, expectedGeneration = generation)
        runCurrent()

        watchedRepo.beforeRestoreWatched = null
        restoreGate2.complete(Unit)
        advanceUntilIdle()

        assertEquals(EmailState.DELETED, viewModel.uiState.value.emails.single().state)
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `bulkArchiveSelected and bulkArchiveMasks unwatch succeeded masks while preserving failed masks`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.DISABLED)
        val m3 = mask("m3", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to t1.toEpochMilli(), "m2" to t2.toEpochMilli(), "m3" to t3.toEpochMilli()),
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        // Partial failure via multi-select bulkArchiveSelected: m1 succeeds, m2 fails.
        repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")))
        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkArchiveSelected()
        advanceUntilIdle()

        assertEquals(setOf("m2", "m3"), watchedRepo.currentWatermarks().keys)

        // Hygiene Audit bulkArchiveMasks: m2 and m3 succeed.
        repo.batchResult = null
        viewModel.bulkArchiveMasks(setOf("m2", "m3"))
        advanceUntilIdle()

        assertTrue(watchedRepo.currentWatermarks().isEmpty())
    }

    @Test
    fun `bulkArchiveSelected keeps mask handed off to queued restore watched while unwatching other succeeded masks`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2)).apply {
            beforeBatchUpdate = { gate.await() }
        }
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to t1.toEpochMilli(), "m2" to t2.toEpochMilli()),
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        viewModel.enterSelectionMode("m1")
        viewModel.toggleSelection("m2")
        viewModel.bulkArchiveSelected()
        runCurrent()

        // Queue restore for m1 while bulk archive is in flight.
        viewModel.restoreMasks(mapOf("m1" to EmailState.ENABLED))

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(setOf("m1"), watchedRepo.currentWatermarks().keys)
        assertEquals(listOf("m1", "m2"), repo.lastBatchArchiveIds)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.first { it.id == "m1" }.state)
    }

    @Test
    fun `bulkArchiveSelected with delayed archive and failed or throwing handed-off restore unwatches archived masks`() = runTest {
        // Case 1: handed-off restore returns Result.failure.
        run {
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val m2 = mask("m2", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2)).apply {
                beforeBatchUpdate = { gate.await() }
                updateFailure = java.io.IOException("restore failed")
            }
            val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
                initial = mapOf("m1" to t1.toEpochMilli(), "m2" to t2.toEpochMilli()),
            )
            val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
            advanceUntilIdle()

            viewModel.enterSelectionMode("m1")
            viewModel.toggleSelection("m2")
            viewModel.bulkArchiveSelected()
            runCurrent()

            viewModel.restoreMasks(mapOf("m1" to EmailState.ENABLED))

            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(watchedRepo.currentWatermarks().isEmpty())
            assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
            assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)
        }

        // Case 2: handed-off restore throws an unexpected exception.
        run {
            val gate = CompletableDeferred<Unit>()
            val m1 = mask("m1", state = EmailState.ENABLED)
            val repo = FakeMaskedEmailRepository(emails = listOf(m1)).apply {
                beforeBatchUpdate = { gate.await() }
                beforeUpdate = { throw IllegalStateException("restore crashed") }
            }
            val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
                initial = mapOf("m1" to t1.toEpochMilli()),
            )
            val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
            advanceUntilIdle()

            viewModel.enterSelectionMode("m1")
            viewModel.bulkArchiveSelected()
            runCurrent()

            viewModel.restoreMasks(mapOf("m1" to EmailState.ENABLED))

            gate.complete(Unit)
            advanceUntilIdle()

            assertTrue(watchedRepo.currentWatermarks().isEmpty())
            assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
            assertEquals(R.string.error_update_mask, viewModel.uiState.value.error?.message)
        }
    }

    @Test
    fun `bulkArchiveSelected unwatching last watched mask cancels sync scheduler and stale generation after account switch preserves new account`() = runTest {
        val tempDir = Files.createTempDirectory("list-vm-bulk-archive-unwatch").toFile()
        try {
            val dispatcher = mainDispatcherRule.dispatcher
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
            val dataStoreScope = kotlinx.coroutines.CoroutineScope(dispatcher + kotlinx.coroutines.SupervisorJob())
            val dataStore = PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { File(tempDir, "watched.preferences_pb") },
            )
            try {
                val store = WatchedMasksStore(dataStore)
                val scheduler = FakeWatchedMaskSyncScheduler()
                val notifier = FakeWatchedMaskAlertNotifier()
                val cacheDir = File(tempDir, "export-cache").apply { mkdirs() }
                val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
                val sessionRepo = SessionRepositoryImpl(
                    tokenStorage = tokenStorage,
                    jmapApi = jmapApi,
                    store = sessionStore,
                    demoRepository = DemoMaskedEmailRepositoryImpl(),
                    exportCache = ExportCache(mockContext, dispatcher),
                    maskCache = mockk<MaskedEmailCache>(relaxed = true),
                    pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
                    watchedMasksStore = store,
                    watchedMaskSyncScheduler = scheduler,
                    watchedMaskAlertNotifier = notifier,
                    widgetSetting = FakeWidgetSetting(),
                    ioDispatcher = dispatcher,
                )
                val watchedRepo = WatchedMasksRepositoryImpl(
                    store = store,
                    tokenStorage = tokenStorage,
                    sessionRepository = sessionRepo,
                    watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                    syncScheduler = scheduler,
                    ioDispatcher = dispatcher,
                )

                assertTrue(sessionRepo.signIn("token-a").isSuccess)
                watchedRepo.setWatched("m1", true, t1)
                watchedRepo.setWatched("m2", true, t2)

                val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1)
                val m2 = mask("m2", state = EmailState.ENABLED, createdAt = t2)
                val m3 = mask("m3", state = EmailState.ENABLED, createdAt = t3)
                val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
                val viewModel = MaskedEmailListViewModel(
                    maskedEmailRepository = repo,
                    sessionRepository = sessionRepo,
                    maskSortSetting = FakeMaskSortSetting(),
                    pinnedMasksRepository = FakePinnedMasksRepository(),
                    watchedMasksRepository = watchedRepo,
                    swipeActionSetting = FakeSwipeActionSetting(),
                    savedStateHandle = SavedStateHandle(),
                    defaultDispatcher = dispatcher,
                )
                advanceUntilIdle()

                // Bulk archiving all watched masks empties the store and cancels the sync worker.
                val cancelsBeforeBulkArchive = scheduler.cancelCalls
                viewModel.enterSelectionMode("m1")
                viewModel.toggleSelection("m2")
                viewModel.bulkArchiveSelected()
                advanceUntilIdle()

                assertEquals(emptyMap<String, Long>(), watchedRepo.currentWatermarks())
                assertTrue(
                    "Emptying WatchedMasksStore via bulk archive must cancel WatchedMaskSyncWorker",
                    scheduler.cancelCalls > cancelsBeforeBulkArchive,
                )

                // Account switch mid-flight must not unwatch new account's masks or cancel its schedule.
                watchedRepo.setWatched("m3", true, t3)
                val gate = CompletableDeferred<Unit>()
                repo.beforeBatchUpdate = { gate.await() }
                viewModel.bulkArchiveMasks(setOf("m3"))
                runCurrent()

                assertTrue(sessionRepo.signIn("token-b").isSuccess)
                watchedRepo.setWatched("m3", true, t3)
                val cancelsBeforeRelease = scheduler.cancelCalls

                gate.complete(Unit)
                advanceUntilIdle()

                assertEquals(mapOf("m3" to t3.toEpochMilli()), watchedRepo.currentWatermarks())
                assertEquals(cancelsBeforeRelease, scheduler.cancelCalls)
            } finally {
                dataStoreScope.cancel()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `a held mask cannot be archived until the hold is released`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val viewModel = vm(repo)
        advanceUntilIdle()

        val hold = launch { viewModel.holdWhile("m1") }
        advanceUntilIdle()
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)

        hold.cancel()
        advanceUntilIdle()
        assertEquals(emptySet<String>(), viewModel.uiState.value.pendingMutationIds)
    }

    @Test
    fun `queued onboarding mutations from account A are rejected after sign-out and account B sign-in`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository())
        advanceUntilIdle()

        // Queue Account A onboarding mutations before they execute on Main.
        viewModel.markQuickAccessPromptShown()
        viewModel.recordQuickAccessPromptForegroundImpression()

        // Account A signs out (resetting onboarding state) and Account B signs in
        // before Account A's queued coroutines run.
        session.signOut()
        assertTrue(session.signIn("token-b").isSuccess)

        advanceUntilIdle()

        // Account B's clean onboarding state must not be overwritten by Account A's queued writes.
        assertEquals(
            com.fastmask.domain.model.AccountOnboardingState(),
            session.accountOnboarding.value,
        )

        // Account B's own mutations succeed.
        viewModel.recordQuickAccessPromptForegroundImpression()
        viewModel.markQuickAccessPromptShown()
        advanceUntilIdle()
        assertEquals(
            com.fastmask.domain.model.AccountOnboardingState(
                quickAccessPromptShown = true,
                quickAccessPromptImpressions = 1,
            ),
            session.accountOnboarding.value,
        )
    }

    @Test
    fun `gated account A Destroyed event delivered after switching to account B does not remove unpin or unwatch B colliding ID`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED, createdAt = t1, lastMessageAt = null)
        val gate = CompletableDeferred<Unit>()
        val rawChanges = kotlinx.coroutines.flow.MutableSharedFlow<MaskedEmailChange>(extraBufferCapacity = 8)
        val baseRepo = FakeMaskedEmailRepository(emails = listOf(m1))
        val gatedRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by baseRepo {
            override val changes: kotlinx.coroutines.flow.Flow<MaskedEmailChange> = kotlinx.coroutines.flow.flow {
                rawChanges.collect { change ->
                    gate.await()
                    emit(change)
                }
            }
        }
        val sessionRepo = FakeSessionRepository().apply { signIn("token-a") }
        val genA = sessionRepo.accountGeneration
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to t1.toEpochMilli()))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = gatedRepo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        runCurrent()
        assertEquals(listOf("m1"), viewModel.uiState.value.emails.map { it.id })

        // Account A emits Destroyed("m1", accountGeneration = genA) while delivery is gated.
        assertTrue(rawChanges.tryEmit(MaskedEmailChange.Destroyed(id = "m1", accountGeneration = genA)))
        runCurrent()

        // Switch from Account A to Account B, which also has colliding mask ID "m1" pinned & watched.
        sessionRepo.signOut()
        sessionRepo.signIn("token-b")
        assertTrue(sessionRepo.accountGeneration != genA)

        // Release Account A's buffered Destroyed event after the switch.
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("m1"), viewModel.uiState.value.emails.map { it.id })
        assertTrue("m1" in pinnedRepo.pinnedIds.value)
        assertTrue("m1" in watchedRepo.currentWatermarks())
    }

    @Test
    fun `rowTapAction starts as OPEN_DETAILS while setting load is delayed`() = runTest {
        val storedAction = CompletableDeferred<RowTapAction>()
        val delayedSetting = object : SwipeActionSetting {
            override val rowTapAction = kotlinx.coroutines.flow.flow { emit(storedAction.await()) }
            override val swipeStartToEnd = flowOf(SwipeAction.DEFAULT_START_TO_END)
            override val swipeEndToStart = flowOf(SwipeAction.DEFAULT_END_TO_START)
            override suspend fun setRowTapAction(action: RowTapAction) = Unit
            override suspend fun setSwipeStartToEnd(action: SwipeAction) = Unit
            override suspend fun setSwipeEndToStart(action: SwipeAction) = Unit
        }
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo, swipeSetting = delayedSetting)
        runCurrent()

        assertEquals(RowTapAction.OPEN_DETAILS, viewModel.uiState.value.rowTapAction)

        storedAction.complete(RowTapAction.COPY_EMAIL)
        advanceUntilIdle()
        assertEquals(RowTapAction.COPY_EMAIL, viewModel.uiState.value.rowTapAction)
    }

    @Test
    fun `queued archived restore during delayed watch undo must end archived and unwatched`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 9001L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }
        viewModel.archiveMask(m1)
        advanceUntilIdle()
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        val archived = events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().single()

        val gate = CompletableDeferred<Unit>()
        watchedRepo.beforeRestoreWatched = { gate.await() }
        viewModel.restoreMask(archived.id, archived.previousState, archived.removedWatch)
        runCurrent()
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.emails.single().state)
        assertEquals(setOf("m1"), viewModel.uiState.value.pendingMutationIds)

        // A later restore-to-archived request must be handed off, not dropped. Unlike
        // archiveMask(), this is intentionally queueable (e.g. undo of bulk enable).
        viewModel.restoreMask("m1", EmailState.DELETED)
        runCurrent()
        watchedRepo.beforeRestoreWatched = null
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(EmailState.DELETED, viewModel.uiState.value.emails.single().state)
        assertTrue("A final archived mask must not retain an intermediate undo watch",
            watchedRepo.currentWatermarks().isEmpty())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
        collectJob.cancel()
    }


    @Test
    fun `bulk restore to archived clears watches only for successful archived masks`() = runTest {
        val m1 = mask("m1", state = EmailState.ENABLED)
        val m2 = mask("m2", state = EmailState.ENABLED)
        val m3 = mask("m3", state = EmailState.DISABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(m1, m2, m3))
        val generation = session.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 9001L, "m2" to 9002L, "m3" to 9003L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, watchedRepo = watchedRepo)
        advanceUntilIdle()
        repo.batchResult = Result.success(BatchMutationResult(succeededIds = setOf("m1", "m3"), failedIds = setOf("m2")))
        viewModel.restoreMasks(mapOf("m1" to EmailState.DELETED, "m2" to EmailState.DELETED, "m3" to EmailState.ENABLED))
        advanceUntilIdle()
        assertEquals(EmailState.DELETED, repo.lastBatchUpdates!!["m1"]?.state)
        assertEquals(EmailState.DELETED, repo.lastBatchUpdates!!["m2"]?.state)
        assertEquals(EmailState.ENABLED, repo.lastBatchUpdates!!["m3"]?.state)
        assertEquals(mapOf("m2" to 9002L, "m3" to 9003L), watchedRepo.currentWatermarks())
        assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
    }

    @Test
    fun `BatchDestroyed runs a single batched unpin and unwatch cleanup instead of per-mask calls`() = runTest {
        val masks = listOf("m1", "m2", "m3", "m4", "m5").map { mask(it, state = EmailState.ENABLED) }
        val repo = FakeMaskedEmailRepository(emails = masks)
        val generation = session.accountGeneration
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "m3", "m5"))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m2" to 100L, "m4" to 200L, "m5" to 300L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, pinnedRepo = pinnedRepo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        val destroyedIds = setOf("m1", "m2", "m3", "m4")
        repo.emitChange(MaskedEmailChange.BatchDestroyed(ids = destroyedIds, accountGeneration = generation))
        advanceUntilIdle()

        assertEquals(listOf("m5"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(setOf("m5"), pinnedRepo.pinnedIds.value)
        assertEquals(mapOf("m5" to 300L), watchedRepo.currentWatermarks())
        assertEquals(1, pinnedRepo.batchSetPinnedCalls)
        assertEquals(1, watchedRepo.unwatchAllCalls)
        assertEquals(destroyedIds, watchedRepo.lastUnwatchedIds)
        assertEquals(0, watchedRepo.setCalls)
    }

    @Test
    fun `Destroyed unpins and unwatches single mask via batched cleanup and stale BatchDestroyed is ignored`() = runTest {
        val masks = listOf("m1", "m2", "m3").map { mask(it, state = EmailState.ENABLED) }
        val repo = FakeMaskedEmailRepository(emails = masks)
        val generation = session.accountGeneration
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "m2", "m3"))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L, "m2" to 200L, "m3" to 300L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(repo = repo, pinnedRepo = pinnedRepo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        // Stale generation BatchDestroyed must not touch pins or watches.
        repo.emitChange(MaskedEmailChange.BatchDestroyed(ids = setOf("m1", "m2"), accountGeneration = generation + 99L))
        advanceUntilIdle()
        assertEquals(0, pinnedRepo.batchSetPinnedCalls)
        assertEquals(0, watchedRepo.unwatchAllCalls)
        assertEquals(setOf("m1", "m2", "m3"), pinnedRepo.pinnedIds.value)
        assertEquals(setOf("m1", "m2", "m3"), watchedRepo.currentWatermarks().keys)

        // Single Destroyed uses the batched cleanup path once.
        repo.emitChange(MaskedEmailChange.Destroyed(id = "m1", accountGeneration = generation))
        advanceUntilIdle()
        assertEquals(listOf("m2", "m3"), viewModel.uiState.value.emails.map { it.id })
        assertEquals(setOf("m2", "m3"), pinnedRepo.pinnedIds.value)
        assertEquals(setOf("m2", "m3"), watchedRepo.currentWatermarks().keys)
        assertEquals(1, pinnedRepo.batchSetPinnedCalls)
        assertEquals(1, watchedRepo.unwatchAllCalls)
        assertEquals(setOf("m1"), watchedRepo.lastUnwatchedIds)
        assertEquals(0, watchedRepo.setCalls)
    }

    @Test
    fun `BatchDestroyed for unpinned masks performs zero pin store writes and one watch schedule reconcile`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("batch-destroyed-cleanup").toFile()
        val dataStoreScope = kotlinx.coroutines.CoroutineScope(mainDispatcherRule.dispatcher + kotlinx.coroutines.SupervisorJob())
        try {
            var pinWriteCount = 0
            val backingPinDs = PreferenceDataStoreFactory.create(
                scope = dataStoreScope,
                produceFile = { File(tempDir, "pinned.preferences_pb") },
            )
            val countingPinDs = object : androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences> by backingPinDs {
                override suspend fun updateData(
                    transform: suspend (androidx.datastore.preferences.core.Preferences) -> androidx.datastore.preferences.core.Preferences,
                ): androidx.datastore.preferences.core.Preferences = backingPinDs.updateData { current ->
                    val updated = transform(current)
                    if (updated != current) pinWriteCount++
                    updated
                }
            }
            val pinStore = PinnedMasksStore(countingPinDs)
            val watchStore = WatchedMasksStore(
                PreferenceDataStoreFactory.create(
                    scope = dataStoreScope,
                    produceFile = { File(tempDir, "watched.preferences_pb") },
                ),
            )
            val tokenStorage = mockk<TokenStorage> {
                every { getToken() } returns "fmu1-test-token"
            }
            val scheduler = FakeWatchedMaskSyncScheduler()
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val pinnedRepo = com.fastmask.data.repository.PinnedMasksRepositoryImpl(
                store = pinStore,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                ioDispatcher = mainDispatcherRule.dispatcher,
            )
            val watchedRepo = WatchedMasksRepositoryImpl(
                store = watchStore,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = scheduler,
                ioDispatcher = mainDispatcherRule.dispatcher,
            )
            val masks = (1..5).map { mask("m$it", state = EmailState.ENABLED) }
            val repo = FakeMaskedEmailRepository(emails = masks)

            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = watchedRepo,
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
            )
            advanceUntilIdle()
            val initialCancelCalls = scheduler.cancelCalls
            val initialScheduleCalls = scheduler.scheduledIntervals.size
            pinWriteCount = 0

            repo.emitChange(
                MaskedEmailChange.BatchDestroyed(
                    ids = setOf("m1", "m2", "m3", "m4", "m5"),
                    accountGeneration = sessionRepo.accountGeneration,
                ),
            )
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.emails.isEmpty())
            assertEquals("Expected zero DataStore writes when none of the destroyed masks were pinned", 0, pinWriteCount)
            assertEquals(
                "Expected exactly one WorkManager reconcile call for the whole 5-mask batch",
                1,
                (scheduler.cancelCalls - initialCancelCalls) + (scheduler.scheduledIntervals.size - initialScheduleCalls),
            )
        } finally {
            dataStoreScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `stale generation fresh fetch passes expectedGeneration to pin prune and does not prune new account pins`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("stale-pin-prune-repro").toFile()
        val dataStoreScope = kotlinx.coroutines.CoroutineScope(mainDispatcherRule.dispatcher + kotlinx.coroutines.SupervisorJob())
        try {
            val pinStore = PinnedMasksStore(
                PreferenceDataStoreFactory.create(
                    scope = dataStoreScope,
                    produceFile = { File(tempDir, "pinned.preferences_pb") },
                ),
            )
            var activeToken: String? = "fmu1-account-a"
            val tokenStorage = mockk<TokenStorage> {
                every { getToken() } answers { activeToken }
            }
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val pinnedRepo = com.fastmask.data.repository.PinnedMasksRepositoryImpl(
                store = pinStore,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                ioDispatcher = mainDispatcherRule.dispatcher,
            )

            // Account A starts a fetch that pauses in flight.
            val fetchGateA = CompletableDeferred<Unit>()
            val fetchGateB = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1)),
            )
            repo.beforeGet = {
                if (repo.getCalls == 1) fetchGateA.await() else fetchGateB.await()
            }

            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
            )
            runCurrent()

            // Switch to Account B and pin B's mask while Account A's fetch is still in flight.
            sessionRepo.signOut()
            activeToken = "fmu1-account-b"
            repo.emails = listOf(mask("bob-1", createdAt = t2))
            sessionRepo.signIn("fmu1-account-b")
            pinnedRepo.setPinned(setOf("bob-1"), pinned = true)
            assertEquals(setOf("bob-1"), pinnedRepo.pinnedIds.first())

            // Complete Account A's stale fetch before B's network response arrives:
            // neither uiState nor Account B's pins may be affected.
            fetchGateA.complete(Unit)
            runCurrent()

            assertTrue(viewModel.uiState.value.emails.isEmpty())
            assertEquals(
                "Account B's pinned mask must survive Account A's stale in-flight fetch",
                setOf("bob-1"),
                pinnedRepo.pinnedIds.first(),
            )

            // Releasing Account B's fetch loads B's own mask cleanly.
            fetchGateB.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("bob-1"), viewModel.uiState.value.emails.map { it.id })
            assertEquals(setOf("bob-1"), pinnedRepo.pinnedIds.first())
        } finally {
            dataStoreScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `fresh fetch passes current account generation to pinnedMasksRepository prune`() = runTest {
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "stale-pin"))
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", createdAt = t1)))
        val expectedGen = session.accountGeneration

        vm(repo = repo, pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        assertEquals(listOf(setOf("m1")), pinnedRepo.pruneCalls)
        assertEquals(listOf<Long?>(expectedGen), pinnedRepo.pruneGenerations)
        assertEquals(setOf("m1"), pinnedRepo.pinnedIds.value)
    }

    @Test
    fun `paused onFreshFetch followed by account A to B switch does not publish A masks into uiState and preserves B pins`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("paused-onfreshfetch-switch").toFile()
        val dataStoreScope = kotlinx.coroutines.CoroutineScope(mainDispatcherRule.dispatcher + kotlinx.coroutines.SupervisorJob())
        try {
            val pinStore = PinnedMasksStore(
                PreferenceDataStoreFactory.create(
                    scope = dataStoreScope,
                    produceFile = { File(tempDir, "pinned.preferences_pb") },
                ),
            )
            var activeToken: String? = "fmu1-account-a"
            val tokenStorage = mockk<TokenStorage> {
                every { getToken() } answers { activeToken }
            }
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
            val realPinnedRepo = com.fastmask.data.repository.PinnedMasksRepositoryImpl(
                store = pinStore,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                ioDispatcher = mainDispatcherRule.dispatcher,
            )
            val prunePaused = CompletableDeferred<Unit>()
            val releasePrune = CompletableDeferred<Unit>()
            val gatedPinnedRepo = object : PinnedMasksRepository by realPinnedRepo {
                override suspend fun prune(validIds: Set<String>, expectedGeneration: Long?) {
                    prunePaused.complete(Unit)
                    releasePrune.await()
                    realPinnedRepo.prune(validIds, expectedGeneration)
                }
            }
            val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
            val fetchGateB = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("alice-1", createdAt = t1)),
            )
            repo.beforeGet = {
                if (repo.getCalls > 1) fetchGateB.await()
            }

            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = gatedPinnedRepo,
                watchedMasksRepository = watchedRepo,
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
            )
            runCurrent()
            prunePaused.await()

            // Switch from Account A to Account B while Account A's onFreshFetch is suspended in pin pruning.
            sessionRepo.signOut()
            activeToken = "fmu1-account-b"
            repo.emails = listOf(mask("bob-1", createdAt = t2))
            sessionRepo.signIn("fmu1-account-b")
            realPinnedRepo.setPinned(setOf("bob-1"), pinned = true)
            assertEquals(setOf("bob-1"), realPinnedRepo.pinnedIds.first())

            // Resume Account A's paused onFreshFetch before B's network response arrives;
            // A's reconciled masks must NOT be published under B.
            releasePrune.complete(Unit)
            runCurrent()

            assertTrue(
                "Account A's reconciled masks must not be published into uiState under Account B",
                viewModel.uiState.value.emails.isEmpty(),
            )
            assertTrue(viewModel.uiState.value.filteredEmails.isEmpty())
            assertTrue(viewModel.uiState.value.isLoading)
            assertEquals(sessionRepo.accountGeneration, viewModel.uiState.value.accountGeneration)
            assertEquals(
                "Account B's pinned mask must survive Account A's paused onFreshFetch",
                setOf("bob-1"),
                realPinnedRepo.pinnedIds.first(),
            )

            // Releasing Account B's fetch completes cleanly with B's masks.
            fetchGateB.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("bob-1"), viewModel.uiState.value.emails.map { it.id })
            assertFalse(viewModel.uiState.value.isLoading)
            assertEquals(setOf("bob-1"), realPinnedRepo.pinnedIds.first())
        } finally {
            dataStoreScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `account switch while currentSnapshot is blocked during createRandomMask rejects without write or event`() = runTest {
        val sessionDelegate = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val snapshotEntered = CompletableDeferred<Unit>()
        val releaseSnapshot = CompletableDeferred<Unit>()
        val blockingSession = object : com.fastmask.domain.repository.SessionRepository by sessionDelegate {
            override suspend fun currentSnapshot(): com.fastmask.domain.repository.SessionSnapshot {
                snapshotEntered.complete(Unit)
                releaseSnapshot.await()
                return sessionDelegate.currentSnapshot()
            }
        }
        val repo = FakeMaskedEmailRepository()
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = blockingSession,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailListEvent>()
        val collector = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.createRandomMask()
        snapshotEntered.await()
        assertTrue(viewModel.uiState.value.isCreatingRandom)

        // Simulate sign-in to Account B completing while createRandomMask()'s currentSnapshot() is blocked.
        sessionDelegate.accountOwner = "account:b"
        sessionDelegate.signIn("token-b")

        releaseSnapshot.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(0, repo.createCalls)
        assertTrue(events.isEmpty())
        assertFalse(viewModel.uiState.value.isCreatingRandom)
    }

    @Test
    fun `idle direct account A to B switch invalidates visible state and triggers B reload before response`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-1", email = "alice.shared@fastmail.com", createdAt = t1)
        val maskB = mask("shared-1", email = "bob.shared@fastmail.com", createdAt = t2)
        val fetchGateB = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
        repo.beforeGet = {
            if (repo.getCalls > 1) fetchGateB.await()
        }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("shared-1"))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        assertEquals(listOf(maskA), viewModel.uiState.value.emails)
        assertFalse(viewModel.uiState.value.isLoading)
        viewModel.enterSelectionMode("shared-1")
        assertTrue(viewModel.uiState.value.isSelectionMode)

        // Direct A -> B switch while idle (Session.ACCOUNT unchanged, no signOut, no onScreenResumed).
        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        runCurrent()

        // Before B's network response arrives: A's masks & selection are gone, B is loading.
        assertEquals(Session.ACCOUNT, sessionRepo.session.value)
        assertEquals(sessionRepo.accountGeneration, viewModel.uiState.value.accountGeneration)
        assertTrue(viewModel.uiState.value.emails.isEmpty())
        assertTrue(viewModel.uiState.value.filteredEmails.isEmpty())
        assertTrue(viewModel.uiState.value.sections.isEmpty())
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertTrue(viewModel.uiState.value.selectedIds.isEmpty())
        assertTrue(viewModel.uiState.value.isLoading)
        assertEquals(2, repo.getCalls)

        // Release B's network response and verify B's recycled-ID mask renders cleanly.
        fetchGateB.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(maskB), viewModel.uiState.value.emails)
        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.isSelectionMode)
    }

    @Test
    fun `stale row actions for recycled mask ID are rejected immediately after account generation change`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-1", email = "alice.shared@fastmail.com", createdAt = t1)
        val maskB = mask("shared-1", email = "bob.shared@fastmail.com", createdAt = t2)
        val fetchGateB = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
        repo.beforeGet = {
            if (repo.getCalls > 1) fetchGateB.await()
        }
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()
        assertEquals(listOf(maskA), viewModel.uiState.value.emails)

        // Advance account generation directly A -> B WITHOUT running the collector yet (pre-invalidation race).
        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")

        // Stale row actions invoked with Account A's recycled mask ID must all be rejected.
        viewModel.togglePin(maskA)
        viewModel.toggleMaskState(maskA)
        viewModel.archiveMask(maskA)
        viewModel.enterSelectionMode(maskA.id)
        viewModel.toggleSelection(maskA.id)
        viewModel.openHygieneSheet()
        runCurrent()

        assertEquals(0, repo.updateCalls)
        assertEquals(0, repo.archiveCalls)
        assertTrue(pinnedRepo.pinnedIds.value.isEmpty())
        assertFalse(viewModel.uiState.value.isSelectionMode)
        assertFalse(viewModel.uiState.value.hygieneSheetVisible)
        assertTrue(viewModel.uiState.value.emails.isEmpty())

        fetchGateB.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(maskB), viewModel.uiState.value.emails)
    }

    @Test
    fun `SIGNED_OUT to ACCOUNT with delayed SessionRepositoryImpl publish still reloads once finalized`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("delayed-signin-publish").toFile()
        try {
            val dispatcher = mainDispatcherRule.dispatcher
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
            val sessionStore = mockk<SessionStore>(relaxed = true) {
                coEvery { isDemo() } answers { storedDemo }
                coEvery { endDemo() } answers { storedDemo = false }
                coEvery { accountBinding() } returns null
                every { tutorialCompleted } returns flowOf(true)
            }
            val clearEntered = CompletableDeferred<Unit>()
            val releaseClear = CompletableDeferred<Unit>()
            val pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true) {
                coEvery { clear() } coAnswers {
                    clearEntered.complete(Unit)
                    releaseClear.await()
                }
            }
            val cacheDir = File(tempDir, "export-cache").apply { mkdirs() }
            val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
            val sessionRepo = SessionRepositoryImpl(
                tokenStorage = tokenStorage,
                jmapApi = jmapApi,
                store = sessionStore,
                demoRepository = DemoMaskedEmailRepositoryImpl(),
                exportCache = ExportCache(mockContext, dispatcher),
                maskCache = mockk<MaskedEmailCache>(relaxed = true),
                pinnedMasksStore = pinnedMasksStore,
                watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
                watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
                watchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
                widgetSetting = FakeWidgetSetting(),
                ioDispatcher = dispatcher,
            )
            // Start signed out.
            assertEquals(Session.SIGNED_OUT, sessionRepo.current())

            val maskA = mask("alice-1", email = "alice@fastmail.com", createdAt = t1)
            val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = dispatcher,
            )
            advanceUntilIdle()
            val initialGets = repo.getCalls

            // Sign in and pause inside clearAccountCaches() AFTER _accountGeneration increments
            // and BEFORE final publish(Session.ACCOUNT).
            val signInJob = backgroundScope.launch {
                try {
                    assertTrue(sessionRepo.signIn("token-a").isSuccess)
                } catch (t: Throwable) {
                    clearEntered.completeExceptionally(t)
                    throw t
                }
            }
            runCurrent()
            clearEntered.await()

            // Generation has already bumped while session.value is still SIGNED_OUT.
            assertEquals(Session.SIGNED_OUT, sessionRepo.session.value)
            assertEquals(sessionRepo.accountGeneration, viewModel.uiState.value.accountGeneration)
            assertEquals(initialGets, repo.getCalls)

            // Release clearAccountCaches() -> publish(Session.ACCOUNT) finishes -> ViewModel must reload.
            releaseClear.complete(Unit)
            signInJob.join()
            advanceUntilIdle()

            assertEquals(Session.ACCOUNT, sessionRepo.session.value)
            assertEquals(initialGets + 1, repo.getCalls)
            assertEquals(listOf(maskA), viewModel.uiState.value.emails)
            assertFalse(viewModel.uiState.value.isLoading)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `ACCOUNT to SIGNED_OUT with delayed SessionRepositoryImpl publish clears search and enqueues no fetch`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("delayed-signout-publish").toFile()
        try {
            val dispatcher = mainDispatcherRule.dispatcher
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
            val sessionStore = mockk<SessionStore>(relaxed = true) {
                coEvery { isDemo() } answers { storedDemo }
                coEvery { endDemo() } answers { storedDemo = false }
                coEvery { accountBinding() } returns null
                every { tutorialCompleted } returns flowOf(true)
            }
            var gateSignOutClear = false
            val clearEntered = CompletableDeferred<Unit>()
            val releaseClear = CompletableDeferred<Unit>()
            val pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true) {
                coEvery { clear() } coAnswers {
                    if (gateSignOutClear) {
                        clearEntered.complete(Unit)
                        releaseClear.await()
                    }
                }
            }
            val cacheDir = File(tempDir, "export-cache").apply { mkdirs() }
            val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
            val sessionRepo = SessionRepositoryImpl(
                tokenStorage = tokenStorage,
                jmapApi = jmapApi,
                store = sessionStore,
                demoRepository = DemoMaskedEmailRepositoryImpl(),
                exportCache = ExportCache(mockContext, dispatcher),
                maskCache = mockk<MaskedEmailCache>(relaxed = true),
                pinnedMasksStore = pinnedMasksStore,
                watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
                watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
                watchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
                widgetSetting = FakeWidgetSetting(),
                ioDispatcher = dispatcher,
            )
            assertTrue(sessionRepo.signIn("token-a").isSuccess)

            val savedStateHandle = SavedStateHandle()
            val maskA = mask("alice-1", email = "alice.secret@fastmail.com", createdAt = t1)
            val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = savedStateHandle,
                defaultDispatcher = dispatcher,
            )
            advanceUntilIdle()
            viewModel.onSearchQueryChange("alice.secret")
            advanceUntilIdle()
            assertEquals("alice.secret", viewModel.searchQuery.value)
            assertEquals("alice.secret", viewModel.uiState.value.appliedSearchQuery)
            assertEquals("alice.secret", savedStateHandle.get<String>(ListDerivationPipeline.KEY_SEARCH_QUERY))
            val getsBeforeSignOut = repo.getCalls

            // Sign out and pause inside clearAccountCaches() AFTER _accountGeneration increments
            // and BEFORE final publish(Session.SIGNED_OUT).
            gateSignOutClear = true
            val signOutJob = backgroundScope.launch {
                try {
                    sessionRepo.signOut()
                } catch (t: Throwable) {
                    clearEntered.completeExceptionally(t)
                    throw t
                }
            }
            runCurrent()
            clearEntered.await()

            // Generation bumped while session.value is still ACCOUNT: state & search must clear immediately
            // and NO fetch may be enqueued.
            assertEquals(Session.ACCOUNT, sessionRepo.session.value)
            assertTrue(viewModel.uiState.value.emails.isEmpty())
            assertEquals("", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.appliedSearchQuery)
            assertFalse(savedStateHandle.contains(ListDerivationPipeline.KEY_SEARCH_QUERY))
            assertEquals(getsBeforeSignOut, repo.getCalls)

            // Release clearAccountCaches() -> publish(Session.SIGNED_OUT) finishes -> STILL zero fetches.
            releaseClear.complete(Unit)
            signOutJob.join()
            advanceUntilIdle()

            assertEquals(Session.SIGNED_OUT, sessionRepo.session.value)
            assertEquals(getsBeforeSignOut, repo.getCalls)
            assertTrue(viewModel.uiState.value.emails.isEmpty())
            assertEquals("", viewModel.searchQuery.value)
            assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `direct account A to B switch clears search query so Account A text cannot leak or filter Account B`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("a1", email = "alice.private@fastmail.com", createdAt = t1)
        val maskB = mask("b1", email = "bob.work@fastmail.com", createdAt = t2)
        val savedStateHandle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = savedStateHandle,
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        viewModel.onSearchQueryChange("alice.private")
        advanceUntilIdle()
        assertEquals("alice.private", viewModel.searchQuery.value)
        assertEquals("alice.private", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(listOf(maskA), viewModel.uiState.value.filteredEmails)

        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()

        assertEquals("", viewModel.searchQuery.value)
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        assertFalse(savedStateHandle.contains(ListDerivationPipeline.KEY_SEARCH_QUERY))
        assertEquals(listOf(maskB), viewModel.uiState.value.emails)
        assertEquals(listOf(maskB), viewModel.uiState.value.filteredEmails)
    }

    @Test
    fun `mutations queued before direct A to B switch cannot execute with Account B credentials on recycled mask IDs`() = runTest(mainDispatcherRule.dispatcher) {
        val tempDir = Files.createTempDirectory("queued-before-switch-recycled").toFile()
        val dataStoreScope = kotlinx.coroutines.CoroutineScope(mainDispatcherRule.dispatcher + kotlinx.coroutines.SupervisorJob())
        try {
            val dispatcher = mainDispatcherRule.dispatcher
            var storedToken: String? = null
            val tokenStorage = mockk<TokenStorage> {
                every { hasToken() } answers { storedToken != null }
                every { getToken() } answers { storedToken }
                every { saveToken(any()) } answers { storedToken = firstArg() }
                every { clearToken() } answers { storedToken = null }
            }
            val tokenBMutationCalls = mutableListOf<String>()
            val jmapApi = mockk<JmapApi> {
                justRun { clearSession() }
                coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
                coEvery { getMaskedEmailsWithState("token-a") } returns Result.success(
                    com.fastmask.data.api.MaskedEmailGetResponse(
                        state = "state-a",
                        list = listOf(
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-toggle", email = "a.toggle@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-archive", email = "a.archive@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-pin", email = "a.pin@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-bulk-disable", email = "a.bdis@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-bulk-archive", email = "a.barch@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-restore", email = "a.restore@fastmail.com", state = EmailState.DELETED),
                        ),
                    ),
                )
                coEvery { getMaskedEmailsWithState("token-b") } returns Result.success(
                    com.fastmask.data.api.MaskedEmailGetResponse(
                        state = "state-b",
                        list = listOf(
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-toggle", email = "b.toggle@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-archive", email = "b.archive@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-pin", email = "b.pin@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-bulk-disable", email = "b.bdis@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-bulk-archive", email = "b.barch@fastmail.com", state = EmailState.ENABLED),
                            com.fastmask.data.api.MaskedEmailDto(id = "shared-restore", email = "b.restore@fastmail.com", state = EmailState.ENABLED),
                        ),
                    ),
                )
                coEvery { updateMaskedEmail(any(), any(), any()) } answers {
                    val token = firstArg<String>()
                    val id = secondArg<String>()
                    if (token == "token-b") tokenBMutationCalls += "update:$id"
                    Result.success(com.fastmask.data.api.MaskedEmailDto(id = id, email = "$id@fastmail.com", state = EmailState.DISABLED))
                }
                coEvery { updateMaskedEmails(any(), any()) } answers {
                    val token = firstArg<String>()
                    val updates = secondArg<Map<String, UpdateMaskedEmailParams>>()
                    if (token == "token-b") tokenBMutationCalls += "batch:${updates.keys.sorted()}"
                    Result.success(BatchMutationResult(succeededIds = updates.keys, failedIds = emptySet()))
                }
            }
            var storedDemo = false
            val sessionStore = mockk<SessionStore>(relaxed = true) {
                coEvery { isDemo() } answers { storedDemo }
                coEvery { endDemo() } answers { storedDemo = false }
                coEvery { accountBinding() } returns null
                every { tutorialCompleted } returns flowOf(true)
            }
            val pinStore = PinnedMasksStore(
                PreferenceDataStoreFactory.create(
                    scope = dataStoreScope,
                    produceFile = { File(tempDir, "pinned.preferences_pb") },
                ),
            )
            val cacheDir = File(tempDir, "export-cache").apply { mkdirs() }
            val mockContext = mockk<Context> { every { this@mockk.cacheDir } returns cacheDir }
            val maskCache = mockk<MaskedEmailCache>(relaxed = true) {
                every { snapshotUpdates } returns kotlinx.coroutines.flow.emptyFlow()
                coEvery { refreshWithState(any(), any(), any()) } coAnswers {
                    val block = thirdArg<suspend (com.fastmask.data.local.CachedSnapshotState?) -> Result<com.fastmask.data.local.SyncedMasks>>()
                    block(null).map { it.masks }
                }
            }
            val sessionRepo = SessionRepositoryImpl(
                tokenStorage = tokenStorage,
                jmapApi = jmapApi,
                store = sessionStore,
                demoRepository = DemoMaskedEmailRepositoryImpl(),
                exportCache = ExportCache(mockContext, dispatcher),
                maskCache = maskCache,
                pinnedMasksStore = pinStore,
                watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
                watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
                watchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
                widgetSetting = FakeWidgetSetting(),
                ioDispatcher = dispatcher,
            )
            val pinnedRepo = com.fastmask.data.repository.PinnedMasksRepositoryImpl(
                store = pinStore,
                tokenStorage = tokenStorage,
                sessionRepository = sessionRepo,
                ioDispatcher = dispatcher,
            )
            val realRepo = com.fastmask.data.repository.MaskedEmailRepositoryImpl(
                jmapApi = jmapApi,
                tokenStorage = tokenStorage,
                cache = maskCache,
                ioDispatcher = dispatcher,
                appScope = backgroundScope,
                reviewTrigger = mockk(relaxed = true),
                sessionRepository = sessionRepo,
            )
            val dispatcherRepo = com.fastmask.data.repository.MaskedEmailRepositoryDispatcher(
                sessionRepository = sessionRepo,
                realRepo = realRepo,
                demoRepo = DemoMaskedEmailRepositoryImpl(),
            )

            assertTrue(sessionRepo.signIn("token-a").isSuccess)
            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = dispatcherRepo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = pinnedRepo,
                watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = dispatcher,
            )
            advanceUntilIdle()
            assertEquals(6, viewModel.uiState.value.emails.size)

            // Hold lock on "shared-restore" so restoreMask queues behind it.
            val holdJob = backgroundScope.launch {
                viewModel.holdWhile("shared-restore")
            }
            runCurrent()

            val byId = viewModel.uiState.value.emails.associateBy { it.id }
            // Queue ALL Account A mutations BEFORE switching to Account B (StandardTestDispatcher holds them queued).
            viewModel.toggleMaskState(byId.getValue("shared-toggle"))
            viewModel.archiveMask(byId.getValue("shared-archive"))
            viewModel.togglePin(byId.getValue("shared-pin"))
            viewModel.bulkDisableMasks(setOf("shared-bulk-disable"))
            viewModel.bulkArchiveMasks(setOf("shared-bulk-archive"))
            viewModel.restoreMask("shared-restore", EmailState.ENABLED)

            // Switch directly Account A -> Account B BEFORE any of the queued mutation coroutines run.
            assertTrue(sessionRepo.signIn("token-b").isSuccess)
            holdJob.cancel()
            advanceUntilIdle()

            assertTrue(
                "No queued Account A mutation may run against Account B's credentials, got: $tokenBMutationCalls",
                tokenBMutationCalls.isEmpty(),
            )
            assertTrue(
                "Queued Account A togglePin must not pin Account B's recycled mask ID",
                pinnedRepo.pinnedIds.first().isEmpty(),
            )
            assertEquals(null, viewModel.uiState.value.error)
            assertEquals(
                setOf(
                    "b.toggle@fastmail.com",
                    "b.archive@fastmail.com",
                    "b.pin@fastmail.com",
                    "b.bdis@fastmail.com",
                    "b.barch@fastmail.com",
                    "b.restore@fastmail.com",
                ),
                viewModel.uiState.value.emails.mapTo(mutableSetOf()) { it.email },
            )
        } finally {
            dataStoreScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `gated A bulk mutation across direct A to B switch with recycled ID lets B restore and Undo progress and unlock without A touching B lock`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t1)
        val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.DELETED, createdAt = t2)

        val aBulkStarted = CompletableDeferred<Unit>()
        val releaseABulk = CompletableDeferred<Unit>()
        val bFirstRestoreStarted = CompletableDeferred<Unit>()
        val releaseBFirstRestore = CompletableDeferred<Unit>()
        val bRecordedUpdates = mutableListOf<Pair<String, EmailState?>>()

        val repo = FakeMaskedEmailRepository(emails = listOf(maskA)).apply {
            beforeBatchUpdate = {
                if (aBulkStarted.complete(Unit)) {
                    releaseABulk.await()
                }
            }
            beforeUpdate = {
                if (bFirstRestoreStarted.complete(Unit)) {
                    releaseBFirstRestore.await()
                }
            }
        }
        val trackingRepo = object : com.fastmask.domain.repository.MaskedEmailRepository by repo {
            override suspend fun updateMaskedEmail(
                id: String,
                params: UpdateMaskedEmailParams,
                expectedGeneration: Long?,
            ): Result<com.fastmask.domain.model.MaskedEmail?> {
                val result = repo.updateMaskedEmail(id, params, expectedGeneration)
                if (expectedGeneration == sessionRepo.accountGeneration) {
                    bRecordedUpdates += id to params.state
                }
                return result
            }
        }

        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = trackingRepo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()
        assertEquals(listOf(maskA), viewModel.uiState.value.emails)

        // 1. Start a gated bulk mutation for recycled ID "shared-x" on Account A.
        viewModel.bulkDisableMasks(setOf("shared-x"))
        runCurrent()
        aBulkStarted.await()
        assertEquals(setOf("shared-x"), viewModel.uiState.value.pendingMutationIds)
        assertTrue(viewModel.uiState.value.isBulkUpdating)

        // 2. Switch directly Account A -> Account B with the same recycled mask ID "shared-x".
        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()

        val generationB = sessionRepo.accountGeneration
        assertEquals(generationB, viewModel.uiState.value.accountGeneration)
        assertEquals(listOf(maskB), viewModel.uiState.value.emails)
        assertTrue(
            "Stale Account A lock must be invalidated on switch to Account B",
            viewModel.uiState.value.pendingMutationIds.isEmpty(),
        )
        assertFalse(viewModel.uiState.value.isBulkUpdating)

        // 3. While Account A's bulk mutation is STILL in flight, Account B triggers restore/Undo
        //    on recycled ID "shared-x" (and queues a follow-up Undo behind B's active restore).
        viewModel.restoreMask("shared-x", EmailState.ENABLED)
        runCurrent()
        bFirstRestoreStarted.await()
        assertEquals(setOf("shared-x"), viewModel.uiState.value.pendingMutationIds)

        viewModel.restoreMask("shared-x", EmailState.DISABLED)
        runCurrent()

        // 4. Release Account A's gated bulk mutation while Account B's restore is still active.
        releaseABulk.complete(Unit)
        runCurrent()

        // Account A's completion must NOT release B's active lock, promote/drop B's queued Undo, or set an error.
        assertEquals(
            "Account A completion must not release Account B's lock",
            setOf("shared-x"),
            viewModel.uiState.value.pendingMutationIds,
        )
        assertTrue("Account B's first restore should still be waiting", bRecordedUpdates.isEmpty())
        assertEquals(null, viewModel.uiState.value.error)

        // 5. Release Account B's first restore -> B's queued Undo is promoted, executes, and unlocks cleanly.
        releaseBFirstRestore.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf("shared-x" to EmailState.ENABLED, "shared-x" to EmailState.DISABLED),
            bRecordedUpdates,
        )
        assertTrue(
            "Account B's recycled mask ID must unlock after its restore/Undo completes",
            viewModel.uiState.value.pendingMutationIds.isEmpty(),
        )
        assertEquals(null, viewModel.uiState.value.error)
    }

    @Test
    fun `PendingMutationLock binds active and queued ownership to generation and invalidates only old generations`() {
        var liveGeneration = 1L
        val uiState = kotlinx.coroutines.flow.MutableStateFlow(MaskedEmailListUiState(accountGeneration = 1L))
        val mutationLock = PendingMutationLock(uiState) { liveGeneration }

        // Generation 1 acquires lock on "x".
        assertTrue(mutationLock.tryAcquireAll(setOf("x"), generation = 1L))
        assertEquals(setOf("x"), uiState.value.pendingMutationIds)

        // Switch live generation to 2; Generation 2 acquires "x" and queues a follow-up restore.
        liveGeneration = 2L
        val restoreB1 = QueuedRestore(targetState = EmailState.ENABLED)
        val restoreB2 = QueuedRestore(targetState = EmailState.DISABLED)
        assertTrue(mutationLock.tryAcquireOrQueueRestore("x", restoreB1, expectedGeneration = 2L))
        assertFalse(mutationLock.tryAcquireOrQueueRestore("x", restoreB2, expectedGeneration = 2L))
        assertEquals(setOf("x"), uiState.value.pendingMutationIds)

        // Old generation 1 cannot finish, handoff, or clear generation 2's active lock or queued restore.
        assertEquals(
            emptyMap<String, QueuedRestore>(),
            mutationLock.finishOrHandoffAll(setOf("x"), generation = 1L) { _, _ -> true },
        )
        mutationLock.clearAll(setOf("x"), generation = 1L)
        assertEquals(setOf("x"), uiState.value.pendingMutationIds)

        // Invalidating stale generations for active generation 2 must preserve generation 2's locks.
        mutationLock.invalidateStaleGenerations(activeGeneration = 2L)
        assertEquals(setOf("x"), uiState.value.pendingMutationIds)

        // Generation 2 finishes its first restore -> promotes its own queued restoreB2.
        assertEquals(
            mapOf("x" to restoreB2),
            mutationLock.finishOrHandoffAll(setOf("x"), generation = 2L) { _, _ -> true },
        )
        assertEquals(setOf("x"), uiState.value.pendingMutationIds)

        // Generation 2 completes restoreB2 -> unlocks cleanly.
        assertEquals(null, mutationLock.finishOrHandoff("x", generation = 2L) { false })
        assertTrue(uiState.value.pendingMutationIds.isEmpty())
    }

    @Test
    fun `A bulk handoff queued immediately before direct A to B switch with recycled ID makes no B mutation on release`() = runTest {
        val scheduler = TestCoroutineScheduler()
        val delegateMain = StandardTestDispatcher(scheduler)
        val heldDispatches = ArrayDeque<Pair<kotlin.coroutines.CoroutineContext, Runnable>>()
        var holdNextDispatches = false
        val gatedMain = object : CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                if (holdNextDispatches) {
                    heldDispatches.addLast(context to block)
                } else {
                    delegateMain.dispatch(context, block)
                }
            }
        }
        fun releaseGatedDispatches() {
            holdNextDispatches = false
            while (heldDispatches.isNotEmpty()) {
                val (ctx, runnable) = heldDispatches.removeFirst()
                delegateMain.dispatch(ctx, runnable)
            }
        }

        Dispatchers.setMain(gatedMain)
        try {
            val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
                accountOwner = "account:a"
            }
            val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t1)
            val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.DISABLED, createdAt = t2)

            val aBulkStarted = CompletableDeferred<Unit>()
            val releaseABulk = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(emails = listOf(maskA)).apply {
                beforeBatchUpdate = {
                    if (aBulkStarted.complete(Unit)) {
                        releaseABulk.await()
                        // Hold any coroutines launched right after mutate() finishes (including A's handoff Undo).
                        holdNextDispatches = true
                    }
                }
            }

            val viewModel = MaskedEmailListViewModel(
                maskedEmailRepository = repo,
                sessionRepository = sessionRepo,
                maskSortSetting = FakeMaskSortSetting(),
                pinnedMasksRepository = FakePinnedMasksRepository(),
                watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
                swipeActionSetting = FakeSwipeActionSetting(),
                savedStateHandle = SavedStateHandle(),
                defaultDispatcher = delegateMain,
            )
            scheduler.advanceUntilIdle()
            assertEquals(listOf(maskA), viewModel.uiState.value.emails)

            // 1. Start gated bulk disable on Account A for recycled ID "shared-x".
            viewModel.bulkDisableMasks(setOf("shared-x"))
            scheduler.runCurrent()
            aBulkStarted.await()
            assertEquals(setOf("shared-x"), viewModel.uiState.value.pendingMutationIds)

            // 2. Queue Account A's Undo restore while Account A's bulk mutation is in flight.
            viewModel.restoreMask("shared-x", EmailState.ENABLED)
            scheduler.runCurrent()

            // 3. Complete Account A's bulk batch so launchHandoffRestores queues A's Undo coroutine on gatedMain.
            releaseABulk.complete(Unit)
            scheduler.runCurrent()
            assertTrue(
                "Account A's handoff Undo coroutine should be queued on the gated dispatcher",
                heldDispatches.isNotEmpty(),
            )
            assertEquals(0, repo.updateCalls)

            // 4. Switch directly Account A -> Account B with the same recycled ID "shared-x" BEFORE releasing gatedMain.
            repo.emails = listOf(maskB)
            sessionRepo.accountOwner = "account:b"
            sessionRepo.signIn("token-b")
            val generationB = sessionRepo.accountGeneration

            // 5. Release the gated dispatcher so A's queued handoff coroutine executes after the switch.
            releaseGatedDispatches()
            scheduler.advanceUntilIdle()

            assertEquals(
                "Stale Account A handoff Undo must not execute any repository mutation after switching to B",
                0,
                repo.updateCalls,
            )
            assertEquals(generationB, viewModel.uiState.value.accountGeneration)
            assertEquals(listOf(maskB), viewModel.uiState.value.emails)
            assertTrue(viewModel.uiState.value.pendingMutationIds.isEmpty())
            assertEquals(null, viewModel.uiState.value.error)
        } finally {
            Dispatchers.setMain(mainDispatcherRule.dispatcher)
        }
    }

    @Test
    fun `archiveMask rechecks account generation after suspended watch cleanup before emitting MaskArchived`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t1)
        val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))

        val unwatchStarted = CompletableDeferred<Unit>()
        val releaseUnwatch = CompletableDeferred<Unit>()
        val delegateWatched = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("shared-x" to 1_234L),
            currentOwner = "account:a",
            currentGeneration = sessionRepo.accountGeneration,
        )
        val gatedWatched = object : com.fastmask.domain.repository.WatchedMasksRepository by delegateWatched {
            override suspend fun unwatchAll(
                ids: Set<String>,
                expectedGeneration: Long?,
            ): com.fastmask.domain.repository.WatchUndoSnapshot? {
                if (unwatchStarted.complete(Unit)) {
                    releaseUnwatch.await()
                }
                return delegateWatched.unwatchAll(ids, expectedGeneration)
            }
        }

        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = gatedWatched,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        viewModel.archiveMask(maskA)
        runCurrent()
        unwatchStarted.await()

        // Switch directly A -> B while unwatchAll is suspended.
        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()

        // Release suspended watch cleanup; stale MaskArchived Undo event must NOT be emitted into Account B.
        releaseUnwatch.complete(Unit)
        advanceUntilIdle()

        assertTrue(
            "Stale MaskArchived Undo event must not be emitted after A->B switch during watch cleanup",
            events.filterIsInstance<MaskedEmailListEvent.MaskArchived>().isEmpty(),
        )
        collectJob.cancel()
    }

    @Test
    fun `bulkArchiveMasks rechecks account generation after suspended watch cleanup before emitting MasksBulkArchived`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t1)
        val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.ENABLED, createdAt = t2)
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))

        val unwatchStarted = CompletableDeferred<Unit>()
        val releaseUnwatch = CompletableDeferred<Unit>()
        val delegateWatched = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("shared-x" to 1_234L),
            currentOwner = "account:a",
            currentGeneration = sessionRepo.accountGeneration,
        )
        val gatedWatched = object : com.fastmask.domain.repository.WatchedMasksRepository by delegateWatched {
            override suspend fun unwatchAll(
                ids: Set<String>,
                expectedGeneration: Long?,
            ): com.fastmask.domain.repository.WatchUndoSnapshot? {
                if (unwatchStarted.complete(Unit)) {
                    releaseUnwatch.await()
                }
                return delegateWatched.unwatchAll(ids, expectedGeneration)
            }
        }

        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = gatedWatched,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }

        viewModel.bulkArchiveMasks(setOf("shared-x"))
        runCurrent()
        unwatchStarted.await()

        // Switch directly A -> B while bulk unwatchAll is suspended.
        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()

        // Release suspended watch cleanup; stale MasksBulkArchived Undo event must NOT be emitted into Account B.
        releaseUnwatch.complete(Unit)
        advanceUntilIdle()

        assertTrue(
            "Stale MasksBulkArchived Undo event must not be emitted after A->B switch during watch cleanup",
            events.filterIsInstance<MaskedEmailListEvent.MasksBulkArchived>().isEmpty(),
        )
        assertEquals(null, viewModel.uiState.value.error)
        collectJob.cancel()
    }


    @Test
    fun `buffered single mutation event from A is not delivered to recycled ID on B`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED)
        val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        // Complete the action while A owns the row, with no active event collector.
        viewModel.toggleMaskState(maskA)
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)

        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()
        assertEquals(listOf(maskB), viewModel.uiState.value.emails)

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }
        runCurrent()
        assertTrue("An Undo from A was delivered after B took ownership", events.isEmpty())
        assertEquals(1, repo.updateCalls)

        // The current account must continue to receive its own Undo events.
        viewModel.toggleMaskState(maskB)
        advanceUntilIdle()
        assertEquals(2, repo.updateCalls)
        assertEquals(
            listOf(MaskedEmailListEvent.MaskStateUpdated("shared-x", EmailState.DISABLED, EmailState.ENABLED)),
            events.filterIsInstance<MaskedEmailListEvent.MaskStateUpdated>(),
        )
        collectJob.cancel()
    }

    @Test
    fun `buffered bulk mutation event from A is ignored after B reuses the mask ID`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val maskA = mask("shared-x", email = "alice.shared@fastmail.com", state = EmailState.ENABLED)
        val maskB = mask("shared-x", email = "bob.shared@fastmail.com", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(maskA))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        viewModel.bulkDisableMasks(setOf("shared-x"))
        advanceUntilIdle()
        assertEquals(1, repo.batchUpdateCalls)

        repo.emails = listOf(maskB)
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        advanceUntilIdle()
        assertEquals(listOf(maskB), viewModel.uiState.value.emails)

        val events = mutableListOf<MaskedEmailListEvent>()
        val collectJob = backgroundScope.launch(mainDispatcherRule.dispatcher) {
            viewModel.events.collect { events += it }
        }
        runCurrent()
        assertTrue("A bulk Undo was delivered to B's recycled IDs", events.isEmpty())
        assertEquals(1, repo.batchUpdateCalls)

        viewModel.bulkDisableMasks(setOf("shared-x"))
        advanceUntilIdle()
        assertEquals(2, repo.batchUpdateCalls)
        assertEquals(
            listOf(MaskedEmailListEvent.MasksBulkStateUpdated(EmailState.DISABLED, mapOf("shared-x" to EmailState.ENABLED))),
            events.filterIsInstance<MaskedEmailListEvent.MasksBulkStateUpdated>(),
        )
        collectJob.cancel()
    }

    @Test
    fun `recent searches record only on explicit submit, replay chip, remove single, and clear all`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", forDomain = "amazon.com", description = "Amazon"),
                mask("m2", forDomain = "github.com", description = "GitHub"),
            ),
        )
        val recentRepo = com.fastmask.testutil.FakeRecentSearchesRepository()
        val viewModel = vm(repo = repo, recentSearchesRepo = recentRepo)
        advanceUntilIdle()

        // Debounced typing must NOT record to recent searches.
        viewModel.onSearchQueryChange("amazon")
        advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS + 50L)
        advanceUntilIdle()
        assertTrue("Typing must not persist recent searches", recentRepo.recordCalls.isEmpty())
        assertTrue(viewModel.uiState.value.recentSearches.isEmpty())

        // Explicit submit records trimmed query with current account generation.
        viewModel.onSearchQueryChange("  amazon.com  ")
        viewModel.recordRecentSearch()
        advanceUntilIdle()
        assertEquals(listOf("amazon.com"), viewModel.uiState.value.recentSearches)
        assertEquals(listOf("amazon.com" to session.accountGeneration), recentRepo.recordCalls)

        // Blank query is ignored.
        viewModel.recordRecentSearch("   ")
        advanceUntilIdle()
        assertEquals(1, recentRepo.recordCalls.size)

        // Selecting a chip replays it into searchQuery and promotes it to the top.
        recentRepo.setQueries(listOf("github", "amazon.com"))
        advanceUntilIdle()
        viewModel.selectRecentSearch("amazon.com")
        advanceUntilIdle()
        assertEquals("amazon.com", viewModel.searchQuery.value)
        assertEquals(listOf("amazon.com", "github"), viewModel.uiState.value.recentSearches)

        // Removing a single chip drops only that entry.
        viewModel.removeRecentSearch("github")
        advanceUntilIdle()
        assertEquals(listOf("amazon.com"), viewModel.uiState.value.recentSearches)

        // Clearing removes all entries.
        viewModel.clearRecentSearches()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.recentSearches.isEmpty())
        assertEquals(listOf(session.accountGeneration), recentRepo.clearGenerations)
    }

    @Test
    fun `openHygieneSheet computes report on demand and selects firstNonEmptyBucket instead of locking onto PENDING`() = runTest {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val dup1 = mask("dup-1", state = EmailState.ENABLED, forDomain = "https://shop.example", description = "Shop 1", createdAt = now)
        val dup2 = mask("dup-2", state = EmailState.ENABLED, forDomain = "http://www.shop.example", description = "Shop 2", createdAt = now)
        val repo = FakeMaskedEmailRepository(emails = listOf(dup1, dup2))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            recentSearchesRepository = com.fastmask.testutil.FakeRecentSearchesRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }
        advanceUntilIdle()

        // While closed, hygiene report has not been computed yet.
        assertFalse(viewModel.uiState.value.hygieneSheetVisible)
        assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, viewModel.uiState.value.hygieneReport)
        org.junit.Assert.assertNull(viewModel.uiState.value.selectedHygieneBucket)

        // Opening the sheet computes the full report and picks DUPLICATE_DOMAINS (the first non-empty bucket).
        viewModel.openHygieneSheet()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        assertEquals(1, viewModel.uiState.value.hygieneReport.duplicateDomains.size)
        assertEquals(
            com.fastmask.domain.hygiene.MaskHygieneBucket.DUPLICATE_DOMAINS,
            viewModel.uiState.value.selectedHygieneBucket,
        )
    }

    @Test
    fun `dismiss change cached data and reopen hygiene sheet with delayed dispatcher hides stale report and blocks bulk actions until fresh report arrives`() = runTest {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
        val dormantMask = mask(
            id = "dormant-1",
            state = EmailState.ENABLED,
            forDomain = "shop.example",
            description = "Shop",
            createdAt = now.minusSeconds(thresholdSeconds + 86_400L),
            lastMessageAt = null,
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(dormantMask))
        val queuedBlocks = ArrayDeque<Runnable>()
        var pauseDefaultDispatcher = false
        val controllableDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                if (pauseDefaultDispatcher) {
                    queuedBlocks.addLast(block)
                } else {
                    mainDispatcherRule.dispatcher.dispatch(context, block)
                }
            }
        }
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            recentSearchesRepository = com.fastmask.testutil.FakeRecentSearchesRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = controllableDispatcher,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }
        advanceUntilIdle()

        // Open hygiene sheet -> dormant-1 is shown.
        viewModel.openHygieneSheet()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isHygieneReportLoading)
        assertEquals(listOf("dormant-1"), viewModel.uiState.value.hygieneReport.dormant.map { it.id })

        // Dismiss -> report is cleared.
        viewModel.dismissHygieneSheet()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.hygieneSheetVisible)
        assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, viewModel.uiState.value.hygieneReport)

        // While hidden, dormant-1 receives recent mail (no longer dormant).
        val updatedMask = dormantMask.copy(lastMessageAt = now.minusSeconds(30L))
        repo.emails = listOf(updatedMask)
        repo.emitChange(com.fastmask.domain.repository.MaskedEmailChange.Upserted(updatedMask))
        advanceUntilIdle()

        // Reopen with delayed defaultDispatcher: stale dormant recommendation is unavailable,
        // loading state is active, and bulkDisableMasks is blocked while loading.
        pauseDefaultDispatcher = true
        viewModel.openHygieneSheet()
        runCurrent()

        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        assertTrue(viewModel.uiState.value.isHygieneReportLoading)
        assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, viewModel.uiState.value.hygieneReport)
        assertTrue(queuedBlocks.isNotEmpty())

        viewModel.bulkDisableMasks(setOf("dormant-1"))
        runCurrent()
        assertEquals(EmailState.ENABLED, repo.emails.single().state)

        // Release delayed dispatcher: fresh report has no dormant masks and loading clears.
        pauseDefaultDispatcher = false
        while (queuedBlocks.isNotEmpty()) {
            mainDispatcherRule.dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, queuedBlocks.removeFirst())
        }
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isHygieneReportLoading)
        assertTrue(viewModel.uiState.value.hygieneReport.dormant.isEmpty())
        assertEquals(EmailState.ENABLED, repo.emails.single().state)
    }

    @Test
    fun `same-turn dismissHygieneSheet and openHygieneSheet recomputes report without extra data or time emissions`() = runTest {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val thresholdSeconds = com.fastmask.domain.hygiene.MaskHygieneAnalyzer.DORMANT_THRESHOLD_DAYS * 86_400L
        val dormantMask = mask(
            id = "dormant-1",
            state = EmailState.ENABLED,
            forDomain = "shop.example",
            description = "Shop",
            createdAt = now.minusSeconds(thresholdSeconds + 86_400L),
            lastMessageAt = null,
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(dormantMask))
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            recentSearchesRepository = com.fastmask.testutil.FakeRecentSearchesRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        ).apply {
            clockMillis = { now.toEpochMilli() }
        }
        advanceUntilIdle()

        // First open populates the dormant report.
        viewModel.openHygieneSheet()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        assertFalse(viewModel.uiState.value.isHygieneReportLoading)
        assertEquals(listOf("dormant-1"), viewModel.uiState.value.hygieneReport.dormant.map { it.id })

        // Close and reopen in the same dispatcher turn without any repository or clock updates.
        viewModel.dismissHygieneSheet()
        viewModel.openHygieneSheet()
        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        assertTrue(viewModel.uiState.value.isHygieneReportLoading)
        assertEquals(com.fastmask.domain.hygiene.MaskHygieneReport.EMPTY, viewModel.uiState.value.hygieneReport)

        // Letting the coroutine run must repopulate the report and clear loading.
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.hygieneSheetVisible)
        assertFalse(viewModel.uiState.value.isHygieneReportLoading)
        assertEquals(listOf("dormant-1"), viewModel.uiState.value.hygieneReport.dormant.map { it.id })
    }

}
