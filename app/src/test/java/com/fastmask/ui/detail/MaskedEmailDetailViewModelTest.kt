@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.detail

import androidx.lifecycle.SavedStateHandle
import com.fastmask.R
import com.fastmask.data.api.JmapException
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.error.InvalidRequestException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.error.ServerErrorException
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.normalized
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.failureForStatus
import com.fastmask.testutil.mask
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.io.IOException

class MaskedEmailDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }

    private fun vm(
        repo: FakeMaskedEmailRepository,
        emailId: String = "m1",
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
        watchedRepo: com.fastmask.testutil.FakeWatchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        watchSettings: com.fastmask.testutil.FakeWatchSettings = com.fastmask.testutil.FakeWatchSettings(),
        confirmDisableSetting: com.fastmask.testutil.FakeConfirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
        sessionRepo: com.fastmask.testutil.FakeSessionRepository = com.fastmask.testutil.FakeSessionRepository(initial = com.fastmask.domain.model.Session.ACCOUNT),
        notificationPromptSetting: com.fastmask.testutil.FakeNotificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
        notificationStatusProvider: com.fastmask.testutil.FakeNotificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
    ) =
        MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to emailId)),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = watchSettings,
            confirmDisableSetting = confirmDisableSetting,
            sessionRepository = sessionRepo,
            notificationPromptSetting = notificationPromptSetting,
            notificationStatusProvider = notificationStatusProvider,
        )

    private fun detailVm(
        handle: SavedStateHandle,
        repo: com.fastmask.domain.repository.MaskedEmailRepository,
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
    ) = MaskedEmailDetailViewModel(
        savedStateHandle = handle,
        maskedEmailRepository = repo,
        pinnedMasksRepository = pinnedRepo,
        watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        watchSettings = com.fastmask.testutil.FakeWatchSettings(),
        confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
        sessionRepository = com.fastmask.testutil.FakeSessionRepository(initial = com.fastmask.domain.model.Session.ACCOUNT),
        notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
        notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
    )

    // --- clearing fields (regression: cleared fields silently reverted) ----

    @Test
    fun `clearing description sends empty string not null`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "old note", forDomain = "example.com"))
        )
        val viewModel = vm(repo)
        advanceUntilIdle() // initial load

        viewModel.onDescriptionChange("")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        // "" = clear on the server; null would mean "unchanged" and the old
        // description would silently survive.
        assertEquals("", repo.lastUpdateParams?.description)
        // Unchanged fields are NOT sent.
        assertNull(repo.lastUpdateParams?.forDomain)
        assertNull(repo.lastUpdateParams?.url)
    }

    @Test
    fun `save with no changes performs no network call`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "note")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(0, repo.updateCalls)
    }

    @Test
    fun `dirty state and save request agree on trimming clearing and missing email`() {
        val unchanged = MaskedEmailDetailUiState(
            email = mask("m1", description = "note"),
            editedDescription = "  note  ",
        )
        assertEquals(false, unchanged.hasChanges)
        assertNull(unchanged.pendingChanges)

        val cleared = unchanged.copy(editedDescription = "   ")
        assertEquals(true, cleared.hasChanges)
        assertEquals("", cleared.pendingChanges?.description)
        assertNull(cleared.pendingChanges?.forDomain)
        assertNull(cleared.pendingChanges?.url)

        val missing = cleared.copy(email = null)
        assertEquals(false, missing.hasChanges)
        assertNull(missing.pendingChanges)
    }

    // --- double-tap guards -------------------------------------------------

    @Test
    fun `rapid double delete fires exactly one request`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.delete()
        viewModel.delete() // second tap in the same frame
        advanceUntilIdle()

        assertEquals(1, repo.archiveCalls)
    }

    @Test
    fun `toggle state updates and reloads on success`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.disable()
        advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }

    @Test
    fun `toggle exposes only the toggle loading operation`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1"))).apply {
            beforeUpdate = { releaseUpdate.await() }
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.disable()
        runCurrent()

        assertEquals(MaskedEmailDetailUpdate.TOGGLE_STATE, viewModel.uiState.value.updateOperation)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.updateOperation)
    }

    @Test
    fun `save exposes only the save loading operation`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old"))).apply {
            beforeUpdate = { releaseUpdate.await() }
        }
        val viewModel = vm(repo)
        advanceUntilIdle()
        viewModel.onDescriptionChange("new")

        viewModel.saveChanges()
        runCurrent()

        assertEquals(MaskedEmailDetailUpdate.SAVE_CHANGES, viewModel.uiState.value.updateOperation)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.updateOperation)
    }

    // --- in-progress edits survive a post-action reload (regression) --------

    @Test
    fun `post-toggle reload keeps in-progress edits`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, description = "old note"))
        )
        val viewModel = vm(repo)
        advanceUntilIdle() // initial load seeds editedDescription = "old note"

        // User is mid-edit, then toggles state; the toggle's success reload must
        // NOT clobber the half-typed description back to the server value.
        viewModel.onDescriptionChange("half-typed draft")
        viewModel.disable()
        advanceUntilIdle()

        assertEquals("half-typed draft", viewModel.uiState.value.editedDescription)
    }

    @Test
    fun `initial load still seeds edit fields from the server`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "seed note", forDomain = "seed.com"))
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertEquals("seed note", viewModel.uiState.value.editedDescription)
        assertEquals("seed.com", viewModel.uiState.value.editedForDomain)
    }

    // --- stale-while-revalidate load (regression: full-list fetch per open) --

    @Test
    fun `initial load uses a single-mask fetch not the whole list`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertEquals(1, repo.getSingleCalls)
        assertEquals("m1", repo.lastGetSingleId)
        assertEquals(0, repo.getCalls)
    }

    @Test
    fun `cache seed renders the mask before the network answers`() = runTest {
        val releaseNetwork = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "fresh")),
            cached = CachedMasks(
                masks = listOf(mask("m1", description = "cached copy")),
                cachedAt = Instant.now(),
            ),
        ).apply {
            beforeGetSingle = { releaseNetwork.await() }
        }
        val viewModel = vm(repo)
        runCurrent() // cache seed has run; network fetch is parked

        assertEquals("cached copy", viewModel.uiState.value.email?.description)
        assertNull(viewModel.uiState.value.error)

        releaseNetwork.complete(Unit)
        advanceUntilIdle()
        // The fresh answer wins once it lands.
        assertEquals("fresh", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `network refresh preserves edited fields and refreshes untouched fields`() = runTest {
        for (field in listOf("description", "domain", "url")) {
            val releaseNetwork = CompletableDeferred<Unit>()
            val repo = FakeMaskedEmailRepository(
                emails = listOf(mask("m1", description = "fresh", forDomain = "fresh.com", url = "https://fresh.com")),
                cached = CachedMasks(
                    masks = listOf(mask("m1", description = "cached", forDomain = "cached.com", url = "https://cached.com")),
                    cachedAt = Instant.now(),
                ),
            ).apply { beforeGetSingle = { releaseNetwork.await() } }
            val viewModel = vm(repo)
            runCurrent()

            when (field) {
                "description" -> viewModel.onDescriptionChange("draft")
                "domain" -> viewModel.onForDomainChange("draft.com")
                "url" -> viewModel.onUrlChange("") // Clearing is also an edit.
            }
            releaseNetwork.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals("fresh", state.email?.description)
            assertEquals(if (field == "description") "draft" else "fresh", state.editedDescription)
            assertEquals(if (field == "domain") "draft.com" else "fresh.com", state.editedForDomain)
            assertEquals(if (field == "url") "" else "https://fresh.com", state.editedUrl)
        }
    }

    // A save that lands while the first network load is still parked applies its
    // server-confirmed mask directly and advances generation so the older parked
    // load cannot overwrite it with stale pre-save data.
    @Test
    fun `a save during an in-flight load applies directly and drops the stale load`() = runTest {
        val release = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "cached copy")),
            cached = CachedMasks(masks = listOf(mask("m1", description = "cached copy")), cachedAt = Instant.now()),
        ).apply { beforeGetSingle = { if (getSingleCalls == 1) release.await() } }
        val viewModel = vm(repo)
        runCurrent() // cache seed rendered; first network load parked

        viewModel.onDescriptionChange("edited")
        viewModel.saveChanges()
        runCurrent()
        assertEquals(1, repo.updateCalls)
        assertEquals("must not issue a follow-up getMaskedEmail", 1, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals("edited", viewModel.uiState.value.email?.description)

        // Release the older initial load carrying stale data; it must not overwrite the save.
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals("edited", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `network failure keeps cached content and degrades to inline error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "cached copy")),
            cached = CachedMasks(masks = listOf(mask("m1")), cachedAt = Instant.now()),
            failure = IOException("offline"),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        // The user still has something to look at and edit…
        assertEquals("m1", viewModel.uiState.value.email?.id)
        // …and the failure is surfaced, not swallowed.
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)
    }

    @Test
    fun `a retry that succeeds clears the inline error over the cached mask`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "fresh copy")),
            cached = CachedMasks(masks = listOf(mask("m1")), cachedAt = Instant.now()),
            failure = IOException("offline"),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = null
        viewModel.loadEmail()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.error)
        assertEquals("fresh copy", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `mask missing on the server shows the load error state`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = emptyList(),
            singleResult = Result.success(null),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.email)
        assertEquals(UiError(R.string.email_detail_error_load, UiErrorAction.RETRY), viewModel.uiState.value.error)
    }

    @Test
    fun `refused token on load asks to sign in again`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = emptyList(), failure = failureForStatus(401))
        val viewModel = vm(repo)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.email)
        assertEquals(
            UiError(R.string.error_auth, UiErrorAction.REAUTHENTICATE),
            viewModel.uiState.value.error,
        )
    }

    @Test
    fun `refused token on save asks to sign in again`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = failureForStatus(401)
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(
            UiError(R.string.error_auth, UiErrorAction.REAUTHENTICATE),
            viewModel.uiState.value.error,
        )
    }

    @Test
    fun `failed save toggle and delete offer retry for non-auth failures`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline")
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)

        viewModel.disable()
        advanceUntilIdle()
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)

        viewModel.delete()
        advanceUntilIdle()
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)

        repo.failure = RuntimeException("boom")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(UiError(R.string.email_detail_error_save, UiErrorAction.RETRY), viewModel.uiState.value.error)
    }

    @Test
    fun `dismissError clears error and prevents replaying prior failed mutation`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline")
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error)
        assertEquals(1, repo.updateCalls)

        viewModel.dismissError()
        assertNull(viewModel.uiState.value.error)

        repo.failure = null
        viewModel.retryError()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
    }

    @Test
    fun `retryError replays failed load`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "fresh")),
            failure = IOException("offline"),
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.email)
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)
        assertEquals(1, repo.getSingleCalls)

        repo.failure = null
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(2, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.error)
        assertEquals("fresh", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `retryError replays failed toggle state with the same target state`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline")
        viewModel.disable()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)

        repo.failure = null
        repo.beforeUpdate = { repo.emails = listOf(mask("m1", state = EmailState.DISABLED)) }
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(2, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
        assertNull(viewModel.uiState.value.error)
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.email?.state)
    }

    @Test
    fun `retryError replays failed saveChanges`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        repo.failure = IOException("offline")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)

        repo.failure = null
        repo.beforeUpdate = { repo.emails = listOf(mask("m1", description = "new")) }
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(2, repo.updateCalls)
        assertEquals("new", repo.lastUpdateParams?.description)
        assertNull(viewModel.uiState.value.error)
        assertEquals(false, viewModel.uiState.value.hasChanges)
        assertEquals("new", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `retryError replays failed delete`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo)
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        repo.failure = IOException("offline")
        viewModel.delete()
        advanceUntilIdle()
        assertEquals(1, repo.archiveCalls)
        assertEquals(UiError(R.string.error_network, UiErrorAction.RETRY), viewModel.uiState.value.error)
        assertTrue(events.isEmpty())

        repo.failure = null
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(2, repo.archiveCalls)
        assertNull(viewModel.uiState.value.error)
        assertEquals(1, events.filterIsInstance<MaskedEmailDetailEvent.Deleted>().size)
    }

    @Test
    fun `retryError after reverting draft clears stale save error without network call`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        repo.failure = IOException("offline")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertNotNull(viewModel.uiState.value.error)

        // User reverts draft so pendingChanges is null.
        viewModel.onDescriptionChange("old")
        assertNull(viewModel.uiState.value.pendingChanges)

        repo.failure = null
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `retryError after discarding edits clears stale save error without network call`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        repo.failure = IOException("offline")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertNotNull(viewModel.uiState.value.error)

        viewModel.discardEdits()
        repo.failure = null
        viewModel.retryError()
        advanceUntilIdle()

        assertEquals(1, repo.updateCalls)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `retryError is blocked while an update or delete is already in flight`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        repo.failure = IOException("offline")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)

        repo.failure = null
        repo.beforeUpdate = { releaseUpdate.await() }
        viewModel.retryError()
        viewModel.retryError() // duplicate tap while in flight
        runCurrent()

        assertEquals(2, repo.updateCalls)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, repo.updateCalls)
    }

    @Test
    fun `switching masks via openEmail clears tracked failed operation`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", description = "first"),
                mask("m2", description = "second"),
            ),
        )
        val viewModel = vm(repo, "m1")
        advanceUntilIdle()

        repo.failure = IOException("offline")
        viewModel.delete()
        advanceUntilIdle()
        assertEquals(1, repo.archiveCalls)
        assertNotNull(viewModel.uiState.value.error)

        repo.failure = null
        viewModel.openEmail("m2")
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.error)

        // Retrying on the new mask must never replay m1's failed delete.
        viewModel.retryError()
        advanceUntilIdle()
        assertEquals(1, repo.archiveCalls)
    }

    // --- inline draft lifecycle is owned by the ViewModel ------------------

    @Test
    fun `discarding edits restores the server values and clears saved drafts`() = runTest {
        val handle = SavedStateHandle(mapOf("emailId" to "m1"))
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "note")))
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = detailVm(handle, repo, pinnedRepo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("typed")
        assertEquals(true, viewModel.uiState.value.hasChanges)

        viewModel.discardEdits()

        assertEquals("note", viewModel.uiState.value.editedDescription)
        assertEquals(false, viewModel.uiState.value.hasChanges)

        val restored = detailVm(handle, repo, pinnedRepo)
        advanceUntilIdle()
        assertEquals("note", restored.uiState.value.editedDescription)
        assertEquals(false, restored.uiState.value.hasChanges)
    }

    @Test
    fun `a landed save clears dirty state and saved drafts`() = runTest {
        val handle = SavedStateHandle(mapOf("emailId" to "m1"))
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        repo.beforeUpdate = { repo.emails = listOf(mask("m1", description = "new")) }
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = detailVm(handle, repo, pinnedRepo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.hasChanges)
        assertEquals("new", viewModel.uiState.value.email?.description)
        assertEquals("new", viewModel.uiState.value.editedDescription)
    }

    @Test
    fun `a failed save keeps the dirty draft`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onDescriptionChange("new")
        repo.failure = IOException("offline")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals("new", viewModel.uiState.value.editedDescription)
        assertEquals(true, viewModel.uiState.value.hasChanges)
    }

    @Test
    fun `saving a bare domain syncs normalized server origin and clears dirty state`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", forDomain = null)))
        repo.beforeUpdate = {
            repo.emails = listOf(mask("m1", forDomain = "https://figma.com"))
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onForDomainChange("figma.com")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals("https://figma.com", viewModel.uiState.value.editedForDomain)
        assertEquals(false, viewModel.uiState.value.hasChanges)
    }

    @Test
    fun `typing into domain while normalized save is in flight keeps new keystrokes`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", forDomain = null))).apply {
            beforeUpdate = {
                releaseUpdate.await()
                emails = listOf(mask("m1", forDomain = "https://figma.com"))
            }
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.onForDomainChange("figma.com")
        viewModel.saveChanges()
        runCurrent()

        viewModel.onForDomainChange("notion.so")
        releaseUpdate.complete(Unit)
        advanceUntilIdle()

        assertEquals("notion.so", viewModel.uiState.value.editedForDomain)
        assertEquals(true, viewModel.uiState.value.hasChanges)
    }

    @Test
    fun `equivalent bare domain is not dirty while clearing remains dirty`() {
        val equivalent = MaskedEmailDetailUiState(
            email = mask("m1", forDomain = "https://figma.com"),
            editedForDomain = "figma.com",
        )
        assertEquals(false, equivalent.hasChanges)
        assertNull(equivalent.pendingChanges)

        val cleared = equivalent.copy(editedForDomain = "   ")
        assertEquals(true, cleared.hasChanges)
        assertEquals("", cleared.pendingChanges?.forDomain)
    }

    @Test
    fun `starting save toggle or delete clears a prior inline error`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = IOException("offline")
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        repo.failure = null
        repo.beforeUpdate = { releaseUpdate.await() }
        viewModel.saveChanges()
        runCurrent()
        assertNull(viewModel.uiState.value.error)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()

        repo.failure = IOException("offline")
        repo.beforeUpdate = null
        viewModel.disable()
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        val releaseToggle = CompletableDeferred<Unit>()
        repo.beforeUpdate = { releaseToggle.await() }
        viewModel.disable()
        runCurrent()
        assertNull(viewModel.uiState.value.error)
        releaseToggle.complete(Unit)
        advanceUntilIdle()

        // Also verified for delete: failure sets error, next delete clears it immediately.
        repo.failure = IOException("offline")
        repo.beforeUpdate = null
        viewModel.delete()
        advanceUntilIdle()
        assertEquals(R.string.error_network, viewModel.uiState.value.error?.message)

        repo.failure = null
        viewModel.delete()
        // Delete succeeds synchronously in FakeMaskedEmailRepository before checking,
        // so verify error is cleared on the completed state too.
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `peeked mask populates frame zero before coroutines run and refreshes from network`() = runTest {
        val releaseNetwork = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    description = "fresh note",
                    forDomain = "fresh.example",
                    url = "https://fresh.example",
                ),
            ),
        ).apply {
            peeked = mask(
                id = "m1",
                description = "cached note",
                forDomain = "cached.example",
                url = "https://cached.example",
            )
            beforeGetSingle = { releaseNetwork.await() }
        }

        val viewModel = vm(repo)

        // Frame 0: populated synchronously in init before any coroutine resumes.
        val frame0 = viewModel.uiState.value
        assertEquals(false, frame0.isLoading)
        assertEquals("cached note", frame0.email?.description)
        assertEquals("cached note", frame0.editedDescription)
        assertEquals("cached.example", frame0.editedForDomain)
        assertEquals("https://cached.example", frame0.editedUrl)

        releaseNetwork.complete(Unit)
        advanceUntilIdle()

        val refreshed = viewModel.uiState.value
        assertEquals("fresh note", refreshed.email?.description)
        assertEquals("fresh note", refreshed.editedDescription)
        assertEquals("fresh.example", refreshed.editedForDomain)
        assertEquals("https://fresh.example", refreshed.editedUrl)
    }

    @Test
    fun `unsaved edit drafts including cleared fields survive recreation via SavedStateHandle`() = runTest {
        val handle = SavedStateHandle(mapOf("emailId" to "m1"))
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    description = "server note",
                    forDomain = "https://example.com",
                    url = "https://example.com/account",
                ),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository()
        val first = detailVm(handle, repo, pinnedRepo)
        advanceUntilIdle()
        first.onDescriptionChange("unsaved note")
        first.onForDomainChange("draft.example")
        first.onUrlChange("")

        val restored = detailVm(handle, repo, pinnedRepo)
        advanceUntilIdle()

        assertEquals("unsaved note", restored.uiState.value.editedDescription)
        assertEquals("draft.example", restored.uiState.value.editedForDomain)
        assertEquals("", restored.uiState.value.editedUrl)
        assertEquals(true, restored.uiState.value.hasChanges)
    }

    // --- state-machine audit regressions ------------------------------------

    @Test
    fun `a background load does not end an in-flight save`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()
        repo.beforeUpdate = { releaseUpdate.await() }
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        runCurrent()
        assertEquals(MaskedEmailDetailUpdate.SAVE_CHANGES, viewModel.uiState.value.updateOperation)

        viewModel.loadEmail() // e.g. the retry button or a refresh while the save is still running
        runCurrent()
        runCurrent()

        assertEquals(MaskedEmailDetailUpdate.SAVE_CHANGES, viewModel.uiState.value.updateOperation)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.updateOperation)
    }

    @Test
    fun `a stale response from an earlier visit to the same mask is dropped`() = runTest {
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "fresh"), mask("m2", description = "other")),
        )
        repo.beforeGetSingle = {
            if (repo.getSingleCalls == 1) {
                repo.singleResult = Result.success(mask("m1", description = "stale"))
                gate1.await()
            } else {
                repo.singleResult = null
                gate2.await()
            }
        }
        val viewModel = vm(repo, "m1")
        runCurrent() // first m1 request is parked at the network

        viewModel.openEmail("m2")
        viewModel.openEmail("m1")
        runCurrent()
        gate1.complete(Unit)
        runCurrent()

        assertNotEquals("stale", viewModel.uiState.value.email?.description)
        gate2.complete(Unit)
        advanceUntilIdle()
        assertEquals("fresh", viewModel.uiState.value.email?.description)
    }

    @Test
    fun `saveChanges enable and disable apply confirmed mask with zero follow-up getMaskedEmail calls`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, description = "old"))
        )
        val viewModel = vm(repo)
        advanceUntilIdle()
        assertEquals(1, repo.getSingleCalls)

        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        viewModel.onDescriptionChange("updated")
        viewModel.saveChanges()
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals("saveChanges must not issue a follow-up getMaskedEmail", 1, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals("updated", viewModel.uiState.value.email?.description)
        assertEquals(false, viewModel.uiState.value.hasChanges)
        assertEquals(1, events.count { it == MaskedEmailDetailEvent.Updated })

        viewModel.disable()
        advanceUntilIdle()
        assertEquals(2, repo.updateCalls)
        assertEquals("disable must not issue a follow-up getMaskedEmail", 1, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.email?.state)
        assertEquals(2, events.count { it == MaskedEmailDetailEvent.Updated })

        viewModel.enable()
        advanceUntilIdle()
        assertEquals(3, repo.updateCalls)
        assertEquals("enable must not issue a follow-up getMaskedEmail", 1, repo.getSingleCalls)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)
        assertEquals(3, events.count { it == MaskedEmailDetailEvent.Updated })
    }

    @Test
    fun `Updated is announced only after the batched update lands`() = runTest {
        val release = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo)
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }
        repo.beforeUpdate = { release.await() }

        viewModel.disable()
        runCurrent()
        runCurrent()

        assertEquals(1, repo.updateCalls)
        assertEquals(1, repo.getSingleCalls)
        assertTrue("no success claim while the batched update is pending", events.isEmpty())
        assertEquals(MaskedEmailDetailUpdate.TOGGLE_STATE, viewModel.uiState.value.updateOperation)

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<MaskedEmailDetailEvent>(MaskedEmailDetailEvent.Updated), events)
        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals(1, repo.getSingleCalls)
    }

    @Test
    fun `a failed fallback reload when batched get returned null shows the error and does not claim success`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }
        repo.updateResult = Result.success(null)
        repo.singleResult = Result.failure(IOException("offline"))

        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertTrue(events.isEmpty())
        assertNull(viewModel.uiState.value.updateOperation)
        assertNotNull(viewModel.uiState.value.error)
    }

    @Test
    fun `archive reports the state the mask had before the request`() = runTest {
        val inner = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DISABLED)))
        val repo = ArchiveHookRepository(inner)
        val viewModel = detailVm(
            SavedStateHandle(mapOf("emailId" to "m1")),
            repo,
            FakePinnedMasksRepository(),
        )
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }
        // A reload lands while the archive call is in flight and already sees the archived state.
        repo.onArchive = {
            inner.emails = listOf(mask("m1", state = EmailState.DELETED))
            viewModel.loadEmail()
            yield()
            yield()
        }

        viewModel.delete()
        advanceUntilIdle()

        val deleted = events.filterIsInstance<MaskedEmailDetailEvent.Deleted>().single()
        assertEquals(EmailState.DISABLED, deleted.previousState)
    }

    @Test
    fun `a blank email id shows an error instead of loading forever`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository(), emailId = "")
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.email)
        assertEquals(
            UiError(R.string.email_detail_error_load, UiErrorAction.NONE),
            viewModel.uiState.value.error,
        )
    }

    @Test
    fun `discarding edits is ignored while a save is in flight`() = runTest {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "old")))
        val viewModel = vm(repo)
        advanceUntilIdle()
        repo.beforeUpdate = { releaseUpdate.await() }
        viewModel.onDescriptionChange("new")
        viewModel.saveChanges()
        runCurrent()

        viewModel.discardEdits()

        assertEquals(true, viewModel.uiState.value.hasChanges)
        assertEquals("new", viewModel.uiState.value.editedDescription)
        releaseUpdate.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun `toggle failure falls back to update mask error`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo)
        advanceUntilIdle()

        repo.failure = RuntimeException("boom")
        viewModel.disable()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.updateOperation)
        assertEquals(
            UiError(R.string.error_update_mask, UiErrorAction.RETRY),
            viewModel.uiState.value.error,
        )
    }

    @Test
    fun `stale toggle responses after switching masks are dropped`() = runTest {
        val releaseFailure = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "first"),
                mask("m2", state = EmailState.ENABLED, description = "second"),
            ),
        )
        val viewModel = vm(repo, "m1")
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        // Stale toggle failure for m1 after switching to m2 must not surface an error on m2.
        repo.beforeUpdate = {
            releaseFailure.await()
            repo.failure = RuntimeException("boom")
        }
        viewModel.disable()
        runCurrent()
        viewModel.openEmail("m2")
        advanceUntilIdle()
        assertEquals("m2", viewModel.uiState.value.email?.id)
        val loadsAfterSwitchToM2 = repo.getSingleCalls

        releaseFailure.complete(Unit)
        advanceUntilIdle()

        assertEquals("m2", viewModel.uiState.value.email?.id)
        assertNull(viewModel.uiState.value.error)
        assertNull(viewModel.uiState.value.updateOperation)
        assertTrue(events.isEmpty())
        assertEquals(loadsAfterSwitchToM2, repo.getSingleCalls)

        // Stale toggle success for m2 after switching back to m1 must not reload m2 or emit Updated.
        val releaseSuccess = CompletableDeferred<Unit>()
        repo.failure = null
        repo.beforeUpdate = { releaseSuccess.await() }
        viewModel.disable()
        runCurrent()
        viewModel.openEmail("m1")
        advanceUntilIdle()
        assertEquals("m1", viewModel.uiState.value.email?.id)
        val loadsAfterSwitchToM1 = repo.getSingleCalls

        releaseSuccess.complete(Unit)
        advanceUntilIdle()

        assertEquals("m1", viewModel.uiState.value.email?.id)
        assertNull(viewModel.uiState.value.error)
        assertNull(viewModel.uiState.value.updateOperation)
        assertTrue(events.isEmpty())
        assertEquals(loadsAfterSwitchToM1, repo.getSingleCalls)
    }

    // --- local pinned masks ------------------------------------------------

    @Test
    fun `togglePin toggles isPinned and updates PinnedMasksRepository`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.isPinned)

        viewModel.togglePin()
        advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.isPinned)
        assertEquals(setOf("m1"), pinnedRepo.pinnedIds.value)

        viewModel.togglePin()
        advanceUntilIdle()
        assertEquals(false, viewModel.uiState.value.isPinned)
        assertTrue(pinnedRepo.pinnedIds.value.isEmpty())
    }

    @Test
    fun `switching between two pinned masks via openEmail preserves isPinned`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
                mask("m3", state = EmailState.ENABLED),
            ),
        )
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1", "m2"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.isPinned)

        viewModel.openEmail("m2")
        advanceUntilIdle()
        assertEquals("m2", viewModel.uiState.value.email?.id)
        assertEquals(true, viewModel.uiState.value.isPinned)

        viewModel.openEmail("m3")
        advanceUntilIdle()
        assertEquals("m3", viewModel.uiState.value.email?.id)
        assertEquals(false, viewModel.uiState.value.isPinned)
    }

    @Test
    fun `togglePin is ignored for deleted masks`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        viewModel.togglePin()
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.isPinned)
        assertTrue(pinnedRepo.pinnedIds.value.isEmpty())
    }

    // --- rotate mask -------------------------------------------------------

    @Test
    fun `rotate with pause old now clones metadata, pauses old mask, transfers pin, and never destroys`() = runTest {
        val source = mask(
            id = "m1",
            state = EmailState.ENABLED,
            forDomain = "https://shop.example",
            description = "Shopping",
            url = "https://shop.example/account",
            emailPrefix = "shop_user",
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(source))
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        assertTrue(viewModel.uiState.value.rotation.isOpen)
        assertEquals(RotateOldMaskMode.PAUSE_NOW, viewModel.uiState.value.rotation.mode)

        viewModel.confirmRotate()
        advanceUntilIdle()
        job.cancel()

        assertEquals(1, repo.createCalls)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
        assertEquals("https://shop.example", repo.lastCreateParams?.forDomain)
        assertEquals("Shopping", repo.lastCreateParams?.description)
        assertEquals("https://shop.example/account", repo.lastCreateParams?.url)
        assertEquals("shop_user", repo.lastCreateParams?.emailPrefix)

        assertEquals(1, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
        assertEquals(0, repo.destroyCalls)
        assertEquals(0, repo.archiveCalls)

        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)
        assertEquals(false, viewModel.uiState.value.rotation.isOpen)
        assertEquals(false, viewModel.uiState.value.isRotating)

        val rotated = events.single() as MaskedEmailDetailEvent.Rotated
        assertEquals("created", rotated.newEmailId)
        assertEquals("created@fastmail.com", rotated.newEmailAddress)
        assertEquals("m1", rotated.oldEmailId)
        assertEquals(EmailState.ENABLED, rotated.oldPreviousState)
        assertTrue(rotated.oldMaskPaused)
        assertEquals(false, rotated.oldMaskPauseFailed)
    }

    @Test
    fun `rotate with keep old active creates replacement, transfers pin, and leaves old mask untouched`() = runTest {
        val source = mask(
            id = "m1",
            state = EmailState.ENABLED,
            forDomain = "https://bank.example",
            description = "Banking",
            url = "https://bank.example/settings",
            emailPrefix = "bank",
        )
        val repo = FakeMaskedEmailRepository(emails = listOf(source))
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        viewModel.selectRotateMode(RotateOldMaskMode.KEEP_ACTIVE)
        viewModel.confirmRotate()
        advanceUntilIdle()
        job.cancel()

        assertEquals(1, repo.createCalls)
        assertEquals(0, repo.updateCalls)
        assertEquals(0, repo.destroyCalls)
        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)

        val rotated = events.single() as MaskedEmailDetailEvent.Rotated
        assertEquals("created", rotated.newEmailId)
        assertEquals("m1", rotated.oldEmailId)
        assertEquals(false, rotated.oldMaskPaused)
        assertEquals(false, rotated.oldMaskPauseFailed)
    }

    @Test
    fun `rotate unpinned mask does not pin replacement`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val pinnedRepo = FakePinnedMasksRepository()
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertTrue(pinnedRepo.pinnedIds.value.isEmpty())
    }

    @Test
    fun `undoRotatePause restores old mask to ENABLED or PENDING`() = runTest {
        for (previousState in listOf(EmailState.ENABLED, EmailState.PENDING)) {
            val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DISABLED)))
            val viewModel = vm(repo, "m1")
            advanceUntilIdle()

            val events = mutableListOf<MaskedEmailDetailEvent>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

            viewModel.undoRotatePause("m1", previousState)
            advanceUntilIdle()
            job.cancel()

            assertEquals(1, repo.updateCalls)
            assertEquals("m1", repo.lastUpdateId)
            assertEquals(previousState, repo.lastUpdateParams?.state)
            assertEquals(listOf(MaskedEmailDetailEvent.OldMaskRestored), events)
        }
    }

    @Test
    fun `definitive create rejection leaves old mask untouched and keeps retryable error in rotate sheet`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            createFailure = RateLimitedException("rateLimit")
        }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(0, repo.updateCalls)
        assertEquals(setOf("m1"), pinnedRepo.pinnedIds.value)
        assertTrue(viewModel.uiState.value.rotation.isOpen)
        assertEquals(false, viewModel.uiState.value.isRotating)
        assertEquals(false, viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.error_rate_limit, UiErrorAction.RETRY),
            viewModel.uiState.value.rotation.error,
        )

        // Retrying after recovery succeeds.
        repo.createFailure = null
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(2, repo.createCalls)
        assertEquals(1, repo.updateCalls)
        assertEquals(false, viewModel.uiState.value.rotation.isOpen)
        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)
    }

    @Test
    fun `jmap notCreated rejection is retryable and auth rejection asks to reauthenticate`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            createFailure = JmapException("Failed to create: overQuota", "overQuota")
        }
        val viewModel = vm(repo, "m1")
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.email_detail_rotate_error_create, UiErrorAction.RETRY),
            viewModel.uiState.value.rotation.error,
        )

        repo.createFailure = AuthRejectedException()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(2, repo.createCalls)
        assertEquals(false, viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.error_auth, UiErrorAction.REAUTHENTICATE),
            viewModel.uiState.value.rotation.error,
        )

        val validationError = CreateMaskedEmailParams(forDomain = "ftp://example.com").normalized().exceptionOrNull()!!
        assertTrue(validationError is InvalidRequestException)
        repo.createFailure = validationError
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(3, repo.createCalls)
        assertEquals(false, viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.email_detail_rotate_error_create, UiErrorAction.RETRY),
            viewModel.uiState.value.rotation.error,
        )
    }

    @Test
    fun `ambiguous create failure after server commit surfaces unknown outcome and prevents duplicate create on retry`() = runTest {
        val inner = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    state = EmailState.ENABLED,
                    forDomain = "https://shop.example",
                    description = "Shopping",
                ),
            ),
        )
        val repo = CommitThenFailCreateRepository(inner) { IOException("timeout after commit") }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = MaskedEmailDetailViewModel(
            SavedStateHandle(mapOf("emailId" to "m1")),
            repo,
            pinnedRepo,
            com.fastmask.testutil.FakeWatchedMasksRepository(),
            com.fastmask.testutil.FakeWatchSettings(),
            com.fastmask.testutil.FakeConfirmDisableSetting(),
            com.fastmask.testutil.FakeSessionRepository(),
            com.fastmask.testutil.FakeNotificationPromptSetting(),
            com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, inner.createCalls)
        assertEquals("server committed replacement before transport failure", 2, inner.emails.size)
        assertEquals(0, inner.updateCalls)
        assertEquals(setOf("m1"), pinnedRepo.pinnedIds.value)
        assertTrue(viewModel.uiState.value.rotation.isOpen)
        assertEquals(false, viewModel.uiState.value.isRotating)
        assertTrue(viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.email_detail_rotate_error_unknown_outcome, UiErrorAction.NONE),
            viewModel.uiState.value.rotation.error,
        )

        // Attempting to dismiss error, change mode, or retry must never issue another create.
        viewModel.dismissRotateError()
        viewModel.selectRotateMode(RotateOldMaskMode.KEEP_ACTIVE)
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, inner.createCalls)
        assertEquals(2, inner.emails.size)
        assertEquals(0, inner.updateCalls)
        assertEquals(RotateOldMaskMode.PAUSE_NOW, viewModel.uiState.value.rotation.mode)
        assertEquals(
            UiError(R.string.email_detail_rotate_error_unknown_outcome, UiErrorAction.NONE),
            viewModel.uiState.value.rotation.error,
        )
    }

    @Test
    fun `server error and malformed response on create surface unknown outcome and block retry`() = runTest {
        val decodingFailure = runCatching {
            json.decodeFromJsonElement<MaskedEmailDto>(buildJsonObject { put("id", "m9") })
        }.exceptionOrNull()!!
        assertTrue("expected SerializationException, got $decodingFailure", decodingFailure is SerializationException)

        for (ambiguousError in listOf(
            ServerErrorException(),
            IllegalStateException("Created email not found in response"),
            decodingFailure,
            IllegalArgumentException("unexpected parser error"),
        )) {
            val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
                createFailure = ambiguousError
            }
            val viewModel = vm(repo, "m1")
            advanceUntilIdle()

            viewModel.openRotateSheet()
            viewModel.confirmRotate()
            advanceUntilIdle()

            assertEquals(1, repo.createCalls)
            assertTrue(viewModel.uiState.value.rotation.creationOutcomeUnknown)
            assertEquals(
                UiError(R.string.email_detail_rotate_error_unknown_outcome, UiErrorAction.NONE),
                viewModel.uiState.value.rotation.error,
            )

            repo.createFailure = null
            viewModel.confirmRotate()
            advanceUntilIdle()

            assertEquals(1, repo.createCalls)
        }
    }

    @Test
    fun `committed create followed by malformed created dto SerializationException blocks duplicate retry`() = runTest {
        val decodingFailure = runCatching {
            json.decodeFromJsonElement<MaskedEmailDto>(buildJsonObject { put("id", "m9") })
        }.exceptionOrNull()!!
        assertTrue(decodingFailure is SerializationException)

        val inner = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val repo = CommitThenFailCreateRepository(inner) { decodingFailure }
        val viewModel = MaskedEmailDetailViewModel(
            SavedStateHandle(mapOf("emailId" to "m1")),
            repo,
            FakePinnedMasksRepository(),
            com.fastmask.testutil.FakeWatchedMasksRepository(),
            com.fastmask.testutil.FakeWatchSettings(),
            com.fastmask.testutil.FakeConfirmDisableSetting(),
            com.fastmask.testutil.FakeSessionRepository(),
            com.fastmask.testutil.FakeNotificationPromptSetting(),
            com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, inner.createCalls)
        assertEquals(2, inner.emails.size)
        assertTrue(viewModel.uiState.value.rotation.creationOutcomeUnknown)
        assertEquals(
            UiError(R.string.email_detail_rotate_error_unknown_outcome, UiErrorAction.NONE),
            viewModel.uiState.value.rotation.error,
        )

        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, inner.createCalls)
        assertEquals(2, inner.emails.size)
    }

    @Test
    fun `partial failure opens new mask and retryPauseOldMask pauses without creating duplicates`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            updateFailure = IOException("pause timeout")
        }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(1, repo.updateCalls)
        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)
        val rotated = events.single() as MaskedEmailDetailEvent.Rotated
        assertEquals("created", rotated.newEmailId)
        assertEquals(false, rotated.oldMaskPaused)
        assertTrue(rotated.oldMaskPauseFailed)

        // Retry pausing old mask: must NOT create another mask.
        repo.updateFailure = null
        viewModel.retryPauseOldMask(rotated.oldEmailId, rotated.oldPreviousState)
        advanceUntilIdle()
        job.cancel()

        assertEquals(1, repo.createCalls)
        assertEquals(2, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
        assertEquals(
            MaskedEmailDetailEvent.OldMaskPaused("m1", EmailState.ENABLED),
            events.last(),
        )
    }

    @Test
    fun `rotate guards against double submit, deleted masks, and unsaved edits`() = runTest {
        // Deleted mask cannot open rotate sheet.
        val deletedRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val deletedVm = vm(deletedRepo, "m1")
        advanceUntilIdle()
        deletedVm.openRotateSheet()
        assertEquals(false, deletedVm.uiState.value.rotation.isOpen)

        // Dirty edits block opening rotate sheet and confirming rotation.
        val dirtyRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "orig")))
        val dirtyVm = vm(dirtyRepo, "m1")
        advanceUntilIdle()
        dirtyVm.onDescriptionChange("unsaved")
        dirtyVm.openRotateSheet()
        assertEquals(false, dirtyVm.uiState.value.rotation.isOpen)
        dirtyVm.confirmRotate()
        advanceUntilIdle()
        assertEquals(0, dirtyRepo.createCalls)

        // Double submit while create is in flight fires only one create.
        val releaseCreate = CompletableDeferred<Unit>()
        val flightRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1"))).apply {
            beforeCreate = { releaseCreate.await() }
        }
        val flightVm = vm(flightRepo, "m1")
        advanceUntilIdle()
        flightVm.openRotateSheet()
        flightVm.confirmRotate()
        runCurrent()
        assertTrue(flightVm.uiState.value.isRotating)
        flightVm.confirmRotate()
        flightVm.dismissRotateSheet()
        assertTrue(flightVm.uiState.value.rotation.isOpen)
        releaseCreate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, flightRepo.createCalls)
    }

    @Test
    fun `delete captures owner and generation scoped WatchUndoSnapshot for watched mask and null when unwatched`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.DISABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val generation = sessionRepo.accountGeneration
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 4_200L),
            currentOwner = "owner-a",
            currentGeneration = generation,
        )
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            sessionRepo = sessionRepo,
            watchedRepo = watchedRepo,
        )
        advanceUntilIdle()
        val events = mutableListOf<MaskedEmailDetailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        viewModel.delete()
        advanceUntilIdle()

        val deletedWatched = events.filterIsInstance<MaskedEmailDetailEvent.Deleted>().single()
        assertEquals("m1", deletedWatched.id)
        assertEquals(EmailState.DISABLED, deletedWatched.previousState)
        assertEquals(
            com.fastmask.domain.repository.WatchUndoSnapshot(
                owner = "owner-a",
                generation = generation,
                watermarks = mapOf("m1" to 4_200L),
            ),
            deletedWatched.removedWatch,
        )
        assertTrue(watchedRepo.currentWatermarks().isEmpty())

        viewModel.openEmail("m2")
        advanceUntilIdle()
        viewModel.delete()
        advanceUntilIdle()

        val deletedUnwatched = events.filterIsInstance<MaskedEmailDetailEvent.Deleted>().last()
        assertEquals("m2", deletedUnwatched.id)
        assertNull(deletedUnwatched.removedWatch)
    }

    @Test
    fun `switching masks mid-rotation suppresses Rotated event while preserving pin transfer and old-mask pause`() = runTest {
        val releaseCreate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED, description = "First"),
                mask("m2", state = EmailState.ENABLED, description = "Second"),
            ),
        ).apply {
            beforeCreate = { releaseCreate.await() }
        }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        runCurrent()
        assertTrue(viewModel.uiState.value.isRotating)

        // User switches to another mask while rotation is still in flight.
        viewModel.openEmail("m2")
        runCurrent()
        assertEquals("m2", viewModel.uiState.value.email?.id)

        // Rotation finishes on the server.
        releaseCreate.complete(Unit)
        advanceUntilIdle()
        job.cancel()

        // Server-side side effects complete cleanly: replacement created, pin transferred, old mask paused.
        assertEquals(1, repo.createCalls)
        assertEquals(1, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)

        // Stale Rotated event is suppressed so m2 stays active and clipboard is not hijacked.
        assertTrue(events.filterIsInstance<MaskedEmailDetailEvent.Rotated>().isEmpty())
        assertEquals("m2", viewModel.uiState.value.email?.id)
    }

    @Test
    fun `switching away and back mid-rotation suppresses stale Rotated event`() = runTest {
        val releaseCreate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        ).apply {
            beforeCreate = { releaseCreate.await() }
        }
        val viewModel = vm(repo, "m1")
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        runCurrent()

        viewModel.openEmail("m2")
        viewModel.openEmail("m1")
        runCurrent()

        releaseCreate.complete(Unit)
        advanceUntilIdle()
        job.cancel()

        assertEquals(1, repo.createCalls)
        assertTrue(events.filterIsInstance<MaskedEmailDetailEvent.Rotated>().isEmpty())
    }

    @Test
    fun `completing parked rotation while mask stays active still emits Rotated event`() = runTest {
        val releaseCreate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED)),
        ).apply {
            beforeCreate = { releaseCreate.await() }
        }
        val pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1"))
        val viewModel = vm(repo, "m1", pinnedRepo = pinnedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect(events::add) }

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        runCurrent()
        assertTrue(viewModel.uiState.value.isRotating)

        releaseCreate.complete(Unit)
        advanceUntilIdle()
        job.cancel()

        assertEquals(false, viewModel.uiState.value.isRotating)
        assertEquals(false, viewModel.uiState.value.rotation.isOpen)
        assertEquals(setOf("created"), pinnedRepo.pinnedIds.value)
        val rotated = events.single() as MaskedEmailDetailEvent.Rotated
        assertEquals("created", rotated.newEmailId)
        assertEquals("m1", rotated.oldEmailId)
        assertTrue(rotated.oldMaskPaused)
    }

    @Test
    fun `rotate transfers watch state to replacement mask and unwatches old mask`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1000L),
            currentGeneration = sessionRepo.accountGeneration,
        )
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            watchedRepo = watchedRepo,
            sessionRepo = sessionRepo,
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isWatched)

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(setOf("created"), watchedRepo.currentWatermarks().keys)

        viewModel.undoRotatePause("m1", EmailState.ENABLED, restoreWatch = true)
        advanceUntilIdle()

        assertEquals(setOf("created", "m1"), watchedRepo.currentWatermarks().keys)
    }

    @Test
    fun `rotate keeps the old mask watched when pausing it fails`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            updateFailure = IOException("pause timeout")
        }
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1000L),
            currentGeneration = sessionRepo.accountGeneration,
        )
        val viewModel = vm(repo = repo, emailId = "m1", watchedRepo = watchedRepo, sessionRepo = sessionRepo)
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertEquals(setOf("m1", "created"), watchedRepo.currentWatermarks().keys)
    }

    @Test
    fun `openEmail keeps pin and watch when Main dispatches immediately`() = runTest {
        kotlinx.coroutines.Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1"), mask("m2")))
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            pinnedRepo = FakePinnedMasksRepository(initial = setOf("m2")),
            watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m2" to 1000L)),
        )
        advanceUntilIdle()

        viewModel.openEmail("m2")
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isPinned)
        assertTrue(viewModel.uiState.value.isWatched)
    }

    @Test
    fun `reopening the same mask after a failed load keeps pin and watch`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1")), failure = IOException("offline"))
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            pinnedRepo = FakePinnedMasksRepository(initial = setOf("m1")),
            watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to 1000L)),
        )
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.email)

        repo.failure = null
        viewModel.openEmail("m1")
        advanceUntilIdle()

        assertEquals("m1", viewModel.uiState.value.email?.id)
        assertTrue(viewModel.uiState.value.isPinned)
        assertTrue(viewModel.uiState.value.isWatched)
    }

    @Test
    fun `rotate respects account generation when transferring watch state`() = runTest {
        val releaseCreate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            beforeCreate = { releaseCreate.await() }
        }
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(
            initial = mapOf("m1" to 1000L),
            currentOwner = "owner-a",
            currentGeneration = sessionRepo.accountGeneration,
        )
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            watchedRepo = watchedRepo,
            sessionRepo = sessionRepo,
        )
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isWatched)

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        runCurrent()

        // Account switches while creation is in flight.
        sessionRepo.signIn("token-b")
        watchedRepo.switchAccount(
            newOwner = "owner-b",
            newGeneration = sessionRepo.accountGeneration,
            initialWatermarks = mapOf("mask-b" to 2000L),
        )
        releaseCreate.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            "Stale rotation must not mutate the new account's watch list",
            mapOf("mask-b" to 2000L),
            watchedRepo.currentWatermarks(),
        )
    }

    @Test
    fun `rotate on unwatched mask does not watch replacement`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
        val viewModel = vm(repo = repo, emailId = "m1", watchedRepo = watchedRepo)
        advanceUntilIdle()

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        advanceUntilIdle()

        assertTrue(watchedRepo.currentWatermarks().isEmpty())
    }

    @Test
    fun `confirmRotate and selectRotateMode are ignored when rotation sheet is closed`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = vm(repo = repo, emailId = "m1")
        advanceUntilIdle()

        // Before opening the rotation sheet.
        viewModel.selectRotateMode(RotateOldMaskMode.KEEP_ACTIVE)
        viewModel.confirmRotate()
        advanceUntilIdle()
        assertEquals(0, repo.createCalls)
        assertEquals(0, repo.updateCalls)
        assertEquals(RotateOldMaskMode.PAUSE_NOW, viewModel.uiState.value.rotation.mode)

        // After opening and dismissing the rotation sheet.
        viewModel.openRotateSheet()
        viewModel.dismissRotateSheet()
        viewModel.selectRotateMode(RotateOldMaskMode.KEEP_ACTIVE)
        viewModel.confirmRotate()
        advanceUntilIdle()
        assertEquals(0, repo.createCalls)
        assertEquals(0, repo.updateCalls)
        assertEquals(false, viewModel.uiState.value.rotation.isOpen)
    }

    @Test
    fun `demo mode exposes isDemo and ignores toggleWatch`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.DEMO,
        )
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            watchedRepo = watchedRepo,
            sessionRepo = sessionRepo,
        )
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.isDemo)
        viewModel.toggleWatch()
        advanceUntilIdle()

        assertEquals(0, watchedRepo.toggleCalls)
        assertEquals(false, viewModel.uiState.value.isWatched)
    }

    @Test
    fun `refreshNotificationStatus and onFixWatchNotificationsClick handle muted channel and blocked notifications`() = runTest {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val promptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(shown = false)
        val statusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(
            status = com.fastmask.domain.repository.NotificationStatus(
                canPost = true,
                notificationsEnabled = true,
                postPermissionGranted = true,
                requiresRuntimePermission = true,
                watchChannelEnabled = false,
            ),
        )
        val viewModel = vm(
            repo = repo,
            emailId = "m1",
            notificationPromptSetting = promptSetting,
            notificationStatusProvider = statusProvider,
        )
        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch { viewModel.events.collect { events += it } }
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.canPostWatchAlerts)
        assertTrue(viewModel.uiState.value.watchChannelMuted)

        viewModel.onFixWatchNotificationsClick()
        advanceUntilIdle()
        assertEquals(listOf(MaskedEmailDetailEvent.OpenWatchChannelSettings), events)

        // Switching to blocked app notifications with unasked runtime permission requests permission.
        statusProvider.status = com.fastmask.domain.repository.NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
            watchChannelEnabled = true,
        )
        viewModel.refreshNotificationStatus()
        assertEquals(false, viewModel.uiState.value.canPostWatchAlerts)
        assertEquals(false, viewModel.uiState.value.watchChannelMuted)

        viewModel.onFixWatchNotificationsClick()
        advanceUntilIdle()
        assertEquals(
            listOf(
                MaskedEmailDetailEvent.OpenWatchChannelSettings,
                MaskedEmailDetailEvent.RequestNotificationPermission,
            ),
            events,
        )

        // Enabling notifications clears paused status on refresh.
        statusProvider.status = com.fastmask.domain.repository.NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            watchChannelEnabled = true,
        )
        viewModel.refreshNotificationStatus()
        assertTrue(viewModel.uiState.value.canPostWatchAlerts)
        assertEquals(false, viewModel.uiState.value.watchChannelMuted)
        job.cancel()
    }

    @Test
    fun `destroyPermanently succeeds clears watched state and emits PermanentlyDeleted`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.PENDING, lastMessageAt = null)),
        ).apply {
            beforeDestroy = { gate.await() }
        }
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to 10L))
        val viewModel = vm(repo, watchedRepo = watchedRepo)
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        viewModel.destroyPermanently()
        runCurrent()
        assertTrue(viewModel.uiState.value.isDestroying)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.destroyCalls)
        assertEquals("m1", repo.lastDestroyId)
        assertEquals(false, viewModel.uiState.value.isDestroying)
        assertTrue(watchedRepo.currentWatermarks().isEmpty())
        assertTrue(events.single() is MaskedEmailDetailEvent.PermanentlyDeleted)
        job.cancel()
    }

    @Test
    fun `destroyPermanently is ignored when mask has received mail or is offline`() = runTest {
        val withMailRepo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, lastMessageAt = Instant.parse("2026-06-01T00:00:00Z"))),
        )
        val withMailVm = vm(withMailRepo)
        advanceUntilIdle()
        withMailVm.destroyPermanently()
        advanceUntilIdle()
        assertEquals(0, withMailRepo.destroyCalls)

        val offlineRepo = FakeMaskedEmailRepository(
            failure = IOException("offline"),
            cached = CachedMasks(
                masks = listOf(mask("m1", state = EmailState.PENDING, lastMessageAt = null)),
                cachedAt = Instant.parse("2026-06-01T00:00:00Z"),
            ),
        )
        val offlineVm = vm(offlineRepo)
        advanceUntilIdle()
        assertTrue(offlineVm.uiState.value.isOffline)
        offlineVm.destroyPermanently()
        advanceUntilIdle()
        assertEquals(0, offlineRepo.destroyCalls)
    }

    @Test
    fun `destroyPermanently maps server JmapException rejection to inline archive error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, lastMessageAt = null)),
        ).apply {
            destroyFailure = JmapException("forbidden", "Mask has received mail")
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.destroyPermanently()
        advanceUntilIdle()

        assertEquals(
            UiError(
                message = R.string.email_detail_error_destroy_has_mail,
                action = UiErrorAction.ARCHIVE,
            ),
            viewModel.uiState.value.error,
        )
    }

    @Test
    fun `destroyPermanently network error can be retried via retryError`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.PENDING, lastMessageAt = null)),
        ).apply {
            destroyFailure = IOException("timeout")
        }
        val viewModel = vm(repo)
        advanceUntilIdle()

        viewModel.destroyPermanently()
        advanceUntilIdle()
        assertEquals(1, repo.destroyCalls)
        assertEquals(UiErrorAction.RETRY, viewModel.uiState.value.error?.action)

        repo.destroyFailure = null
        viewModel.retryError()
        advanceUntilIdle()
        assertEquals(2, repo.destroyCalls)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `delayed Account A confirmRotate completing after switch to Account B with colliding mask ID does not pin, disable, or emit Rotated`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val pinnedRepo = com.fastmask.testutil.FakePinnedMasksRepository(initial = setOf("m1"))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to 0L))
        val baseRepo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", email = "shared@fastmail.com", state = EmailState.ENABLED)),
        )
        val gatedRepo = object : MaskedEmailRepository by baseRepo {
            override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> {
                gate.await()
                return Result.success(mask("alice-new", email = "alice.new@fastmail.com", state = EmailState.ENABLED))
            }

            override suspend fun updateMaskedEmail(
                id: String,
                params: com.fastmask.domain.model.UpdateMaskedEmailParams,
                expectedGeneration: Long?,
            ): Result<MaskedEmail?> {
                if (expectedGeneration != null && expectedGeneration != sessionRepo.accountGeneration) {
                    return Result.failure(com.fastmask.domain.error.StaleAccountException())
                }
                return baseRepo.updateMaskedEmail(id, params)
            }
        }
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = gatedRepo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
            sessionRepository = sessionRepo,
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        advanceUntilIdle()

        val events = mutableListOf<MaskedEmailDetailEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.openRotateSheet()
        viewModel.confirmRotate()
        runCurrent()
        assertTrue(viewModel.uiState.value.rotation.isRotating)

        // Switch from Account A to Account B (which also has mask "m1") while A's create is in flight.
        sessionRepo.signOut()
        sessionRepo.signIn("token-b")
        // Account B has "m1" pinned.
        pinnedRepo.setPinned("m1", true)

        // Complete Account A's create response after switching to B.
        gate.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        // No Rotated event with Account A's address, no B pin contamination, no B disable call.
        assertTrue(events.isEmpty())
        assertEquals(0, baseRepo.updateCalls)
        assertTrue("m1" in pinnedRepo.pinnedIds.value)
        org.junit.Assert.assertFalse("alice-new" in pinnedRepo.pinnedIds.value)
        org.junit.Assert.assertFalse(viewModel.uiState.value.rotation.isRotating)
        assertNull(viewModel.uiState.value.rotation.error)
    }

    @Test
    fun `confirmBeforeDisable reflects setting updates and is preserved when switching masks`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val confirmSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = false)
        val viewModel = vm(repo, emailId = "m1", confirmDisableSetting = confirmSetting)
        advanceUntilIdle()

        assertEquals(false, viewModel.uiState.value.confirmBeforeDisable)

        confirmSetting.setConfirmBeforeDisable(true)
        advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.confirmBeforeDisable)

        viewModel.openEmail("m2")
        assertEquals(true, viewModel.uiState.value.confirmBeforeDisable)
        advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.confirmBeforeDisable)
    }

    @Test
    fun `cached active mask with stalled confirmBeforeDisable flow asks safely before preference emits true`() = runTest {
        val activeMask = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(activeMask)).apply {
            peeked = activeMask
        }
        val stalledFlow = kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(replay = 0)
        val confirmSetting = object : com.fastmask.domain.repository.ConfirmDisableSetting {
            override val confirmBeforeDisable: kotlinx.coroutines.flow.Flow<Boolean> = stalledFlow
            override suspend fun setConfirmBeforeDisable(confirm: Boolean) = Unit
        }
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = repo,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            confirmDisableSetting = confirmSetting,
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(
                initial = com.fastmask.domain.model.Session.ACCOUNT,
            ),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        runCurrent()

        // Cached active mask is already visible while confirmBeforeDisable has not emitted yet.
        assertEquals("m1", viewModel.uiState.value.email?.id)
        assertNull(viewModel.uiState.value.confirmBeforeDisable)

        // Requesting disable while preference is unknown must open confirmation, not disable directly.
        viewModel.requestDisable()
        runCurrent()
        assertEquals(0, repo.updateCalls)
        val pending = viewModel.uiState.value.pendingDisableConfirmation
        assertNotNull(pending)
        assertEquals("m1", pending?.emailId)

        // Once DataStore emits true, mask is still not disabled until explicitly confirmed.
        stalledFlow.emit(true)
        advanceUntilIdle()
        assertEquals(true, viewModel.uiState.value.confirmBeforeDisable)
        assertEquals(0, repo.updateCalls)
        assertEquals(pending, viewModel.uiState.value.pendingDisableConfirmation)

        // Confirming the matching request disables the mask.
        viewModel.confirmDisable(pending!!)
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals("m1", repo.lastUpdateId)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }

    @Test
    fun `stale confirmDisable after retargeting A to B or A to B to A does not disable target mask`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val viewModel = vm(
            repo,
            emailId = "m1",
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
        )
        advanceUntilIdle()

        viewModel.requestDisable()
        val pendingA = viewModel.uiState.value.pendingDisableConfirmation
        assertNotNull(pendingA)
        assertEquals("m1", pendingA?.emailId)

        // Retarget to mask B: dialog clears and stale confirmation for A must not disable B.
        viewModel.openEmail("m2")
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)

        viewModel.confirmDisable(pendingA!!)
        advanceUntilIdle()
        assertEquals(0, repo.updateCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)

        // Retarget back to A (new generation): stale generation token from first A must still be rejected.
        viewModel.openEmail("m1")
        advanceUntilIdle()
        viewModel.confirmDisable(pendingA)
        advanceUntilIdle()
        assertEquals(0, repo.updateCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)
    }

    @Test
    fun `stale confirmDisable after switching accounts with colliding mask id does not disable new account mask`() = runTest {
        val sessionRepo = com.fastmask.testutil.FakeSessionRepository(
            initial = com.fastmask.domain.model.Session.ACCOUNT,
        )
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED)),
        )
        val viewModel = vm(
            repo,
            emailId = "m1",
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
            sessionRepo = sessionRepo,
        )
        advanceUntilIdle()

        viewModel.requestDisable()
        val pendingAccountA = viewModel.uiState.value.pendingDisableConfirmation
        assertNotNull(pendingAccountA)

        // Switch from Account A to Account B (conflated before collector runs), which also has mask id "m1".
        sessionRepo.signOut()
        sessionRepo.signIn("token-b")
        advanceUntilIdle()

        // Even when session StateFlow conflates ACCOUNT -> SIGNED_OUT -> ACCOUNT, confirmDisable must
        // reject the stale accountGeneration and clear the pending confirmation without updating.
        viewModel.confirmDisable(pendingAccountA!!)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)
        assertEquals(0, repo.updateCalls)

        // When signOut is observed by the session collector, pendingDisableConfirmation clears immediately.
        viewModel.requestDisable()
        assertNotNull(viewModel.uiState.value.pendingDisableConfirmation)
        sessionRepo.signOut()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)
    }

    @Test
    fun `stale same-mask confirmDisable and dismissDisableConfirmation after cancel and reopen do not mutate or clear new dialog`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED)),
        )
        val viewModel = vm(
            repo,
            emailId = "m1",
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
        )
        advanceUntilIdle()

        viewModel.requestDisable()
        val firstRequest = viewModel.uiState.value.pendingDisableConfirmation!!
        assertEquals("m1", firstRequest.emailId)

        // Cancel and reopen the confirmation dialog for the same mask.
        viewModel.dismissDisableConfirmation(firstRequest)
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)

        viewModel.requestDisable()
        val secondRequest = viewModel.uiState.value.pendingDisableConfirmation!!
        assertEquals("m1", secondRequest.emailId)
        assertNotEquals(firstRequest.requestId, secondRequest.requestId)
        assertNotEquals(firstRequest, secondRequest)

        // Stale positive callback from the cancelled first dialog must neither disable nor clear the new dialog.
        viewModel.confirmDisable(firstRequest)
        advanceUntilIdle()
        assertEquals(0, repo.updateCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)
        assertEquals(secondRequest, viewModel.uiState.value.pendingDisableConfirmation)

        // Stale dismiss callback from the first dialog must also not clear the new dialog.
        viewModel.dismissDisableConfirmation(firstRequest)
        assertEquals(secondRequest, viewModel.uiState.value.pendingDisableConfirmation)

        // Confirming the current dialog succeeds.
        viewModel.confirmDisable(secondRequest)
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.email?.state)
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)
    }

    @Test
    fun `stale A confirmDisable and dismissDisableConfirmation when B has pending dialog do not mutate B or clear B dialog`() = runTest {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val viewModel = vm(
            repo,
            emailId = "m1",
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
        )
        advanceUntilIdle()

        viewModel.requestDisable()
        val pendingA = viewModel.uiState.value.pendingDisableConfirmation!!
        assertEquals("m1", pendingA.emailId)

        // Switch to mask B and open a new disable confirmation dialog for B.
        viewModel.openEmail("m2")
        advanceUntilIdle()
        viewModel.requestDisable()
        val pendingB = viewModel.uiState.value.pendingDisableConfirmation!!
        assertEquals("m2", pendingB.emailId)
        assertNotEquals(pendingA.requestId, pendingB.requestId)

        // Stale A confirmation must neither disable B nor clear B's pending dialog.
        viewModel.confirmDisable(pendingA)
        advanceUntilIdle()
        assertEquals(0, repo.updateCalls)
        assertEquals("m2", viewModel.uiState.value.email?.id)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)
        assertEquals(pendingB, viewModel.uiState.value.pendingDisableConfirmation)

        // Stale A dismiss must not clear B's pending dialog either.
        viewModel.dismissDisableConfirmation(pendingA)
        assertEquals(pendingB, viewModel.uiState.value.pendingDisableConfirmation)

        // Confirming B's dialog disables B.
        viewModel.confirmDisable(pendingB)
        advanceUntilIdle()
        assertEquals(1, repo.updateCalls)
        assertEquals("m2", repo.lastUpdateId)
        assertEquals(EmailState.DISABLED, viewModel.uiState.value.email?.state)
        assertNull(viewModel.uiState.value.pendingDisableConfirmation)
    }
}

private class ArchiveHookRepository(
    private val inner: FakeMaskedEmailRepository,
    var onArchive: suspend () -> Unit = {},
) : MaskedEmailRepository by inner {
    override suspend fun archiveMaskedEmail(id: String): Result<MaskedEmail?> {
        onArchive()
        return inner.archiveMaskedEmail(id)
    }
}

private class CommitThenFailCreateRepository(
    private val inner: FakeMaskedEmailRepository,
    private val failureAfterCommit: () -> Throwable,
) : MaskedEmailRepository by inner {
    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> {
        inner.createMaskedEmail(params)
        return Result.failure(failureAfterCommit())
    }
}
