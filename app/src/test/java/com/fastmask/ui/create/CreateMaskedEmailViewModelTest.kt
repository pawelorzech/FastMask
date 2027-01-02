@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.create

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import androidx.lifecycle.SavedStateHandle
import com.fastmask.testutil.FakeDefaultPrefixSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.failureForStatus
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import java.io.IOException
import com.fastmask.ui.routes.NavRoutes
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.MaskedEmailRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import com.fastmask.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class CreateMaskedEmailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun vm(
        repo: FakeMaskedEmailRepository,
        forDomain: String? = null,
        sessionRepo: FakeSessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
        defaultPrefixSetting: com.fastmask.domain.repository.DefaultPrefixSetting = FakeDefaultPrefixSetting(),
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.dispatcher,
    ) =
        CreateMaskedEmailViewModel(
            SavedStateHandle(
                if (forDomain == null) emptyMap() else mapOf(NavRoutes.ARG_FOR_DOMAIN to forDomain),
            ),
            repo,
            sessionRepo,
            defaultPrefixSetting,
            defaultDispatcher,
        )

    // --- double-tap guard (regression: duplicate masks created) ------------

    @Test
    fun `rapid double tap creates exactly one mask`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)
        viewModel.onDescriptionChange("newsletter")

        viewModel.create()
        viewModel.create() // second tap in the same frame
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
    }

    // The success path used to clear isLoading before the screen was left, so the button was live
    // again for the frames in between and a late tap created a second real mask.
    @Test
    fun `a tap after a successful create is ignored while the screen is being left`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)
        val events = mutableListOf<CreateMaskedEmailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }

        viewModel.create()
        advanceUntilIdle()
        assertEquals(1, events.size)
        assertTrue(viewModel.uiState.value.isLoading)

        viewModel.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(1, events.size)
    }

    @Test
    fun `resetForm cancels a create still in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository()
        val viewModel = CreateMaskedEmailViewModel(
            SavedStateHandle(),
            GatedCreateRepository(repo, gate),
            FakeSessionRepository(initial = Session.ACCOUNT),
            FakeDefaultPrefixSetting(),
            mainDispatcherRule.dispatcher,
        )
        val events = mutableListOf<CreateMaskedEmailEvent>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.events.collect { events += it } }
        viewModel.onDescriptionChange("old form")
        viewModel.create()
        runCurrent()
        assertTrue(viewModel.uiState.value.isLoading)

        viewModel.resetForm()
        gate.complete(Unit)
        advanceUntilIdle()

        // The answer to the thrown-away form must not navigate the new one away or touch it.
        assertTrue(events.isEmpty())
        assertEquals(CreateMaskedEmailUiState(), viewModel.uiState.value)
    }

    // --- prefix sanitization -----------------------------------------------

    @Test
    fun `prefix is lowercased and stripped of illegal characters`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository())

        viewModel.onPrefixChange("My.Shop-Name!")

        assertEquals("myshopname", viewModel.uiState.value.emailPrefix)
        assertNull(viewModel.uiState.value.prefixErrorRes)
    }

    // The field keeps the first MAX_LENGTH characters. Validating the pre-truncation value put a
    // length error on a perfectly valid stored prefix and disabled Create until the next keystroke.
    @Test
    fun `over-long prefix is truncated and the stored value is valid`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)

        viewModel.onPrefixChange("a".repeat(65))

        assertEquals("a".repeat(64), viewModel.uiState.value.emailPrefix)
        assertNull(viewModel.uiState.value.prefixErrorRes)

        viewModel.create()
        advanceUntilIdle()
        assertEquals("a".repeat(64), repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `illegal characters are stripped before the length bound applies`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository())

        // 160 typed characters, 80 of them legal: bounded to 64, valid.
        viewModel.onPrefixChange("a-b!".repeat(40))

        assertEquals(64, viewModel.uiState.value.emailPrefix.length)
        assertNull(viewModel.uiState.value.prefixErrorRes)
    }

    // --- params construction -----------------------------------------------

    @Test
    fun `blank optional fields are omitted from create params`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)
        viewModel.onDescriptionChange("  ")
        viewModel.onDomainChange("")

        viewModel.create()
        advanceUntilIdle()

        assertNull(repo.lastCreateParams?.description)
        assertNull(repo.lastCreateParams?.forDomain)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `create params are trimmed like the detail editor's save`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)
        viewModel.onDescriptionChange("  newsletter \n")
        viewModel.onUrlChange(" https://example.com ")

        viewModel.create()
        advanceUntilIdle()

        assertEquals("newsletter", repo.lastCreateParams?.description)
        assertEquals("https://example.com", repo.lastCreateParams?.url)
    }

    @Test
    fun `chosen initial state is passed through`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo)
        viewModel.onStateChange(EmailState.DISABLED)

        viewModel.create()
        advanceUntilIdle()

        assertEquals(EmailState.DISABLED, repo.lastCreateParams?.state)
    }

    // --- failure presentation ----------------------------------------------

    @Test
    fun `refused token asks to sign in again`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository(failure = failureForStatus(401)))

        viewModel.create()
        advanceUntilIdle()

        assertEquals(
            UiError(R.string.error_auth, UiErrorAction.REAUTHENTICATE),
            viewModel.uiState.value.error,
        )
        assertFalse(viewModel.uiState.value.isLoading)
    }

    @Test
    fun `create failures offer a retry, a refused token offers sign-in`() = runTest {
        val repo = FakeMaskedEmailRepository(failure = IOException("offline"))
        val viewModel = vm(repo)

        viewModel.create()
        advanceUntilIdle()
        assertEquals(UiErrorAction.RETRY, viewModel.uiState.value.error?.action)

        repo.failure = RuntimeException("boom")
        viewModel.create()
        advanceUntilIdle()
        assertEquals(
            UiError(R.string.error_create_mask, UiErrorAction.RETRY),
            viewModel.uiState.value.error,
        )
    }

    // --- share prefill ------------------------------------------------------

    private val github = "https://www.github.com"

    @Test
    fun `share prefill lands in the form state`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository(), forDomain = github)

        val state = viewModel.uiState.value
        assertEquals("https://www.github.com", state.forDomain)
        assertEquals("", state.url)
        assertEquals("", state.description)
    }

    @Test
    fun `prefilled form still creates with the shared values`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo, forDomain = github)

        viewModel.create()
        advanceUntilIdle()

        assertEquals("https://www.github.com", repo.lastCreateParams?.forDomain)
        assertNull(repo.lastCreateParams?.url)
        assertNull(repo.lastCreateParams?.description)
        // A share never asks for a prefix, and it must not force a state.
        assertNull(repo.lastCreateParams?.emailPrefix)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `a share prefill alone does not make the form dirty`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository(), forDomain = github)
        assertFalse(viewModel.uiState.value.isDirty)

        viewModel.onDescriptionChange("mine")
        assertTrue(viewModel.uiState.value.isDirty)

        viewModel.onDescriptionChange("")
        viewModel.onDomainChange("https://other.example")
        assertTrue(viewModel.uiState.value.isDirty)
    }

    @Test
    fun `a blank forDomain argument leaves the form empty`() = runTest {
        // Shared text with no link at all: the route carries "" and the screen opens empty.
        for (arg in listOf("", "   ")) {
            val state = vm(FakeMaskedEmailRepository(), forDomain = arg).uiState.value

            assertEquals("", state.forDomain)
            assertEquals("", state.url)
            assertEquals("", state.description)
        }
    }

    // --- regression: the screen without a share behaves exactly as before ----

    @Test
    fun `without a prefill the form starts empty`() = runTest {
        val state = vm(FakeMaskedEmailRepository()).uiState.value

        assertEquals("", state.emailPrefix)
        assertEquals("", state.forDomain)
        assertEquals("", state.description)
        assertEquals("", state.url)
        assertEquals(EmailState.ENABLED, state.initialState)
    }

    // --- the discard guard reads the state, not the screen -----------------

    @Test
    fun `any edited field or non-default initial state makes the form dirty`() = runTest {
        val clean = CreateMaskedEmailUiState()
        assertFalse(clean.isDirty)
        assertEquals(true, clean.copy(emailPrefix = "a").isDirty)
        assertEquals(true, clean.copy(forDomain = "a.com").isDirty)
        assertEquals(true, clean.copy(description = "d").isDirty)
        assertEquals(true, clean.copy(url = "https://a.com").isDirty)
        assertTrue(clean.copy(initialState = EmailState.DISABLED).isDirty)
    }

    @Test
    fun `toggling initial state marks the form dirty until restored or reset`() = runTest {
        val viewModel = vm(FakeMaskedEmailRepository())
        assertFalse(viewModel.uiState.value.isDirty)

        viewModel.onStateChange(EmailState.DISABLED)
        assertTrue(viewModel.uiState.value.isDirty)

        viewModel.onStateChange(EmailState.ENABLED)
        assertFalse(viewModel.uiState.value.isDirty)

        viewModel.onStateChange(EmailState.DISABLED)
        viewModel.resetForm()
        assertFalse(viewModel.uiState.value.isDirty)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.initialState)
    }

    @Test
    fun `draft form fields survive recreation via SavedStateHandle`() = runTest {
        val handle = SavedStateHandle(mapOf(NavRoutes.ARG_FOR_DOMAIN to "https://initial.example"))
        val repo = FakeMaskedEmailRepository()
        val first = CreateMaskedEmailViewModel(
            handle,
            repo,
            FakeSessionRepository(initial = Session.ACCOUNT),
            FakeDefaultPrefixSetting(),
            mainDispatcherRule.dispatcher,
        )
        first.onPrefixChange("shop")
        first.onDomainChange("https://edited.example")
        first.onDescriptionChange("Orders")
        first.onUrlChange("https://edited.example/login")
        first.onStateChange(EmailState.DISABLED)

        val restored = CreateMaskedEmailViewModel(
            handle,
            repo,
            FakeSessionRepository(initial = Session.ACCOUNT),
            FakeDefaultPrefixSetting(),
            mainDispatcherRule.dispatcher,
        )
        val state = restored.uiState.value

        assertEquals("shop", state.emailPrefix)
        assertEquals("https://edited.example", state.forDomain)
        assertEquals("Orders", state.description)
        assertEquals("https://edited.example/login", state.url)
        assertEquals(EmailState.DISABLED, state.initialState)
    }

    // --- live duplicate-domain matching (local cache only) -----------------

    @Test
    fun `prefilled domain surfaces cached duplicate masks without calling network APIs`() = runTest {
        val disabledMask = com.fastmask.testutil.mask(
            id = "m-disabled",
            state = EmailState.DISABLED,
            forDomain = "https://www.github.com",
        )
        val enabledMask = com.fastmask.testutil.mask(
            id = "m-enabled",
            state = EmailState.ENABLED,
            forDomain = "http://github.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(disabledMask, enabledMask),
                cachedAt = java.time.Instant.now(),
            ),
        )

        val viewModel = vm(repo, forDomain = "https://github.com")
        advanceUntilIdle()

        assertEquals(listOf("m-enabled", "m-disabled"), viewModel.uiState.value.duplicateMasks.map { it.id })
        assertEquals(0, repo.getCalls)
        assertEquals(0, repo.getSingleCalls)
    }

    @Test
    fun `typing a domain updates duplicate matches live without calling network APIs`() = runTest {
        val figmaMask = com.fastmask.testutil.mask(
            id = "m-figma",
            state = EmailState.ENABLED,
            forDomain = "https://www.figma.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(figmaMask),
                cachedAt = java.time.Instant.now(),
            ),
        )

        val viewModel = vm(repo)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        viewModel.onDomainChange("figma.com")
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })

        viewModel.onDomainChange("other.example")
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        viewModel.resetForm(forDomain = "http://FIGMA.COM")
        advanceUntilIdle()
        assertEquals("http://FIGMA.COM", viewModel.uiState.value.forDomain)
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })
        assertEquals(0, repo.getCalls)
    }

    @Test
    fun `cache indexing runs on injected default dispatcher`() = runTest {
        val figmaMask = com.fastmask.testutil.mask(
            id = "m-figma",
            state = EmailState.ENABLED,
            forDomain = "https://www.figma.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(figmaMask),
                cachedAt = java.time.Instant.now(),
            ),
        )
        var defaultDispatches = 0
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                defaultDispatches++
                mainDispatcherRule.dispatcher.dispatch(context, block)
            }
        }

        val viewModel = vm(repo, forDomain = "figma.com", defaultDispatcher = trackingDispatcher)
        advanceUntilIdle()

        assertTrue("Expected cache indexing to dispatch onto defaultDispatcher", defaultDispatches >= 1)
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })

        val dispatchesAfterInit = defaultDispatches
        viewModel.onDomainChange("www.figma.com")
        assertEquals(
            "Keystroke lookup should not re-dispatch indexing onto defaultDispatcher",
            dispatchesAfterInit,
            defaultDispatches,
        )
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }

    @Test
    fun `cold cache triggers background refresh and populates duplicateMasks once masks arrive`() = runTest {
        val githubMask = com.fastmask.testutil.mask(
            id = "m-github",
            state = EmailState.ENABLED,
            forDomain = "https://github.com",
        )
        val refreshGate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(githubMask),
            cached = null,
        ).apply {
            beforeGet = { refreshGate.await() }
        }

        val viewModel = vm(repo, forDomain = "https://www.github.com")
        runCurrent()

        // Non-blocking: form is immediately usable while background refresh is in flight.
        assertFalse(viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertEquals(1, repo.getCalls)

        // User can type drafts while refresh is in flight without losing input.
        viewModel.onDescriptionChange("Work account")
        viewModel.onPrefixChange("gh")

        refreshGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("m-github"), viewModel.uiState.value.duplicateMasks.map { it.id })
        assertEquals("Work account", viewModel.uiState.value.description)
        assertEquals("gh", viewModel.uiState.value.emailPrefix)
        assertEquals("https://www.github.com", viewModel.uiState.value.forDomain)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `stale cache shows cached duplicates immediately and refreshes in background`() = runTest {
        val oldMask = com.fastmask.testutil.mask(
            id = "m-old",
            state = EmailState.DISABLED,
            forDomain = "https://github.com",
        )
        val newMask = com.fastmask.testutil.mask(
            id = "m-new",
            state = EmailState.ENABLED,
            forDomain = "https://github.com",
        )
        val refreshGate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(oldMask, newMask),
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(oldMask),
                cachedAt = java.time.Instant.now().minusSeconds(120),
            ),
        ).apply {
            beforeGet = { refreshGate.await() }
        }

        val viewModel = vm(repo, forDomain = "https://github.com")
        runCurrent()

        // Existing cached duplicate is surfaced immediately before refresh completes.
        assertEquals(listOf("m-old"), viewModel.uiState.value.duplicateMasks.map { it.id })
        assertEquals(1, repo.getCalls)

        refreshGate.complete(Unit)
        advanceUntilIdle()

        // Once refreshed masks arrive, enabled mask is sorted first ahead of disabled mask.
        assertEquals(listOf("m-new", "m-old"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }

    @Test
    fun `offline background refresh failure on cold cache fails silently without touching drafts or error`() = runTest {
        val repo = FakeMaskedEmailRepository(
            cached = null,
            failure = IOException("offline"),
        )

        val viewModel = vm(repo, forDomain = "https://github.com")
        viewModel.onDescriptionChange("Offline draft")
        advanceUntilIdle()

        assertEquals(1, repo.getCalls)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertNull(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals("Offline draft", viewModel.uiState.value.description)
    }

    @Test
    fun `cachedSnapshotUpdates recomputes duplicateMasks live while create screen is open`() = runTest {
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = emptyList(),
                cachedAt = java.time.Instant.now(),
            ),
        )

        val viewModel = vm(repo, forDomain = "https://linear.app")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertEquals(0, repo.getCalls)

        // Another sync or device updates the local cache while the screen is open.
        val linearMask = com.fastmask.testutil.mask(
            id = "m-linear",
            state = EmailState.ENABLED,
            forDomain = "https://www.linear.app",
        )
        repo.cached = com.fastmask.domain.model.CachedMasks(
            masks = listOf(linearMask),
            cachedAt = java.time.Instant.now(),
        )
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        assertEquals(listOf("m-linear"), viewModel.uiState.value.duplicateMasks.map { it.id })
        assertEquals(0, repo.getCalls)

        // Clearing the cache updates duplicateMasks back to empty automatically.
        repo.cached = null
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
    }

    @Test
    fun `freshness-only cache updates do not rebuild host index while content updates refresh duplicateMasks`() = runTest {
        var cachedReads = 0
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = emptyList(),
                cachedAt = java.time.Instant.now(),
            ),
        ).apply {
            beforeCachedRead = { cachedReads++ }
        }

        val viewModel = vm(repo, forDomain = "https://linear.app")
        advanceUntilIdle()
        assertEquals(1, cachedReads)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        // Freshness-only validation must not re-read cache or rebuild the host index.
        val linearMask = com.fastmask.testutil.mask(
            id = "m-linear",
            state = EmailState.ENABLED,
            forDomain = "https://www.linear.app",
        )
        repo.cached = com.fastmask.domain.model.CachedMasks(
            masks = listOf(linearMask),
            cachedAt = java.time.Instant.now(),
        )
        repo.emitCachedSnapshotUpdate(com.fastmask.domain.repository.CachedSnapshotUpdate.FRESHNESS)
        advanceUntilIdle()

        assertEquals(1, cachedReads)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        // Content change event triggers cache read and updates duplicate mask suggestions.
        repo.emitCachedSnapshotUpdate(com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT)
        advanceUntilIdle()

        assertEquals(2, cachedReads)
        assertEquals(listOf("m-linear"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }

    @Test
    fun `account switch while currentSnapshot is blocked during create rejects Account A form without write or event`() = runTest {
        val sessionDelegate = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val snapshotEntered = CompletableDeferred<Unit>()
        val releaseSnapshot = CompletableDeferred<Unit>()
        val blockingSession = BlockingSnapshotSessionRepository(
            delegate = sessionDelegate,
            snapshotEntered = snapshotEntered,
            releaseSnapshot = releaseSnapshot,
        )
        val repo = FakeMaskedEmailRepository()
        val viewModel = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = blockingSession,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        val events = mutableListOf<CreateMaskedEmailEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.onDomainChange("alice.example")
        viewModel.onDescriptionChange("Account A secret")
        viewModel.onUrlChange("https://alice.example")
        viewModel.onPrefixChange("alice")

        viewModel.create()
        snapshotEntered.await()
        assertTrue(viewModel.uiState.value.isLoading)

        // Simulate sign-in to Account B completing while create()'s currentSnapshot() is blocked.
        sessionDelegate.accountOwner = "account:b"
        sessionDelegate.signIn("token-b")

        releaseSnapshot.complete(Unit)
        advanceUntilIdle()
        collector.cancel()

        assertEquals(0, repo.createCalls)
        assertTrue(events.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `stale Account A form submitted after switch to Account B is rejected without write or event`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, sessionRepo = sessionRepo)
        val events = mutableListOf<CreateMaskedEmailEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.events.collect { events += it }
        }

        viewModel.onDomainChange("alice.example")
        viewModel.onDescriptionChange("Account A secret")

        // Switch from Account A to Account B before submit.
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")

        viewModel.create()
        advanceUntilIdle()
        collector.cancel()

        assertEquals(0, repo.createCalls)
        assertTrue(events.isEmpty())
        assertFalse(viewModel.uiState.value.isLoading)
        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.isAccountStale)
        assertEquals("", viewModel.uiState.value.forDomain)
        assertEquals("", viewModel.uiState.value.description)
    }

    @Test
    fun `saved Account A draft is discarded when recreated under Account B so no A metadata reaches B`() = runTest {
        val handle = SavedStateHandle(mapOf(NavRoutes.ARG_FOR_DOMAIN to "https://alice-share.example"))
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        first.onPrefixChange("alice")
        first.onDomainChange("https://alice.example")
        first.onDescriptionChange("Account A secret")
        first.onUrlChange("https://alice.example/login")
        first.onStateChange(EmailState.DISABLED)

        // Switch Account A -> Account B, then recreate ViewModel with the saved handle.
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")

        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )

        val restoredState = recreated.uiState.value
        assertEquals("", restoredState.emailPrefix)
        assertEquals("", restoredState.forDomain)
        assertEquals("", restoredState.description)
        assertEquals("", restoredState.url)
        assertEquals(EmailState.ENABLED, restoredState.initialState)
        assertFalse(restoredState.isAccountStale)

        recreated.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(sessionRepo.accountGeneration, repo.lastCreateExpectedGeneration)
        assertNull(repo.lastCreateParams?.emailPrefix)
        assertNull(repo.lastCreateParams?.forDomain)
        assertNull(repo.lastCreateParams?.description)
        assertNull(repo.lastCreateParams?.url)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `saved Account A draft is discarded after process death when Account B starts at generation 0`() = runTest {
        val handle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository()
        val sessionA = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionA,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        first.onPrefixChange("alice")
        first.onDomainChange("alice.example")
        first.onDescriptionChange("Account A secret")
        first.onUrlChange("https://alice.example")
        first.onStateChange(EmailState.DISABLED)

        // New process under Account B also starts at generation 0.
        val sessionB = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:b"
        }
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionB,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-2" },
        )

        assertEquals("", recreated.uiState.value.emailPrefix)
        assertEquals("", recreated.uiState.value.forDomain)
        assertEquals("", recreated.uiState.value.description)
        assertEquals("", recreated.uiState.value.url)
        assertEquals(EmailState.ENABLED, recreated.uiState.value.initialState)

        recreated.create()
        advanceUntilIdle()

        assertNull(repo.lastCreateParams?.emailPrefix)
        assertNull(repo.lastCreateParams?.forDomain)
        assertNull(repo.lastCreateParams?.description)
        assertNull(repo.lastCreateParams?.url)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `same-account draft survives process death when durable accountOwner matches`() = runTest {
        val handle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository()
        val sessionProcess1 = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess1,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        first.onPrefixChange("shop")
        first.onDomainChange("https://shop.example")
        first.onDescriptionChange("Orders")
        first.onUrlChange("https://shop.example/login")
        first.onStateChange(EmailState.DISABLED)

        val sessionProcess2 = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess2,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-2" },
        )

        val state = recreated.uiState.value
        assertEquals("shop", state.emailPrefix)
        assertEquals("https://shop.example", state.forDomain)
        assertEquals("Orders", state.description)
        assertEquals("https://shop.example/login", state.url)
        assertEquals(EmailState.DISABLED, state.initialState)

        recreated.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("shop", repo.lastCreateParams?.emailPrefix)
        assertEquals("https://shop.example", repo.lastCreateParams?.forDomain)
        assertEquals("Orders", repo.lastCreateParams?.description)
        assertEquals("https://shop.example/login", repo.lastCreateParams?.url)
        assertEquals(EmailState.DISABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `cross-process draft without durable accountOwner fails closed and is discarded`() = runTest {
        val handle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository()
        val sessionProcess1 = FakeSessionRepository(initial = Session.ACCOUNT) // accountOwner == null
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess1,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        first.onDomainChange("alice.example")
        first.onDescriptionChange("Unbound owner secret")

        val sessionProcess2 = FakeSessionRepository(initial = Session.ACCOUNT) // accountOwner == null, gen == 0
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess2,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-2" },
        )

        assertEquals("", recreated.uiState.value.forDomain)
        assertEquals("", recreated.uiState.value.description)
    }

    @Test
    fun `unbound legacy draft without origin metadata is discarded before restoring or submitting`() = runTest {
        val legacyHandle = SavedStateHandle(
            mapOf(
                "create_prefix" to "legacy",
                "create_domain" to "legacy.example",
                "create_description" to "Legacy secret",
                "create_url" to "https://legacy.example",
                "create_state" to EmailState.DISABLED.name,
            ),
        )
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:b"
        }
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = legacyHandle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )

        assertEquals("", recreated.uiState.value.emailPrefix)
        assertEquals("", recreated.uiState.value.forDomain)
        assertEquals("", recreated.uiState.value.description)
        assertEquals("", recreated.uiState.value.url)
        assertEquals(EmailState.ENABLED, recreated.uiState.value.initialState)

        recreated.create()
        advanceUntilIdle()

        assertNull(repo.lastCreateParams?.emailPrefix)
        assertNull(repo.lastCreateParams?.forDomain)
        assertNull(repo.lastCreateParams?.description)
        assertNull(repo.lastCreateParams?.url)
        assertEquals(EmailState.ENABLED, repo.lastCreateParams?.state)
    }

    @Test
    fun `form born SIGNED_OUT binds at most once to first active account and rejects subsequent switch`() = runTest {
        val sessionRepo = FakeSessionRepository(initial = Session.SIGNED_OUT)
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, sessionRepo = sessionRepo)

        viewModel.onDescriptionChange("Pre-login draft")
        viewModel.create()
        advanceUntilIdle()
        assertEquals(0, repo.createCalls)

        // First active session: binds once to Account A.
        sessionRepo.accountOwner = "account:a"
        sessionRepo.signIn("token-a")
        runCurrent()

        assertFalse(viewModel.uiState.value.isAccountStale)
        assertEquals("Pre-login draft", viewModel.uiState.value.description)

        // Switching from Account A to Account B must invalidate the already-bound form.
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        runCurrent()

        assertTrue(viewModel.uiState.value.isAccountStale)
        assertEquals("", viewModel.uiState.value.description)

        viewModel.create()
        advanceUntilIdle()

        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `account A search prefill without edits is discarded after switch to B and handle recreation so no A domain reaches B`() = runTest {
        val handle = SavedStateHandle(mapOf(NavRoutes.ARG_FOR_DOMAIN to "sensitive-search.example"))
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = FakeMaskedEmailRepository()
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        assertEquals("sensitive-search.example", first.uiState.value.forDomain)
        assertEquals("sensitive-search.example", first.uiState.value.prefilledDomain)
        assertFalse(first.uiState.value.isDirty)

        // Switch Account A -> Account B without any edits on the create form.
        sessionRepo.accountOwner = "account:b"
        sessionRepo.signIn("token-b")
        runCurrent()

        assertTrue(first.uiState.value.isAccountStale)
        assertEquals("", first.uiState.value.forDomain)

        // Recreate ViewModel with the saved handle under Account B.
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        assertEquals("", recreated.uiState.value.forDomain)
        assertEquals("", recreated.uiState.value.prefilledDomain)
        assertFalse(recreated.uiState.value.isAccountStale)

        recreated.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(sessionRepo.accountGeneration, repo.lastCreateExpectedGeneration)
        assertNull(repo.lastCreateParams?.forDomain)

        // Even if Navigation re-injects ARG_FOR_DOMAIN from defaultArgs alongside the saved tombstone,
        // the tombstone keeps Account A's domain suppressed.
        val reinjectedHandle = SavedStateHandle(
            handle.keys().associateWith { key -> handle.get<Any?>(key) } +
                (NavRoutes.ARG_FOR_DOMAIN to "sensitive-search.example"),
        )
        val recreatedWithDefaultArgs = CreateMaskedEmailViewModel(
            savedStateHandle = reinjectedHandle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        assertEquals("", recreatedWithDefaultArgs.uiState.value.forDomain)
        assertEquals("", recreatedWithDefaultArgs.uiState.value.prefilledDomain)
    }

    @Test
    fun `account A search prefill without edits is discarded after process death when Account B starts at generation 0`() = runTest {
        val handle = SavedStateHandle(mapOf(NavRoutes.ARG_FOR_DOMAIN to "sensitive-search.example"))
        val repo = FakeMaskedEmailRepository()
        val sessionA = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionA,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        assertEquals("sensitive-search.example", first.uiState.value.forDomain)

        // Process dies before any live switch; Account B starts at generation 0 in a new process.
        val sessionB = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:b"
        }
        val recreated = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionB,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-2" },
        )
        assertEquals("", recreated.uiState.value.forDomain)
        assertEquals("", recreated.uiState.value.prefilledDomain)
        assertFalse(recreated.uiState.value.isAccountStale)

        recreated.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertNull(repo.lastCreateParams?.forDomain)
    }

    @Test
    fun `same-account route prefill without edits survives in-process and cross-process restoration`() = runTest {
        val handle = SavedStateHandle(mapOf(NavRoutes.ARG_FOR_DOMAIN to "linear.app"))
        val repo = FakeMaskedEmailRepository()
        val sessionProcess1 = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess1,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        assertEquals("linear.app", first.uiState.value.forDomain)
        assertEquals("linear.app", first.uiState.value.prefilledDomain)
        assertFalse(first.uiState.value.isDirty)

        // Same-process recreation under the same account.
        val sameProcess = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess1,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-1" },
        )
        assertEquals("linear.app", sameProcess.uiState.value.forDomain)
        assertEquals("linear.app", sameProcess.uiState.value.prefilledDomain)
        assertFalse(sameProcess.uiState.value.isDirty)

        // Cross-process recreation under the same durable accountOwner.
        val sessionProcess2 = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val crossProcess = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionProcess2,
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
            processNonceProvider = { "process-2" },
        )
        assertEquals("linear.app", crossProcess.uiState.value.forDomain)
        assertEquals("linear.app", crossProcess.uiState.value.prefilledDomain)
        assertFalse(crossProcess.uiState.value.isDirty)

        crossProcess.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("linear.app", repo.lastCreateParams?.forDomain)
    }

    // --- default prefix prefill ---------------------------------------------

    @Test
    fun `default prefix prefills fresh form without marking dirty and submits it`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(
            repo = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(initial = "mysite_"),
        )
        advanceUntilIdle()

        assertEquals("mysite_", viewModel.uiState.value.emailPrefix)
        assertEquals("mysite_", viewModel.uiState.value.prefilledPrefix)
        assertFalse(viewModel.uiState.value.isDirty)

        viewModel.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("mysite_", repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `clearing prefilled prefix marks form dirty and sends null emailPrefix`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(
            repo = repo,
            defaultPrefixSetting = FakeDefaultPrefixSetting(initial = "mysite_"),
        )
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isDirty)

        viewModel.onPrefixChange("")

        assertEquals("", viewModel.uiState.value.emailPrefix)
        assertEquals("mysite_", viewModel.uiState.value.prefilledPrefix)
        assertTrue(viewModel.uiState.value.isDirty)

        viewModel.create()
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertNull(repo.lastCreateParams?.emailPrefix)
    }

    @Test
    fun `resetForm reloads current default prefix`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val defaultPrefixSetting = FakeDefaultPrefixSetting(initial = "first_")
        val viewModel = vm(repo = repo, defaultPrefixSetting = defaultPrefixSetting)
        advanceUntilIdle()
        assertEquals("first_", viewModel.uiState.value.emailPrefix)

        defaultPrefixSetting.setDefaultPrefix("second_")
        viewModel.resetForm(forDomain = "example.com")
        advanceUntilIdle()

        assertEquals("second_", viewModel.uiState.value.emailPrefix)
        assertEquals("second_", viewModel.uiState.value.prefilledPrefix)
        assertEquals("example.com", viewModel.uiState.value.forDomain)
        assertFalse(viewModel.uiState.value.isDirty)
    }

    @Test
    fun `restored draft prefix including explicitly cleared prefix is not overwritten by default prefix`() = runTest {
        val repo = FakeMaskedEmailRepository()
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val defaultPrefixSetting = FakeDefaultPrefixSetting(initial = "default_")
        val handle = SavedStateHandle()

        val first = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = defaultPrefixSetting,
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()
        assertEquals("default_", first.uiState.value.emailPrefix)

        // User explicitly clears the prefilled prefix before recreation.
        first.onPrefixChange("")

        val restored = CreateMaskedEmailViewModel(
            savedStateHandle = handle,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = defaultPrefixSetting,
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        assertEquals("", restored.uiState.value.emailPrefix)
    }

    @Test
    fun `immediate create while default prefix read is blocked awaits default prefix and submits it`() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = BlockingDefaultPrefixSetting(
            prefixProvider = { "mysite_" },
            onReadEntered = { readEntered.complete(Unit) },
            release = { releaseRead.await() },
        )
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, defaultPrefixSetting = blockingPrefix)

        viewModel.create()
        readEntered.await()
        runCurrent()

        assertTrue(viewModel.uiState.value.isLoading)
        assertEquals(0, repo.createCalls)

        releaseRead.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("mysite_", repo.lastCreateParams?.emailPrefix)
        assertEquals("mysite_", viewModel.uiState.value.emailPrefix)
        assertEquals("mysite_", viewModel.uiState.value.prefilledPrefix)
    }

    @Test
    fun `immediate create after resetForm while default prefix read is blocked awaits fresh default prefix`() = runTest {
        var currentPrefix = "first_"
        var readEntered: CompletableDeferred<Unit>? = null
        var releaseRead: CompletableDeferred<Unit>? = null
        val blockingPrefix = BlockingDefaultPrefixSetting(
            prefixProvider = { currentPrefix },
            onReadEntered = { readEntered?.complete(Unit) },
            release = { releaseRead?.await() },
        )
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, defaultPrefixSetting = blockingPrefix)
        advanceUntilIdle()
        assertEquals("first_", viewModel.uiState.value.emailPrefix)

        currentPrefix = "second_"
        val resetReadEntered = CompletableDeferred<Unit>()
        val resetReleaseRead = CompletableDeferred<Unit>()
        readEntered = resetReadEntered
        releaseRead = resetReleaseRead

        viewModel.resetForm(forDomain = "example.com")
        viewModel.create()
        resetReadEntered.await()
        runCurrent()

        assertTrue(viewModel.uiState.value.isLoading)
        assertEquals(0, repo.createCalls)

        resetReleaseRead.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("second_", repo.lastCreateParams?.emailPrefix)
        assertEquals("example.com", repo.lastCreateParams?.forDomain)
        assertEquals("second_", viewModel.uiState.value.emailPrefix)
        assertEquals("second_", viewModel.uiState.value.prefilledPrefix)
    }

    @Test
    fun `manual blank edit while default prefix read is blocked overrides pending default and submits null`() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = BlockingDefaultPrefixSetting(
            prefixProvider = { "mysite_" },
            onReadEntered = { readEntered.complete(Unit) },
            release = { releaseRead.await() },
        )
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, defaultPrefixSetting = blockingPrefix)
        readEntered.await()

        viewModel.onPrefixChange("")
        viewModel.create()
        releaseRead.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertNull(repo.lastCreateParams?.emailPrefix)
        assertEquals("", viewModel.uiState.value.emailPrefix)
        assertEquals("", viewModel.uiState.value.prefilledPrefix)
    }

    @Test
    fun `manual custom edit while default prefix read is blocked overrides pending default`() = runTest {
        val readEntered = CompletableDeferred<Unit>()
        val releaseRead = CompletableDeferred<Unit>()
        val blockingPrefix = BlockingDefaultPrefixSetting(
            prefixProvider = { "mysite_" },
            onReadEntered = { readEntered.complete(Unit) },
            release = { releaseRead.await() },
        )
        val repo = FakeMaskedEmailRepository()
        val viewModel = vm(repo = repo, defaultPrefixSetting = blockingPrefix)
        readEntered.await()

        viewModel.onPrefixChange("custom_")
        viewModel.create()
        releaseRead.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals("custom_", repo.lastCreateParams?.emailPrefix)
        assertEquals("custom_", viewModel.uiState.value.emailPrefix)
    }

    @Test
    fun `inactive CreateMaskedEmailViewModel skips host index rebuilds on cachedSnapshotUpdates and refreshes on reopen`() = runTest {
        val base = java.time.Instant.parse("2026-06-15T12:00:00Z")
        val initialMask = com.fastmask.testutil.mask(
            id = "m-1",
            state = EmailState.ENABLED,
            forDomain = "https://github.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(initialMask),
                cachedAt = base,
                contentUpdatedAt = base,
            ),
        )
        var defaultDispatches = 0
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                defaultDispatches++
                mainDispatcherRule.dispatcher.dispatch(context, block)
            }
        }

        val viewModel = vm(repo, forDomain = "linear.app", defaultDispatcher = trackingDispatcher).apply {
            nowProvider = { base }
        }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        // Mark pane inactive (as MasksWorkspace does when showing None or Detail).
        viewModel.setActive(false)
        defaultDispatches = 0

        // Emit changed cache snapshots while inactive: zero indexing dispatches.
        val linearMask = com.fastmask.testutil.mask(
            id = "m-linear",
            state = EmailState.ENABLED,
            forDomain = "https://www.linear.app",
        )
        repo.cached = com.fastmask.domain.model.CachedMasks(
            masks = listOf(initialMask, linearMask),
            cachedAt = base.plusSeconds(5),
            contentUpdatedAt = base.plusSeconds(5),
        )
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        assertEquals("Inactive Create VM must not rebuild host index", 0, defaultDispatches)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())

        // Reopening the Create pane refreshes the index once and surfaces the new duplicate.
        viewModel.setActive(true)
        advanceUntilIdle()

        assertEquals(1, defaultDispatches)
        assertEquals(listOf("m-linear"), viewModel.uiState.value.duplicateMasks.map { it.id })

        // Closing and reopening without any cache content change skips rebuilding.
        viewModel.setActive(false)
        defaultDispatches = 0
        viewModel.setActive(true)
        advanceUntilIdle()

        assertEquals("Reopening with unchanged cache must not rebuild host index", 0, defaultDispatches)
        assertEquals(listOf("m-linear"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }

    @Test
    fun `unchanged delta sync updating only cachedAt triggers zero index rebuilds while open`() = runTest {
        val base = java.time.Instant.parse("2026-06-15T12:00:00Z")
        val figmaMask = com.fastmask.testutil.mask(
            id = "m-figma",
            state = EmailState.ENABLED,
            forDomain = "https://figma.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(figmaMask),
                cachedAt = base,
                contentUpdatedAt = base,
            ),
        )
        var defaultDispatches = 0
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                defaultDispatches++
                mainDispatcherRule.dispatcher.dispatch(context, block)
            }
        }

        val viewModel = vm(repo, forDomain = "figma.com", defaultDispatcher = trackingDispatcher).apply {
            nowProvider = { base }
        }
        advanceUntilIdle()
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })

        // Simulate unchanged JMAP delta sync: cachedAt advances, contentUpdatedAt & masks stay identical.
        defaultDispatches = 0
        repo.cached = repo.cached!!.copy(cachedAt = base.plusSeconds(10))
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        assertEquals("Unchanged delta sync must not rebuild host index", 0, defaultDispatches)
        assertEquals(listOf("m-figma"), viewModel.uiState.value.duplicateMasks.map { it.id })

        // Changed delta sync updates contentUpdatedAt and masks -> rebuilds live.
        val secondFigmaMask = com.fastmask.testutil.mask(
            id = "m-figma-2",
            state = EmailState.PENDING,
            forDomain = "https://www.figma.com",
        )
        repo.cached = com.fastmask.domain.model.CachedMasks(
            masks = listOf(figmaMask, secondFigmaMask),
            cachedAt = base.plusSeconds(20),
            contentUpdatedAt = base.plusSeconds(20),
        )
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        assertEquals(1, defaultDispatches)
        assertEquals(listOf("m-figma", "m-figma-2"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }

    @Test
    fun `dismiss change cached data and reopen with delayed dispatcher does not expose stale duplicateMasks via resetForm or onDomainChange`() = runTest {
        val base = java.time.Instant.parse("2026-06-15T12:00:00Z")
        val oldFigmaMask = com.fastmask.testutil.mask(
            id = "m-figma-old",
            state = EmailState.ENABLED,
            forDomain = "https://figma.com",
        )
        val repo = FakeMaskedEmailRepository(
            cached = com.fastmask.domain.model.CachedMasks(
                masks = listOf(oldFigmaMask),
                cachedAt = base,
                contentUpdatedAt = base,
            ),
        )
        val queuedBlocks = ArrayDeque<Runnable>()
        var pauseDefaultDispatcher = false
        val controllableDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (pauseDefaultDispatcher) {
                    queuedBlocks.addLast(block)
                } else {
                    mainDispatcherRule.dispatcher.dispatch(context, block)
                }
            }
        }

        val viewModel = vm(repo, forDomain = "figma.com", defaultDispatcher = controllableDispatcher).apply {
            nowProvider = { base }
        }
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isCheckingDuplicates)
        assertEquals(listOf("m-figma-old"), viewModel.uiState.value.duplicateMasks.map { it.id })

        // Close Create pane -> duplicateMasks cleared and host index invalidated.
        viewModel.setActive(false)
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertFalse(viewModel.uiState.value.isCheckingDuplicates)

        // While inactive, cached data changes: oldFigmaMask is removed and replaced by a different mask.
        val replacementMask = com.fastmask.testutil.mask(
            id = "m-figma-new",
            state = EmailState.ENABLED,
            forDomain = "https://www.figma.com",
        )
        repo.cached = com.fastmask.domain.model.CachedMasks(
            masks = listOf(replacementMask),
            cachedAt = base.plusSeconds(5),
            contentUpdatedAt = base.plusSeconds(5),
        )
        repo.emitCachedSnapshotUpdate()
        advanceUntilIdle()

        // MasksWorkspace may call resetForm(forDomain) before setActive(true) runs.
        viewModel.resetForm(forDomain = "figma.com")
        assertTrue(
            "resetForm while inactive must not expose stale duplicateMasks",
            viewModel.uiState.value.duplicateMasks.isEmpty(),
        )

        // Pause defaultDispatcher and reopen: stale m-figma-old must stay hidden and loading must be active.
        pauseDefaultDispatcher = true
        viewModel.setActive(true)
        runCurrent()

        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertTrue(viewModel.uiState.value.isCheckingDuplicates)
        assertTrue(queuedBlocks.isNotEmpty())

        // Typing the domain again while the fresh index is still computing must NOT expose stale duplicates.
        viewModel.onDomainChange("https://figma.com")
        assertTrue(viewModel.uiState.value.duplicateMasks.isEmpty())
        assertTrue(viewModel.uiState.value.isCheckingDuplicates)

        // Release delayed dispatcher: only the fresh replacement mask is exposed and loading clears.
        pauseDefaultDispatcher = false
        while (queuedBlocks.isNotEmpty()) {
            mainDispatcherRule.dispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, queuedBlocks.removeFirst())
        }
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isCheckingDuplicates)
        assertEquals(listOf("m-figma-new"), viewModel.uiState.value.duplicateMasks.map { it.id })
    }
}

