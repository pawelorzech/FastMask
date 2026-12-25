package com.fastmask.data.session

import android.content.Context
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.JmapSession
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.error.AuthRejectedException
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    private var storedAccountOwner: String? = null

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
        coEvery { accountOwner() } answers { storedAccountOwner }
        coEvery { setAccountOwner(any()) } answers { storedAccountOwner = firstArg() }
        coEvery { startDemo() } answers {
            storedDemo = true
            storedAccountOwner = null
        }
        coEvery { endDemo() } answers {
            storedDemo = false
            storedAccountOwner = null
        }
        every { tutorialCompleted } returns flowOf(false)
        coJustRun { completeTutorial() }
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

    private fun jmapSession(accountId: String) = JmapSession(
        apiUrl = "https://api.fastmail.com/jmap/api/",
        primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to accountId),
        accounts = emptyMap(),
    )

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
    fun `same-account token rotation preserves caches, pins, watch state, widget choice, and generation`() = runTest {
        val accountId = "u12345678"
        val expectedOwner = "account:${accountId.sha256Hex()}"
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession(accountId))
        val repository = repository()

        // Initial sign-in establishes the persisted hashed account owner.
        assertTrue(repository.signIn("fmu1-token-old").isSuccess)
        assertEquals(expectedOwner, storedAccountOwner)
        assertEquals(expectedOwner, repository.accountOwner)
        assertFalse(storedAccountOwner.orEmpty().contains(accountId))

        // Simulate user state accumulated in this account.
        val export = writeExport()
        widgetSetting.setShowAddresses(true)
        val genBefore = repository.accountGeneration

        // Rotate token for the same Fastmail account.
        assertTrue(repository.signIn("fmu1-token-new").isSuccess)

        assertTrue(export.exists())
        verify(exactly = 1) { maskCache.clear() } // only from initial sign-in
        coVerify(exactly = 1) { pinnedMasksStore.clear() }
        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(1, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(1, watchedMaskAlertNotifier.cancelAllCalls)
        assertTrue(widgetSetting.showAddresses.first())
        assertEquals(genBefore, repository.accountGeneration)
        assertEquals(expectedOwner, repository.accountOwner)
        assertEquals(Session.ACCOUNT, repository.session.value)
    }

    @Test
    fun `switching to a different account clears caches, watch state, widget choice, and advances generation`() = runTest {
        val accountA = "u-account-a"
        val accountB = "u-account-b"
        coEvery { jmapApi.getSession("fmu1-token-a") } returns Result.success(jmapSession(accountA))
        coEvery { jmapApi.getSession("fmu1-token-b") } returns Result.success(jmapSession(accountB))
        val repository = repository()

        assertTrue(repository.signIn("fmu1-token-a").isSuccess)
        val export = writeExport()
        widgetSetting.setShowAddresses(true)
        val genBefore = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-token-b").isSuccess)

        assertFalse(export.exists())
        verify(exactly = 2) { maskCache.clear() }
        coVerify(exactly = 2) { pinnedMasksStore.clear() }
        coVerify(exactly = 2) { watchedMasksStore.clear() }
        assertEquals(2, watchedMaskSyncScheduler.cancelCalls)
        assertEquals(2, watchedMaskAlertNotifier.cancelAllCalls)
        assertFalse(widgetSetting.showAddresses.first())
        assertTrue(repository.accountGeneration > genBefore)
        assertEquals("account:${accountB.sha256Hex()}", storedAccountOwner)
        assertEquals("account:${accountB.sha256Hex()}", repository.accountOwner)
    }

    @Test
    fun `legacy install without persisted account owner fails closed and clears caches on sign in`() = runTest {
        hasToken = true
        storedAccountOwner = null
        val accountId = "u-legacy-account"
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession(accountId))
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        assertNull(repository.accountOwner)
        val export = writeExport()
        val genBefore = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-rotated").isSuccess)

        assertFalse(export.exists())
        verify(exactly = 1) { maskCache.clear() }
        coVerify(exactly = 1) { pinnedMasksStore.clear() }
        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertFalse(widgetSetting.showAddresses.first())
        assertTrue(repository.accountGeneration > genBefore)
        assertEquals("account:${accountId.sha256Hex()}", repository.accountOwner)
    }

    @Test
    fun `unreadable account owner preference fails closed and clears caches on sign in`() = runTest {
        hasToken = true
        coEvery { store.accountOwner() } throws java.io.IOException("corrupt prefs")
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession("u-account-a"))
        val repository = repository()
        val export = writeExport()

        assertTrue(repository.signIn("fmu1-rotated").isSuccess)

        assertFalse(export.exists())
        verify(exactly = 1) { maskCache.clear() }
        coVerify(exactly = 1) { pinnedMasksStore.clear() }
        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertFalse(widgetSetting.showAddresses.first())
    }

    @Test
    fun `explicit sign out clears persisted account owner so re-signing into same account starts clean`() = runTest {
        val accountId = "u-account-a"
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession(accountId))
        val repository = repository()

        assertTrue(repository.signIn("fmu1-token-1").isSuccess)
        assertNotNull(storedAccountOwner)

        repository.signOut()
        assertNull(storedAccountOwner)
        assertNull(repository.accountOwner)

        val export = writeExport()
        widgetSetting.setShowAddresses(true)
        val genAfterSignOut = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-token-2").isSuccess)

        assertFalse(export.exists())
        assertFalse(widgetSetting.showAddresses.first())
        assertTrue(repository.accountGeneration > genAfterSignOut)
    }

    @Test
    fun `demo to account sign in clears caches and does not treat demo as same account`() = runTest {
        val accountId = "u-account-a"
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession(accountId))
        val repository = repository()

        assertTrue(repository.signIn("fmu1-token-1").isSuccess)
        repository.enterDemo()
        assertNull(storedAccountOwner)
        assertNull(repository.accountOwner)

        // Even if a stale owner somehow existed while in demo mode, leaving demo must still clear.
        storedAccountOwner = "account:${accountId.sha256Hex()}"
        val export = writeExport()
        widgetSetting.setShowAddresses(true)
        val genBefore = repository.accountGeneration

        assertTrue(repository.signIn("fmu1-token-2").isSuccess)

        assertFalse(export.exists())
        assertFalse(widgetSetting.showAddresses.first())
        assertTrue(repository.accountGeneration > genBefore)
        assertEquals("account:${accountId.sha256Hex()}", repository.accountOwner)
    }

    @Test
    fun `keystore invalidation preserves caches on same-account re-sign-in and wipes on another account`() = runTest {
        val accountA = "u-account-a"
        val accountB = "u-account-b"
        storedAccountOwner = "account:${accountA.sha256Hex()}"
        hasToken = false // TokenStorage lost due to keystore invalidation without signOut()
        coEvery { jmapApi.getSession("fmu1-a-new") } returns Result.success(jmapSession(accountA))
        coEvery { jmapApi.getSession("fmu1-b-new") } returns Result.success(jmapSession(accountB))

        val repoSame = repository()
        assertEquals(Session.SIGNED_OUT, repoSame.current())
        val exportSame = writeExport()
        widgetSetting.setShowAddresses(true)
        val genSameBefore = repoSame.accountGeneration

        assertTrue(repoSame.signIn("fmu1-a-new").isSuccess)
        assertTrue(exportSame.exists())
        assertTrue(widgetSetting.showAddresses.first())
        assertEquals(genSameBefore, repoSame.accountGeneration)
        verify(exactly = 0) { maskCache.clear() }
        coVerify(exactly = 0) { pinnedMasksStore.clear() }
        coVerify(exactly = 0) { watchedMasksStore.clear() }

        // Now simulate keystore invalidation followed by signing into a different account.
        hasToken = false
        val repoOther = repository()
        assertEquals(Session.SIGNED_OUT, repoOther.current())
        val exportOther = writeExport()
        widgetSetting.setShowAddresses(true)

        assertTrue(repoOther.signIn("fmu1-b-new").isSuccess)
        assertFalse(exportOther.exists())
        assertFalse(widgetSetting.showAddresses.first())
        verify(exactly = 1) { maskCache.clear() }
        coVerify(exactly = 1) { pinnedMasksStore.clear() }
        coVerify(exactly = 1) { watchedMasksStore.clear() }
    }

    @Test
    fun `cold start loads persisted accountOwner for signed-in account`() = runTest {
        hasToken = true
        storedAccountOwner = "account:${"u-account-a".sha256Hex()}"
        val repository = repository()

        assertEquals(Session.ACCOUNT, repository.current())
        assertEquals(storedAccountOwner, repository.accountOwner)
    }
}
