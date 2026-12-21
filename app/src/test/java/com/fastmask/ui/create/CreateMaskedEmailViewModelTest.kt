@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.create

import com.fastmask.domain.model.EmailState
import androidx.lifecycle.SavedStateHandle
import com.fastmask.testutil.FakeMaskedEmailRepository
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
        defaultDispatcher: CoroutineDispatcher = mainDispatcherRule.dispatcher,
    ) =
        CreateMaskedEmailViewModel(
            SavedStateHandle(
                if (forDomain == null) emptyMap() else mapOf(NavRoutes.ARG_FOR_DOMAIN to forDomain),
            ),
            repo,
            object : com.fastmask.domain.review.ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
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
            object : com.fastmask.domain.review.ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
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
        val trigger = object : com.fastmask.domain.review.ReviewTrigger {
            override suspend fun onMaskCreated() = Unit
        }
        val first = CreateMaskedEmailViewModel(handle, repo, trigger, mainDispatcherRule.dispatcher)
        first.onPrefixChange("shop")
        first.onDomainChange("https://edited.example")
        first.onDescriptionChange("Orders")
        first.onUrlChange("https://edited.example/login")
        first.onStateChange(EmailState.DISABLED)

        val restored = CreateMaskedEmailViewModel(handle, repo, trigger, mainDispatcherRule.dispatcher)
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
}

/** Holds createMaskedEmail until [gate] completes, so a test can act while the request is in flight. */
private class GatedCreateRepository(
    private val inner: FakeMaskedEmailRepository,
    private val gate: CompletableDeferred<Unit>,
) : MaskedEmailRepository by inner {
    override suspend fun createMaskedEmail(params: CreateMaskedEmailParams): Result<MaskedEmail> {
        gate.await()
        return inner.createMaskedEmail(params)
    }
}