private class BlockingDefaultPrefixSetting(
    private val prefixProvider: () -> String,
    private val onReadEntered: () -> Unit,
    private val release: suspend () -> Unit,
) : com.fastmask.domain.repository.DefaultPrefixSetting by FakeDefaultPrefixSetting() {
    override suspend fun currentDefaultPrefix(): String {
        onReadEntered()
        release()
        return prefixProvider()
    }
}

/** Blocks the first [currentSnapshot] call until [releaseSnapshot] completes to test mutex-contention races. */
private class BlockingSnapshotSessionRepository(
    private val delegate: com.fastmask.domain.repository.SessionRepository,
    private val snapshotEntered: CompletableDeferred<Unit>,
    private val releaseSnapshot: CompletableDeferred<Unit>,
) : com.fastmask.domain.repository.SessionRepository by delegate {
    override suspend fun currentSnapshot(): com.fastmask.domain.repository.SessionSnapshot {
        snapshotEntered.complete(Unit)
        releaseSnapshot.await()
        return delegate.currentSnapshot()
    }
}

/** Holds createMaskedEmail until [gate] completes, so a test can act while the request is in flight. */
private class GatedCreateRepository(
    private val inner: FakeMaskedEmailRepository,
    private val gate: CompletableDeferred<Unit>,
) : MaskedEmailRepository by inner {
    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> =
        createMaskedEmail(params, expectedGeneration = null)

    override suspend fun createMaskedEmail(
        params: CreateMaskedEmailParams,
        expectedGeneration: Long?,
    ): Result<MaskedEmail> {
        gate.await()
        return inner.createMaskedEmail(params, expectedGeneration)
    }
}
