package com.fastmask.data.session

import android.content.Context
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SessionRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private var hasToken = false
    private var storedDemo = false
    private var storedOnboarding = AccountOnboardingState()

    private val tokenStorage = mockk<TokenStorage> {
        every { hasToken() } answers { hasToken }
        every { saveToken(any()) } answers { hasToken = true }
        every { clearToken() } answers { hasToken = false }
    }
    private val jmapApi = mockk<JmapApi> {
        justRun { clearSession() }
        coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
    }
    private val store = mockk<SessionStore> {
        coEvery { isDemo() } answers { storedDemo }
        coEvery { startDemo() } answers { storedDemo = true }
        coEvery { endDemo() } answers { storedDemo = false }
        every { tutorialCompleted } returns flowOf(false)
        coJustRun { completeTutorial() }
        every { accountOnboarding } answers { flowOf(storedOnboarding) }
        coEvery { markQuickAccessPromptShown() } answers {
            storedOnboarding = storedOnboarding.copy(quickAccessPromptShown = true)
        }
        coEvery { setWorkflowTipIndex(any()) } answers {
            storedOnboarding = storedOnboarding.copy(tipIndex = firstArg<Int>().coerceAtLeast(0))
        }
        coEvery { dismissWorkflowTips() } answers {
            storedOnboarding = storedOnboarding.copy(tipsDismissed = true)
        }
        coEvery { resetAccountOnboarding() } answers {
            storedOnboarding = AccountOnboardingState()
        }
    }
    private val maskCache = mockk<MaskedEmailCache>(relaxed = true)
    private val pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true)
    private val watchedMasksStore = mockk<com.fastmask.data.local.WatchedMasksStore>(relaxed = true)
    private val watchedMaskSyncScheduler = com.fastmask.testutil.FakeWatchedMaskSyncScheduler()
    private val watchedMaskAlertNotifier = com.fastmask.testutil.FakeWatchedMaskAlertNotifier()
    private val widgetSetting = FakeWidgetSetting(show = true)
    private val demoRepository = DemoMaskedEmailRepositoryImpl()

    private val exportCache: ExportCache by lazy {
        ExportCache(mockk<Context> { every { cacheDir } returns temp.newFolder("cache") }, Dispatchers.Unconfined)
    }

    /** An export of the previous account's masks, written the way the app writes one. */
    private suspend fun writeExport(): File =
        (exportCache.export { Result.success(emptyList()) } as ExportOutcome.Written).file

    private fun repository() = SessionRepositoryImpl(
        tokenStorage = tokenStorage,
        jmapApi = jmapApi,
        store = store,
        demoRepository = demoRepository,
        exportCache = exportCache,
        maskCache = maskCache,
        pinnedMasksStore = pinnedMasksStore,
        watchedMasksStore = watchedMasksStore,
        watchedMaskSyncScheduler = watchedMaskSyncScheduler,
        watchedMaskAlertNotifier = watchedMaskAlertNotifier,
        widgetSetting = widgetSetting,
        ioDispatcher = UnconfinedTestDispatcher(),
    )

    @Test
    fun `a stored demo is signed in without opening encrypted token storage`() = runTest {
        storedDemo = true

        assertEquals(Session.DEMO, repository().current())
        verify(exactly = 0) { tokenStorage.hasToken() }
    }

    @Test
    fun `a stored token is the real account`() = runTest {
        hasToken = true

        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `nothing stored is signed out`() = runTest {
        assertEquals(Session.SIGNED_OUT, repository().current())
    }

    @Test
    fun `an unreadable mode preference falls back to the real account, never the demo`() = runTest {
        coEvery { store.isDemo() } throws java.io.IOException("unreadable")
        hasToken = true

        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `sign in stores the token and publishes the account`() = runTest {
        val repository = repository()

        assertTrue(repository.signIn("fmu1-token").isSuccess)

        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `a rejected token stores nothing and stays signed out`() = runTest {
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))
        val repository = repository()

        assertTrue(repository.signIn("bad").isFailure)

        assertFalse(hasToken)
        assertEquals(Session.SIGNED_OUT, repository.current())
    }

    @Test
    fun `sign in drops the previous account's exports and snapshot`() = runTest {
        val export = writeExport()

        repository().signIn("fmu1-token")

        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
    }

    @Test
    fun `sign out drops the token, exports and snapshot`() = runTest {
        hasToken = true
        val repository = repository()
        val export = writeExport()

        repository.signOut()

        assertFalse(hasToken)
        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
        verify { jmapApi.clearSession() }
        assertEquals(Session.SIGNED_OUT, repository.session.value)
    }

    @Test
    fun `sign out turns widget addresses off for the next account`() = runTest {
        hasToken = true

        repository().signOut()

        assertFalse(widgetSetting.showAddresses.first())
    }

    @Test
    fun `sign in turns off widget addresses left by an account that never signed out`() = runTest {
        repository().signIn("fmu1-token")

        assertFalse(widgetSetting.showAddresses.first())
    }

    @Test
    fun `a rejected token keeps the widget choice`() = runTest {
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))

        repository().signIn("bad")

        assertTrue(widgetSetting.showAddresses.first())
    }

    @Test
    fun `signing out of the demo ends it`() = runTest {
        val repository = repository()
        repository.enterDemo()

        repository.signOut()

        assertFalse(storedDemo)
        assertEquals(Session.SIGNED_OUT, repository.current())
    }

    @Test
    fun `every demo starts from the seed list`() = runTest {
        val repository = repository()
        repository.enterDemo()
        // Entering re-dates the seeds from "now", so compare which masks there are, not their ages.
        val seed = demoRepository.getMaskedEmails().getOrThrow().map { it.id }
        demoRepository.createMaskedEmail(CreateMaskedEmailParams())
        repository.signOut()

        repository.enterDemo()

        assertEquals(seed, demoRepository.getMaskedEmails().getOrThrow().map { it.id })
        assertEquals(Session.DEMO, repository.session.value)
    }

    @Test
    fun `cold start in demo loads persisted tutorialCompleted before first composition`() = runTest {
        storedDemo = true
        every { store.tutorialCompleted } returns flowOf(true)
        val repository = repository()

        assertEquals(Session.DEMO, repository.current())
        assertTrue(repository.tutorialCompleted.value)
    }

    @Test
    fun `enterDemo resets tutorialCompleted and completeTutorial sets it`() = runTest {
        val repository = repository()
        assertTrue(repository.tutorialCompleted.value)

        repository.enterDemo()
        assertFalse(repository.tutorialCompleted.value)

        repository.completeTutorial()
        assertTrue(repository.tutorialCompleted.value)
    }

    @Test
    fun `signing in ends a stored demo so the next cold start is the account`() = runTest {
        storedDemo = true

        assertTrue(repository().signIn("fmu1-token").isSuccess)

        assertFalse(storedDemo)
        assertEquals(Session.ACCOUNT, repository().current())
    }

    @Test
    fun `a rejected sign in leaves a stored demo alone`() = runTest {
        storedDemo = true
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("401"))

        assertTrue(repository().signIn("bad").isFailure)

        assertTrue(storedDemo)
    }

    @Test
    fun `entering the demo drops a stored token`() = runTest {
        hasToken = true

        repository().enterDemo()

        assertFalse(hasToken)
    }

    @Test
    fun `entering the demo while signed in drops the account's exports and snapshot`() = runTest {
        hasToken = true
        val export = writeExport()

        repository().enterDemo()

        assertFalse(export.exists())
        verify { maskCache.clear() }
        coVerify { pinnedMasksStore.clear() }
        verify { jmapApi.clearSession() }
    }

    @Test
    fun `sign in saves the token before ending the demo`() = runTest {
        storedDemo = true
        val order = mutableListOf<String>()
        every { tokenStorage.saveToken(any()) } answers { order += "save"; hasToken = true }
        coEvery { store.endDemo() } answers { order += "endDemo"; storedDemo = false }

        repository().signIn("fmu1-token")

        assertEquals(listOf("save", "endDemo"), order)
    }

    @Test
    fun `sign in rethrows cancellation instead of returning it as a failure`() = runTest {
        coEvery { store.endDemo() } throws kotlinx.coroutines.CancellationException("cancelled")

        val thrown = runCatching { repository().signIn("fmu1-token") }.exceptionOrNull()

        assertTrue(thrown is kotlinx.coroutines.CancellationException)
    }

    @Test
    fun `successful sign in keeps the validated JMAP session instead of clearing it`() = runTest {
        val export = writeExport()

        assertTrue(repository().signIn("fmu1-token").isSuccess)

        assertFalse(export.exists())
        verify { maskCache.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
    }

    @Test
    fun `network failure during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        coEvery { jmapApi.getSession(any()) } returns Result.failure(java.io.IOException("offline"))

        assertTrue(repository.signIn("fmu1-new-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        coVerify(exactly = 0) { pinnedMasksStore.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `rejected token during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        coEvery { jmapApi.getSession(any()) } returns Result.failure(AuthRejectedException())

        assertTrue(repository.signIn("fmu1-bad-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        coVerify(exactly = 0) { pinnedMasksStore.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `token storage failure during sign in preserves active account caches and session`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val export = writeExport()
        every { tokenStorage.saveToken(any()) } throws java.io.IOException("keystore unavailable")

        assertTrue(repository.signIn("fmu1-new-token").isFailure)

        assertTrue(export.exists())
        verify(exactly = 0) { maskCache.clear() }
        verify(exactly = 0) { jmapApi.clearSession() }
        assertTrue(hasToken)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `sign out clears watched masks, cancels alerts and background sync, and advances account generation`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genBefore = repository.accountGeneration

        repository.signOut()

        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(1, watchedMaskAlertNotifier.cancelAllCalls)
        assertTrue(repository.accountGeneration > genBefore)
    }

    @Test
    fun `sign in to another account cancels stale alerts and advances account generation`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genBefore = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-account-b").isSuccess)

        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(1, watchedMaskAlertNotifier.cancelAllCalls)
        assertTrue(repository.accountGeneration > genBefore)
    }

    @Test
    fun `loads persisted account onboarding state when signed in`() = runTest {
        hasToken = true
        storedOnboarding = AccountOnboardingState(
            quickAccessPromptShown = true,
            tipIndex = 2,
            tipsDismissed = true,
        )
        val repository = repository()

        assertEquals(Session.ACCOUNT, repository.current())
        assertEquals(storedOnboarding, repository.accountOnboarding.value)
    }

    @Test
    fun `updates persist account onboarding state and only explicit sign out resets it`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genA = repository.accountGeneration

        assertTrue(repository.markQuickAccessPromptShown(genA))
        assertTrue(repository.setWorkflowTipIndex(4, genA))
        assertTrue(repository.dismissWorkflowTips(genA))

        val expected = AccountOnboardingState(
            quickAccessPromptShown = true,
            tipIndex = 4,
            tipsDismissed = true,
        )
        assertEquals(expected, repository.accountOnboarding.value)
        assertEquals(expected, storedOnboarding)

        // Entering demo does not reset persisted signed-in onboarding flags.
        repository.enterDemo()
        assertEquals(expected, storedOnboarding)

        // Re-signing in preserves persisted onboarding flags.
        assertTrue(repository.signIn("fmu1-account-a").isSuccess)
        assertEquals(expected, repository.accountOnboarding.value)

        // Explicit sign-out resets onboarding flags.
        repository.signOut()
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)
    }

    @Test
    fun `rejects onboarding mutations while signed out or in demo mode`() = runTest {
        val repository = repository()
        assertEquals(Session.SIGNED_OUT, repository.current())
        val signedOutGen = repository.accountGeneration

        assertFalse(repository.markQuickAccessPromptShown(signedOutGen))
        assertFalse(repository.setWorkflowTipIndex(2, signedOutGen))
        assertFalse(repository.dismissWorkflowTips(signedOutGen))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        repository.enterDemo()
        val demoGen = repository.accountGeneration
        assertFalse(repository.markQuickAccessPromptShown(demoGen))
        assertFalse(repository.setWorkflowTipIndex(2, demoGen))
        assertFalse(repository.dismissWorkflowTips(demoGen))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)
    }

    @Test
    fun `blocks stale account A onboarding mutations after sign-out and account B sign-in`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genA = repository.accountGeneration

        // Explicit sign-out resets onboarding storage and advances generation.
        repository.signOut()
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Queued Account A mutations arriving while signed out must be rejected.
        assertFalse(repository.markQuickAccessPromptShown(genA))
        assertFalse(repository.setWorkflowTipIndex(3, genA))
        assertFalse(repository.dismissWorkflowTips(genA))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Account B signs in and starts with clean onboarding state.
        assertTrue(repository.signIn("fmu1-account-b").isSuccess)
        val genB = repository.accountGeneration
        assertTrue(genB > genA)
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)

        // Queued Account A mutations arriving after Account B sign-in must be rejected.
        assertFalse(repository.markQuickAccessPromptShown(genA))
        assertFalse(repository.setWorkflowTipIndex(3, genA))
        assertFalse(repository.dismissWorkflowTips(genA))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Account B's own mutations with genB succeed.
        assertTrue(repository.markQuickAccessPromptShown(genB))
        assertTrue(repository.setWorkflowTipIndex(2, genB))
        assertTrue(repository.dismissWorkflowTips(genB))
        val expectedB = AccountOnboardingState(
            quickAccessPromptShown = true,
            tipIndex = 2,
            tipsDismissed = true,
        )
        assertEquals(expectedB, repository.accountOnboarding.value)
        assertEquals(expectedB, storedOnboarding)
    }
}
