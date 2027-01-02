package com.fastmask.data.session

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.JmapSession
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.data.api.MaskedEmailGetResponse
import com.fastmask.data.local.AesGcmEnvelopeCipher
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.LegacyCacheReader
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.data.repository.PinnedMasksRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.domain.error.AuthRejectedException
import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.WatchInterval
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.domain.repository.QuickMaskNotificationCleaner
import com.fastmask.domain.review.ReviewTrigger
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator

class SessionRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private var storedToken: String? = null
    private var hasToken: Boolean
        get() = storedToken != null
        set(value) {
            storedToken = if (value) storedToken ?: "fmu1-existing-token" else null
        }
    private var storedDemo = false
    private var storedAccountBinding: AccountOwnerBinding? = null
    private var storedOnboardingOwner: String? = null
    private var storedOnboarding = AccountOnboardingState()

    private val tokenStorage = mockk<TokenStorage> {
        every { hasToken() } answers { storedToken != null }
        every { getToken() } answers { storedToken }
        every { saveToken(any()) } answers { storedToken = firstArg() }
        every { clearToken() } answers { storedToken = null }
    }
    private val jmapApi = mockk<JmapApi> {
        justRun { clearSession() }
        coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
    }
    private val store = mockk<SessionStore> {
        coEvery { isDemo() } answers { storedDemo }
        coEvery { accountBinding() } answers { storedAccountBinding }
        coEvery { setAccountBinding(any()) } answers { storedAccountBinding = firstArg() }
        coEvery { startDemo() } answers {
            storedDemo = true
            storedAccountBinding = null
            storedOnboardingOwner = null
            storedOnboarding = AccountOnboardingState()
        }
        coEvery { endDemo() } answers {
            storedDemo = false
            storedAccountBinding = null
            storedOnboardingOwner = null
            storedOnboarding = AccountOnboardingState()
        }
        coEvery { completeSignIn(any(), any()) } answers {
            storedDemo = false
            storedAccountBinding = firstArg()
            if (secondArg<Boolean>()) {
                storedOnboardingOwner = null
                storedOnboarding = AccountOnboardingState()
            }
        }
        every { tutorialCompleted } returns flowOf(false)
        coJustRun { completeTutorial() }
        every { accountOnboarding(any()) } answers {
            val owner = firstArg<String?>()
            val state = if (!owner.isNullOrBlank() && storedOnboardingOwner == owner) {
                storedOnboarding
            } else {
                AccountOnboardingState()
            }
            flowOf(state)
        }
        coEvery { readAccountOnboarding(any()) } answers {
            val owner = firstArg<String?>()
            if (!owner.isNullOrBlank() && storedOnboardingOwner == owner) {
                storedOnboarding
            } else {
                AccountOnboardingState()
            }
        }
        coEvery { markQuickAccessPromptShown(any()) } answers {
            val owner = firstArg<String>()
            val base = if (storedOnboardingOwner == owner) storedOnboarding else AccountOnboardingState()
            storedOnboardingOwner = owner
            storedOnboarding = base.copy(quickAccessPromptShown = true)
        }
        coEvery { recordQuickAccessPromptForegroundImpression(any()) } answers {
            val owner = firstArg<String>()
            val base = if (storedOnboardingOwner == owner) storedOnboarding else AccountOnboardingState()
            val next = (base.quickAccessPromptImpressions + 1)
                .coerceAtMost(AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS)
            storedOnboardingOwner = owner
            storedOnboarding = base.copy(
                quickAccessPromptImpressions = next,
                quickAccessPromptShown = base.quickAccessPromptShown ||
                    next >= AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS,
            )
        }
        coEvery { dismissHygieneBanner(any(), any(), any()) } answers {
            val owner = firstArg<String>()
            val count = secondArg<Int>().coerceAtLeast(0)
            val atMillis = thirdArg<Long>()
            val base = if (storedOnboardingOwner == owner) storedOnboarding else AccountOnboardingState()
            storedOnboardingOwner = owner
            storedOnboarding = base.copy(
                hygieneBannerDismissedCount = count,
                hygieneBannerDismissedAtMillis = atMillis,
            )
        }
        coEvery { resetAccountOnboarding() } answers {
            storedOnboardingOwner = null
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

    private fun jmapSession(accountId: String) = JmapSession(
        apiUrl = "https://api.fastmail.com/jmap/api/",
        primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to accountId),
        accounts = emptyMap(),
    )

    private val quickMaskNotificationCleaner = mockk<QuickMaskNotificationCleaner>(relaxed = true)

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
        quickMaskNotificationCleaner = quickMaskNotificationCleaner,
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

        // Initial sign-in establishes the persisted hashed account owner bound to the old token.
        assertTrue(repository.signIn("fmu1-token-old").isSuccess)
        assertEquals(
            AccountOwnerBinding(expectedOwner, "fmu1-token-old".sha256Hex()),
            storedAccountBinding,
        )
        assertEquals(expectedOwner, repository.accountOwner)
        assertEquals(expectedOwner, repository.accountOwnerFor("fmu1-token-old"))
        assertNull(repository.accountOwnerFor("fmu1-token-new"))
        assertFalse(storedAccountBinding?.owner.orEmpty().contains(accountId))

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
        assertEquals(
            AccountOwnerBinding(expectedOwner, "fmu1-token-new".sha256Hex()),
            storedAccountBinding,
        )
        assertEquals(expectedOwner, repository.accountOwner)
        assertEquals(expectedOwner, repository.accountOwnerFor("fmu1-token-new"))
        assertNull(repository.accountOwnerFor("fmu1-token-old"))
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
        assertEquals(
            AccountOwnerBinding("account:${accountB.sha256Hex()}", "fmu1-token-b".sha256Hex()),
            storedAccountBinding,
        )
        assertEquals("account:${accountB.sha256Hex()}", repository.accountOwner)
    }

    @Test
    fun `switching accounts invalidates previous persisted owner before saving new token`() = runTest {
        val accountA = "u-account-a"
        val accountB = "u-account-b"
        coEvery { jmapApi.getSession("fmu1-token-a") } returns Result.success(jmapSession(accountA))
        coEvery { jmapApi.getSession("fmu1-token-b") } returns Result.success(jmapSession(accountB))
        val repository = repository()
        assertTrue(repository.signIn("fmu1-token-a").isSuccess)

        val order = mutableListOf<String>()
        coEvery { store.setAccountBinding(any()) } answers {
            val binding = firstArg<AccountOwnerBinding?>()
            order += if (binding == null) "invalidateOwner" else "saveNewOwner"
            storedAccountBinding = binding
        }
        every { tokenStorage.saveToken(any()) } answers {
            order += "saveToken"
            storedToken = firstArg()
        }
        every { maskCache.clear() } answers {
            order += "clearCache"
        }
        coEvery { store.completeSignIn(any(), any()) } answers {
            order += "completeSignIn"
            storedDemo = false
            storedAccountBinding = firstArg()
        }

        assertTrue(repository.signIn("fmu1-token-b").isSuccess)

        assertEquals(
            listOf("invalidateOwner", "saveToken", "clearCache", "completeSignIn"),
            order,
        )
    }

    @Test
    fun `a failed token save for another account keeps the previous owner binding`() = runTest {
        coEvery { jmapApi.getSession("fmu1-token-a") } returns Result.success(jmapSession("u-account-a"))
        coEvery { jmapApi.getSession("fmu1-token-b") } returns Result.success(jmapSession("u-account-b"))
        val repository = repository()
        assertTrue(repository.signIn("fmu1-token-a").isSuccess)
        val bound = storedAccountBinding
        every { tokenStorage.saveToken("fmu1-token-b") } throws java.io.IOException("keystore")

        assertTrue(repository.signIn("fmu1-token-b").isFailure)

        assertEquals(bound, storedAccountBinding)
        assertEquals(bound?.owner, repository.accountOwnerFor("fmu1-token-a"))
    }

    @Test
    fun `an interrupted same-account re-auth keeps the owner for the new token`() = runTest {
        coEvery { jmapApi.getSession(any()) } returns Result.success(jmapSession("u-account-a"))
        val first = repository()
        assertTrue(first.signIn("fmu1-token-old").isSuccess)
        val owner = first.accountOwner
        coEvery { store.completeSignIn(any(), any()) } throws java.io.IOException("killed")

        assertTrue(first.signIn("fmu1-token-new").isFailure)
        assertEquals(owner, first.accountOwnerFor("fmu1-token-new"))

        val restarted = repository()
        assertEquals(Session.ACCOUNT, restarted.current())
        assertEquals(owner, restarted.accountOwnerFor("fmu1-token-new"))
    }

    @Test
    fun `failing to invalidate previous owner aborts before saving new token`() = runTest {
        val accountA = "u-account-a"
        val accountB = "u-account-b"
        coEvery { jmapApi.getSession("fmu1-token-a") } returns Result.success(jmapSession(accountA))
        coEvery { jmapApi.getSession("fmu1-token-b") } returns Result.success(jmapSession(accountB))
        val repository = repository()
        assertTrue(repository.signIn("fmu1-token-a").isSuccess)

        coEvery { store.setAccountBinding(null) } throws java.io.IOException("disk full")

        assertTrue(repository.signIn("fmu1-token-b").isFailure)
        assertEquals("fmu1-token-a", storedToken)
        assertEquals(
            AccountOwnerBinding("account:${accountA.sha256Hex()}", "fmu1-token-a".sha256Hex()),
            storedAccountBinding,
        )
    }

    @Test
    fun `legacy install without persisted account owner fails closed and clears caches on sign in`() = runTest {
        hasToken = true
        storedAccountBinding = null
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
        coEvery { store.accountBinding() } throws java.io.IOException("corrupt prefs")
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
        assertNotNull(storedAccountBinding)

        repository.signOut()
        assertNull(storedAccountBinding)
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
        assertNull(storedAccountBinding)
        assertNull(repository.accountOwner)

        // Even if a stale binding somehow existed while in demo mode, leaving demo must still clear.
        storedAccountBinding = AccountOwnerBinding("account:${accountId.sha256Hex()}", "fmu1-token-1".sha256Hex())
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
    fun `missing token fails closed on sign in even when a stale binding exists`() = runTest {
        val accountA = "u-account-a"
        storedAccountBinding = AccountOwnerBinding("account:${accountA.sha256Hex()}", "fmu1-old".sha256Hex())
        storedToken = null // Token missing (e.g. keystore invalidation or interrupted sign-out)
        coEvery { jmapApi.getSession("fmu1-a-new") } returns Result.success(jmapSession(accountA))

        val repo = repository()
        assertEquals(Session.SIGNED_OUT, repo.current())
        assertNull(repo.accountOwner)
        val export = writeExport()
        widgetSetting.setShowAddresses(true)
        val genBefore = repo.accountGeneration

        assertTrue(repo.signIn("fmu1-a-new").isSuccess)
        assertFalse(export.exists())
        assertFalse(widgetSetting.showAddresses.first())
        assertTrue(repo.accountGeneration > genBefore)
        verify(exactly = 1) { maskCache.clear() }
        coVerify(exactly = 1) { pinnedMasksStore.clear() }
        coVerify(exactly = 1) { watchedMasksStore.clear() }
        assertEquals(
            AccountOwnerBinding("account:${accountA.sha256Hex()}", "fmu1-a-new".sha256Hex()),
            storedAccountBinding,
        )
    }

    @Test
    fun `cold start loads persisted accountOwner only when token fingerprint matches and fails closed on mismatch`() = runTest {
        storedToken = "fmu1-token-a"
        val expectedOwner = "account:${"u-account-a".sha256Hex()}"
        storedAccountBinding = AccountOwnerBinding(expectedOwner, "fmu1-token-a".sha256Hex())

        val matchingRepo = repository()
        assertEquals(Session.ACCOUNT, matchingRepo.current())
        assertEquals(expectedOwner, matchingRepo.accountOwner)
        assertEquals(expectedOwner, matchingRepo.accountOwnerFor("fmu1-token-a"))
        assertNull(matchingRepo.accountOwnerFor("fmu1-token-b"))

        // If the persisted token belongs to B while the stored binding still references A's token,
        // cold start must fail closed and drop the mismatched owner.
        storedToken = "fmu1-token-b"
        val mismatchedRepo = repository()
        assertEquals(Session.ACCOUNT, mismatchedRepo.current())
        assertNull(mismatchedRepo.accountOwner)
        assertNull(mismatchedRepo.accountOwnerFor("fmu1-token-b"))
    }

    @Test
    fun `SessionStore fails closed when only account_owner is persisted without token fingerprint`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-session-partial"), "settings.preferences_pb") },
        )
        val realSessionStore = SessionStore(dataStore)

        // Simulate legacy or partial preferences containing only account_owner.
        dataStore.edit { prefs ->
            prefs[stringPreferencesKey("account_owner")] = "account:orphan"
        }
        assertNull(realSessionStore.accountBinding())

        // Atomic write persists both and reads back cleanly.
        val binding = AccountOwnerBinding("account:owner-a", "fmu1-a".sha256Hex())
        realSessionStore.setAccountBinding(binding)
        assertEquals(binding, realSessionStore.accountBinding())

        // endDemo clears both atomically.
        realSessionStore.endDemo()
        assertNull(realSessionStore.accountBinding())
    }

    @Test
    fun `interrupted account switch or cache-clear failure isolates A's offline masks, pins, and watches from B on cold offline restart`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val sessionDataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { File(temp.newFolder("ds-session-crash"), "settings.preferences_pb") },
            )
            val pinnedDataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { File(temp.newFolder("ds-pinned-crash"), "pinned.preferences_pb") },
            )
            val watchedDataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { File(temp.newFolder("ds-watched-crash"), "watched.preferences_pb") },
            )
            val realSessionStore = SessionStore(sessionDataStore)
            val realPinnedStore = PinnedMasksStore(pinnedDataStore)
            val realWatchedStore = WatchedMasksStore(watchedDataStore)

            val cacheDir = temp.newFolder("mask-cache-crash")
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val crypto = AesGcmEnvelopeCipher(keyProvider = { key })
            val noLegacy = object : LegacyCacheReader {
                override fun readBytes(file: File): ByteArray =
                    throw GeneralSecurityException("no legacy file")
            }
            fun newMaskCache() = MaskedEmailCache(
                filesDirProvider = { cacheDir },
                appScope = appScope,
                ioDispatcher = dispatcher,
                crypto = crypto,
                legacyReader = noLegacy,
            )

            var currentToken: String? = null
            val sharedTokenStorage = mockk<TokenStorage> {
                every { hasToken() } answers { currentToken != null }
                every { getToken() } answers { currentToken }
                every { saveToken(any()) } answers { currentToken = firstArg() }
                every { clearToken() } answers { currentToken = null }
            }

            val accountA = "u-account-a"
            val accountB = "u-account-b"
            val tokenA = "fmu1-account-a-token"
            val tokenB = "fmu1-account-b-token"
            val api = mockk<JmapApi> {
                justRun { clearSession() }
                coEvery { getSession(tokenA) } returns Result.success(jmapSession(accountA))
                coEvery { getSession(tokenB) } returns Result.success(jmapSession(accountB))
                coEvery { getMaskedEmailsWithState(tokenA) } returns Result.success(
                    MaskedEmailGetResponse(
                        state = "s1",
                        list = listOf(
                            MaskedEmailDto(
                                id = "mask-a1",
                                email = "secret-a@fastmail.com",
                                state = EmailState.ENABLED,
                            ),
                        ),
                    ),
                )
            }

            // Fail exportCache.clear() during the B switch to simulate a cache-clear exception
            // right after tokenStorage.saveToken(tokenB), leaving A's maskCache, pins, and watches on disk.
            var failExportClear = false
            val throwingExportCache = mockk<ExportCache> {
                every { clear() } answers {
                    if (failExportClear) throw IllegalStateException("simulated cache-clear crash")
                }
            }

            val initialCache = newMaskCache()
            val initialSessionRepo = SessionRepositoryImpl(
                tokenStorage = sharedTokenStorage,
                jmapApi = api,
                store = realSessionStore,
                demoRepository = demoRepository,
                exportCache = throwingExportCache,
                maskCache = initialCache,
                pinnedMasksStore = realPinnedStore,
                watchedMasksStore = realWatchedStore,
                watchedMaskSyncScheduler = watchedMaskSyncScheduler,
                watchedMaskAlertNotifier = watchedMaskAlertNotifier,
                widgetSetting = widgetSetting,
                ioDispatcher = dispatcher,
            )
            val initialMasksRepo = MaskedEmailRepositoryImpl(
                jmapApi = api,
                tokenStorage = sharedTokenStorage,
                cache = initialCache,
                ioDispatcher = dispatcher,
                appScope = appScope,
                reviewTrigger = object : ReviewTrigger {
                    override suspend fun onMaskCreated() = Unit
                },
                sessionRepository = initialSessionRepo,
            )
            val initialPinsRepo = PinnedMasksRepositoryImpl(
                store = realPinnedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = initialSessionRepo,
                ioDispatcher = dispatcher,
            )
            val initialWatchesRepo = WatchedMasksRepositoryImpl(
                store = realWatchedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = initialSessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = watchedMaskSyncScheduler,
                ioDispatcher = dispatcher,
            )

            // 1. Sign in as A and populate offline masks, pins, watches, and onboarding under A's stable owner.
            assertTrue(initialSessionRepo.signIn(tokenA).isSuccess)
            val genA = initialSessionRepo.accountGeneration
            assertTrue(initialSessionRepo.markQuickAccessPromptShown(genA))
            assertTrue(initialSessionRepo.recordQuickAccessPromptForegroundImpression(genA))
            assertTrue(initialMasksRepo.getMaskedEmails().isSuccess)
            initialCache.awaitPendingWrites()
            assertTrue(initialPinsRepo.togglePinned("mask-a1"))
            assertTrue(initialWatchesRepo.toggleWatched("mask-a1", lastMessageAt = null))

            assertEquals(listOf("mask-a1"), initialMasksRepo.cachedMaskedEmails()?.masks?.map { it.id })
            assertEquals(setOf("mask-a1"), initialPinsRepo.pinnedIds.first())
            assertEquals(setOf("mask-a1"), initialWatchesRepo.watchedIds.first())

            // 2. Switch to B; cache-clear throws right after saveToken(tokenB), leaving A's files on disk.
            failExportClear = true
            assertTrue(initialSessionRepo.signIn(tokenB).isFailure)
            assertEquals(tokenB, currentToken)

            // Even before a restart, B must not read A's offline data.
            assertNull(initialSessionRepo.accountOwner)
            assertNull(initialMasksRepo.cachedMaskedEmails())
            assertEquals(emptySet<String>(), initialPinsRepo.pinnedIds.first())
            assertEquals(emptyMap<String, Long>(), initialWatchesRepo.watchedWatermarks.first())

            // 3. Simulate a cold, offline restart (brand-new repositories, offline JmapApi).
            val offlineApi = mockk<JmapApi> {
                coEvery { getSession(any()) } returns Result.failure(java.io.IOException("offline"))
                coEvery { getMaskedEmailsWithState(any()) } returns Result.failure(java.io.IOException("offline"))
            }
            val restartedCache = newMaskCache()
            val restartedSessionRepo = SessionRepositoryImpl(
                tokenStorage = sharedTokenStorage,
                jmapApi = offlineApi,
                store = realSessionStore,
                demoRepository = demoRepository,
                exportCache = exportCache,
                maskCache = restartedCache,
                pinnedMasksStore = realPinnedStore,
                watchedMasksStore = realWatchedStore,
                watchedMaskSyncScheduler = watchedMaskSyncScheduler,
                watchedMaskAlertNotifier = watchedMaskAlertNotifier,
                widgetSetting = widgetSetting,
                ioDispatcher = dispatcher,
            )
            val restartedMasksRepo = MaskedEmailRepositoryImpl(
                jmapApi = offlineApi,
                tokenStorage = sharedTokenStorage,
                cache = restartedCache,
                ioDispatcher = dispatcher,
                appScope = appScope,
                reviewTrigger = object : ReviewTrigger {
                    override suspend fun onMaskCreated() = Unit
                },
                sessionRepository = restartedSessionRepo,
            )
            val restartedPinsRepo = PinnedMasksRepositoryImpl(
                store = realPinnedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = restartedSessionRepo,
                ioDispatcher = dispatcher,
            )
            val restartedWatchesRepo = WatchedMasksRepositoryImpl(
                store = realWatchedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = restartedSessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = watchedMaskSyncScheduler,
                ioDispatcher = dispatcher,
            )

            assertEquals(Session.ACCOUNT, restartedSessionRepo.current())
            assertNull(restartedSessionRepo.accountOwner)
            assertNull(restartedSessionRepo.accountOwnerFor(tokenB))
            assertEquals(AccountOnboardingState(), restartedSessionRepo.accountOnboarding.value)
            assertNull(restartedMasksRepo.cachedMaskedEmails())
            assertEquals(emptySet<String>(), restartedPinsRepo.pinnedIds.first())
            assertEquals(emptyMap<String, Long>(), restartedWatchesRepo.watchedWatermarks.first())

            // 4. Even if a crash had somehow left A's persisted binding on disk alongside B's token,
            // the token-fingerprint check on cold offline restart still isolates B from A's data.
            realSessionStore.setAccountBinding(
                AccountOwnerBinding("account:${accountA.sha256Hex()}", tokenA.sha256Hex()),
            )
            val mismatchRestartSessionRepo = SessionRepositoryImpl(
                tokenStorage = sharedTokenStorage,
                jmapApi = offlineApi,
                store = realSessionStore,
                demoRepository = demoRepository,
                exportCache = exportCache,
                maskCache = newMaskCache(),
                pinnedMasksStore = realPinnedStore,
                watchedMasksStore = realWatchedStore,
                watchedMaskSyncScheduler = watchedMaskSyncScheduler,
                watchedMaskAlertNotifier = watchedMaskAlertNotifier,
                widgetSetting = widgetSetting,
                ioDispatcher = dispatcher,
            )
            val mismatchMasksRepo = MaskedEmailRepositoryImpl(
                jmapApi = offlineApi,
                tokenStorage = sharedTokenStorage,
                cache = newMaskCache(),
                ioDispatcher = dispatcher,
                appScope = appScope,
                reviewTrigger = object : ReviewTrigger {
                    override suspend fun onMaskCreated() = Unit
                },
                sessionRepository = mismatchRestartSessionRepo,
            )
            val mismatchPinsRepo = PinnedMasksRepositoryImpl(
                store = realPinnedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = mismatchRestartSessionRepo,
                ioDispatcher = dispatcher,
            )
            val mismatchWatchesRepo = WatchedMasksRepositoryImpl(
                store = realWatchedStore,
                tokenStorage = sharedTokenStorage,
                sessionRepository = mismatchRestartSessionRepo,
                watchSettings = FakeWatchSettings(WatchInterval.THIRTY_MINUTES),
                syncScheduler = watchedMaskSyncScheduler,
                ioDispatcher = dispatcher,
            )

            assertEquals(Session.ACCOUNT, mismatchRestartSessionRepo.current())
            assertNull(mismatchRestartSessionRepo.accountOwner)
            assertNull(mismatchRestartSessionRepo.accountOwnerFor(tokenB))
            assertEquals(AccountOnboardingState(), mismatchRestartSessionRepo.accountOnboarding.value)
            assertNull(mismatchMasksRepo.cachedMaskedEmails())
            assertEquals(emptySet<String>(), mismatchPinsRepo.pinnedIds.first())
            assertEquals(emptyMap<String, Long>(), mismatchWatchesRepo.watchedWatermarks.first())
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun `loads persisted account onboarding state when signed in`() = runTest {
        hasToken = true
        storedOnboardingOwner = "fmu1-existing-token".sha256Hex()
        storedOnboarding = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )
        val repository = repository()

        assertEquals(Session.ACCOUNT, repository.current())
        assertEquals(storedOnboarding, repository.accountOnboarding.value)
    }

    @Test
    fun `updates persist account onboarding state and demo entry or sign out resets it`() = runTest {
        hasToken = true
        val repository = repository()
        assertEquals(Session.ACCOUNT, repository.current())
        val genA = repository.accountGeneration

        assertTrue(repository.markQuickAccessPromptShown(genA))
        assertTrue(repository.recordQuickAccessPromptForegroundImpression(genA))

        val expected = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )
        assertEquals(expected, repository.accountOnboarding.value)
        assertEquals(expected, storedOnboarding)

        // Entering demo resets both in-memory and persisted onboarding flags.
        repository.enterDemo()
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Re-entering an account starts with clean onboarding state.
        assertTrue(repository.signIn("fmu1-account-a").isSuccess)
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        val genReentered = repository.accountGeneration
        assertTrue(repository.markQuickAccessPromptShown(genReentered))

        // Explicit sign-out also resets onboarding flags.
        repository.signOut()
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)
    }

    @Test
    fun `cross-account sign-in resets persisted and in-memory onboarding state`() = runTest {
        val tokenA = "fmu1-account-a"
        val tokenB = "fmu1-account-b"
        coEvery { jmapApi.getSession(tokenA) } returns Result.success(jmapSession("account-a"))
        coEvery { jmapApi.getSession(tokenB) } returns Result.success(jmapSession("account-b"))

        val repository = repository()
        assertTrue(repository.signIn(tokenA).isSuccess)
        val genA = repository.accountGeneration

        assertTrue(repository.markQuickAccessPromptShown(genA))
        assertTrue(repository.recordQuickAccessPromptForegroundImpression(genA))
        val expectedA = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )
        assertEquals(expectedA, repository.accountOnboarding.value)
        assertEquals(expectedA, storedOnboarding)

        // Direct cross-account sign-in into Account B must reset onboarding state.
        assertTrue(repository.signIn(tokenB).isSuccess)
        assertTrue(repository.accountGeneration > genA)
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)
    }

    @Test
    fun `same-account token rotation preserves persisted and in-memory onboarding state`() = runTest {
        val tokenA1 = "fmu1-account-a-1"
        val tokenA2 = "fmu1-account-a-2"
        coEvery { jmapApi.getSession(tokenA1) } returns Result.success(jmapSession("account-a"))
        coEvery { jmapApi.getSession(tokenA2) } returns Result.success(jmapSession("account-a"))

        val repository = repository()
        assertTrue(repository.signIn(tokenA1).isSuccess)
        val genA = repository.accountGeneration

        assertTrue(repository.markQuickAccessPromptShown(genA))
        assertTrue(repository.recordQuickAccessPromptForegroundImpression(genA))
        val expected = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )
        assertEquals(expected, repository.accountOnboarding.value)
        assertEquals(expected, storedOnboarding)

        // Rotating token for the same account preserves onboarding state.
        assertTrue(repository.signIn(tokenA2).isSuccess)
        assertEquals(genA, repository.accountGeneration)
        assertEquals(expected, repository.accountOnboarding.value)
        assertEquals(expected, storedOnboarding)

        // Rotating token on a fresh repository (before current() loads state) also reloads it.
        val freshRepository = repository()
        assertTrue(freshRepository.signIn(tokenA1).isSuccess)
        assertEquals(expected, freshRepository.accountOnboarding.value)
        assertEquals(expected, storedOnboarding)
    }

    @Test
    fun `failed resetAccountOnboarding keeps B clean across restart and subsequent B writes do not merge A fields`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-onboarding-restart"), "settings.preferences_pb") },
        )
        val realStore = SessionStore(dataStore)
        val spyingStore = spyk(realStore)

        val tokenA = "fmu1-account-a"
        val tokenB = "fmu1-account-b"
        coEvery { jmapApi.getSession(tokenA) } returns Result.success(jmapSession("account-a"))
        coEvery { jmapApi.getSession(tokenB) } returns Result.success(jmapSession("account-b"))

        fun repoWith(sessionStore: SessionStore) = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = demoRepository,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedMasksStore,
            watchedMasksStore = watchedMasksStore,
            watchedMaskSyncScheduler = watchedMaskSyncScheduler,
            watchedMaskAlertNotifier = watchedMaskAlertNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = dispatcher,
        )

        val repo = repoWith(spyingStore)
        assertTrue(repo.signIn(tokenA).isSuccess)
        val genA = repo.accountGeneration
        assertTrue(repo.markQuickAccessPromptShown(genA))
        assertTrue(repo.recordQuickAccessPromptForegroundImpression(genA))
        val staleA = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )
        assertEquals(staleA, repo.accountOnboarding.value)

        // Simulate resetAccountOnboarding() failing with IOException during A -> B switch.
        coEvery { spyingStore.resetAccountOnboarding() } throws java.io.IOException("disk full")

        assertTrue(repo.signIn(tokenB).isSuccess)
        assertEquals(AccountOnboardingState(), repo.accountOnboarding.value)

        // Restarting into B must still observe clean defaults (both via atomic reset and owner binding).
        val restartedB = repoWith(realStore)
        assertEquals(Session.ACCOUNT, restartedB.current())
        assertEquals(AccountOnboardingState(), restartedB.accountOnboarding.value)

        // Even if stale A onboarding records remained on disk under A's owner, B restart and writes stay isolated.
        val ownerA = "account:${"account-a".sha256Hex()}"
        realStore.markQuickAccessPromptShown(ownerA)
        realStore.recordQuickAccessPromptForegroundImpression(ownerA)

        val restartedWithStaleA = repoWith(realStore)
        assertEquals(Session.ACCOUNT, restartedWithStaleA.current())
        assertEquals(AccountOnboardingState(), restartedWithStaleA.accountOnboarding.value)

        // Subsequent B write must not merge stale A fields (quickAccessPromptImpressions=1).
        val genB = restartedWithStaleA.accountGeneration
        assertTrue(restartedWithStaleA.markQuickAccessPromptShown(genB))
        val expectedB = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 0,
        )
        assertEquals(expectedB, restartedWithStaleA.accountOnboarding.value)

        val restartedAfterBWrite = repoWith(realStore)
        assertEquals(Session.ACCOUNT, restartedAfterBWrite.current())
        assertEquals(expectedB, restartedAfterBWrite.accountOnboarding.value)
    }

    @Test
    fun `failed resetAccountOnboarding keeps B clean across same-account token rotation and subsequent B writes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-onboarding-rotation"), "settings.preferences_pb") },
        )
        val realStore = SessionStore(dataStore)
        val spyingStore = spyk(realStore)

        val tokenA = "fmu1-account-a"
        val tokenB1 = "fmu1-account-b-1"
        val tokenB2 = "fmu1-account-b-2"
        val tokenB3 = "fmu1-account-b-3"
        coEvery { jmapApi.getSession(tokenA) } returns Result.success(jmapSession("account-a"))
        coEvery { jmapApi.getSession(tokenB1) } returns Result.success(jmapSession("account-b"))
        coEvery { jmapApi.getSession(tokenB2) } returns Result.success(jmapSession("account-b"))
        coEvery { jmapApi.getSession(tokenB3) } returns Result.success(jmapSession("account-b"))

        fun repoWith(sessionStore: SessionStore) = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = demoRepository,
            exportCache = exportCache,
            maskCache = maskCache,
            pinnedMasksStore = pinnedMasksStore,
            watchedMasksStore = watchedMasksStore,
            watchedMaskSyncScheduler = watchedMaskSyncScheduler,
            watchedMaskAlertNotifier = watchedMaskAlertNotifier,
            widgetSetting = widgetSetting,
            ioDispatcher = dispatcher,
        )

        val repo = repoWith(spyingStore)
        assertTrue(repo.signIn(tokenA).isSuccess)
        val genA = repo.accountGeneration
        assertTrue(repo.markQuickAccessPromptShown(genA))
        assertTrue(repo.recordQuickAccessPromptForegroundImpression(genA))

        // Simulate resetAccountOnboarding() failing during A -> B switch.
        coEvery { spyingStore.resetAccountOnboarding() } throws java.io.IOException("disk full")
        assertTrue(repo.signIn(tokenB1).isSuccess)
        assertEquals(AccountOnboardingState(), repo.accountOnboarding.value)

        // Same-account token rotation for B must keep clean defaults.
        val genB = repo.accountGeneration
        assertTrue(repo.signIn(tokenB2).isSuccess)
        assertEquals(genB, repo.accountGeneration)
        assertEquals(AccountOnboardingState(), repo.accountOnboarding.value)

        // Even if stale A onboarding records remained on disk under A's owner, rotating B must still stay clean
        // and subsequent B writes must not merge stale A fields.
        val ownerA = "account:${"account-a".sha256Hex()}"
        realStore.markQuickAccessPromptShown(ownerA)
        realStore.recordQuickAccessPromptForegroundImpression(ownerA)

        val freshRepo = repoWith(realStore)
        assertTrue(freshRepo.signIn(tokenB3).isSuccess)
        assertEquals(AccountOnboardingState(), freshRepo.accountOnboarding.value)

        val genRotatedB = freshRepo.accountGeneration
        assertTrue(freshRepo.recordQuickAccessPromptForegroundImpression(genRotatedB))
        val expectedB = AccountOnboardingState(
            quickAccessPromptShown = false,
            quickAccessPromptImpressions = 1,
        )
        assertEquals(expectedB, freshRepo.accountOnboarding.value)

        // Rotating B again reloads only B's persisted field without merging A's flags.
        assertTrue(freshRepo.signIn(tokenB2).isSuccess)
        assertEquals(expectedB, freshRepo.accountOnboarding.value)

        // enterDemo with failing resetAccountOnboarding still clears persisted onboarding via startDemo().
        val demoRepo = repoWith(spyingStore)
        assertEquals(Session.ACCOUNT, demoRepo.current())
        assertEquals(expectedB, demoRepo.accountOnboarding.value)
        demoRepo.enterDemo()
        assertEquals(AccountOnboardingState(), demoRepo.accountOnboarding.value)
        assertTrue(demoRepo.signIn(tokenB1).isSuccess)
        assertEquals(AccountOnboardingState(), demoRepo.accountOnboarding.value)
    }

    @Test
    fun `rejects onboarding mutations while signed out or in demo mode`() = runTest {
        val repository = repository()
        assertEquals(Session.SIGNED_OUT, repository.current())
        val signedOutGen = repository.accountGeneration

        assertFalse(repository.markQuickAccessPromptShown(signedOutGen))
        assertFalse(repository.recordQuickAccessPromptForegroundImpression(signedOutGen))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        repository.enterDemo()
        val demoGen = repository.accountGeneration
        assertFalse(repository.markQuickAccessPromptShown(demoGen))
        assertFalse(repository.recordQuickAccessPromptForegroundImpression(demoGen))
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
        assertFalse(repository.recordQuickAccessPromptForegroundImpression(genA))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Account B signs in and starts with clean onboarding state.
        assertTrue(repository.signIn("fmu1-account-b").isSuccess)
        val genB = repository.accountGeneration
        assertTrue(genB > genA)
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)

        // Queued Account A mutations arriving after Account B sign-in must be rejected.
        assertFalse(repository.markQuickAccessPromptShown(genA))
        assertFalse(repository.recordQuickAccessPromptForegroundImpression(genA))
        assertEquals(AccountOnboardingState(), repository.accountOnboarding.value)
        assertEquals(AccountOnboardingState(), storedOnboarding)

        // Account B's foreground impressions increment and mark shown on the second display.
        assertTrue(repository.recordQuickAccessPromptForegroundImpression(genB))
        assertEquals(
            AccountOnboardingState(quickAccessPromptShown = false, quickAccessPromptImpressions = 1),
            repository.accountOnboarding.value,
        )
        assertTrue(repository.recordQuickAccessPromptForegroundImpression(genB))
        val expectedB = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 2,
        )
        assertEquals(expectedB, repository.accountOnboarding.value)
        assertEquals(expectedB, storedOnboarding)
    }

    @Test
    fun `hygiene banner snooze persists for account and demo sessions and resets on sign-out, switch, or demo reset`() = runTest {
        coEvery { jmapApi.getSession("token-a-1") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-a-2") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-b-1") } returns Result.success(jmapSession("acc-b"))
        val repository = repository()

        // Signed out rejects snooze writes.
        assertEquals(Session.SIGNED_OUT, repository.current())
        assertFalse(repository.dismissHygieneBanner(3, 1_000L, repository.accountGeneration))

        // Account A saves snooze and preserves it across same-account token rotation.
        assertTrue(repository.signIn("token-a-1").isSuccess)
        val genA = repository.accountGeneration
        assertTrue(repository.dismissHygieneBanner(3, 5_000L, genA))
        assertEquals(3, repository.accountOnboarding.value.hygieneBannerDismissedCount)
        assertEquals(5_000L, repository.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        assertTrue(repository.signIn("token-a-2").isSuccess)
        assertEquals(3, repository.accountOnboarding.value.hygieneBannerDismissedCount)
        assertEquals(5_000L, repository.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        // Switching to Account B resets snooze and blocks stale Account A writes.
        assertTrue(repository.signIn("token-b-1").isSuccess)
        assertNull(repository.accountOnboarding.value.hygieneBannerDismissedCount)
        assertNull(repository.accountOnboarding.value.hygieneBannerDismissedAtMillis)
        assertFalse(repository.dismissHygieneBanner(5, 9_000L, genA))

        // Demo mode supports snooze, persists across restart, and resets on demo re-entry or sign-out.
        repository.enterDemo()
        val demoGen = repository.accountGeneration
        assertTrue(repository.dismissHygieneBanner(2, 12_000L, demoGen))
        assertEquals(2, repository.accountOnboarding.value.hygieneBannerDismissedCount)
        assertEquals(12_000L, repository.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        val restartedDemoRepo = repository()
        assertEquals(Session.DEMO, restartedDemoRepo.current())
        assertEquals(2, restartedDemoRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        assertEquals(12_000L, restartedDemoRepo.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        restartedDemoRepo.enterDemo()
        assertNull(restartedDemoRepo.accountOnboarding.value.hygieneBannerDismissedCount)
        assertNull(restartedDemoRepo.accountOnboarding.value.hygieneBannerDismissedAtMillis)

        restartedDemoRepo.signOut()
        assertNull(restartedDemoRepo.accountOnboarding.value.hygieneBannerDismissedCount)
    }

    @Test
    fun `signOut, enterDemo, and account switch cancel quick mask notifications while same-account rotation preserves them`() = runTest {
        coEvery { jmapApi.getSession("token-a-1") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-a-2") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-b-1") } returns Result.success(jmapSession("acc-b"))
        val repository = repository()

        // Initial sign-in from signed-out cancels any stale notifications.
        assertTrue(repository.signIn("token-a-1").isSuccess)
        verify(exactly = 1) { quickMaskNotificationCleaner.cancelAll() }
        val genA = repository.accountGenerationFlow.value
        assertEquals(repository.accountGeneration, genA)

        // Same-account token rotation must preserve active notifications and generation.
        assertTrue(repository.signIn("token-a-2").isSuccess)
        verify(exactly = 1) { quickMaskNotificationCleaner.cancelAll() }
        assertEquals(genA, repository.accountGenerationFlow.value)

        // Switching to Account B cancels Account A's notifications and advances generationFlow.
        assertTrue(repository.signIn("token-b-1").isSuccess)
        verify(exactly = 2) { quickMaskNotificationCleaner.cancelAll() }
        val genB = repository.accountGenerationFlow.value
        assertTrue(genB > genA)
        assertEquals(repository.accountGeneration, genB)

        // Entering demo mode cancels active notifications and advances generationFlow.
        repository.enterDemo()
        verify(exactly = 3) { quickMaskNotificationCleaner.cancelAll() }
        val genDemo = repository.accountGenerationFlow.value
        assertTrue(genDemo > genB)

        // Explicit sign-out cancels active notifications and advances generationFlow.
        repository.signOut()
        verify(exactly = 4) { quickMaskNotificationCleaner.cancelAll() }
        assertTrue(repository.accountGenerationFlow.value > genDemo)
    }

    @Test
    fun `recent searches are preserved on same-account token rotation and wiped on account switch, demo entry, and sign-out`() = runTest {
        coEvery { jmapApi.getSession("token-a-1") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-a-2") } returns Result.success(jmapSession("acc-a"))
        coEvery { jmapApi.getSession("token-b-1") } returns Result.success(jmapSession("acc-b"))

        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val recentDir = temp.newFolder("recent-searches")
        val recentStore = RecentSearchesStore(
            filesDirProvider = { recentDir },
            crypto = AesGcmEnvelopeCipher(keyProvider = { key }),
        )
        val repository = SessionRepositoryImpl(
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
            quickMaskNotificationCleaner = quickMaskNotificationCleaner,
            recentSearchesStore = recentStore,
        )
        val recentRepo = com.fastmask.data.repository.RecentSearchesRepositoryImpl(
            store = recentStore,
            tokenStorage = tokenStorage,
            sessionRepository = repository,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        // Sign in to Account A and record a query.
        assertTrue(repository.signIn("token-a-1").isSuccess)
        recentRepo.record("amazon.com")
        assertEquals(listOf("amazon.com"), recentRepo.recentSearches.first())

        // Same-account token rotation preserves recent searches.
        assertTrue(repository.signIn("token-a-2").isSuccess)
        assertEquals(listOf("amazon.com"), recentRepo.recentSearches.first())

        // Switching to Account B wipes Account A's recent searches.
        assertTrue(repository.signIn("token-b-1").isSuccess)
        assertEquals(emptyList<String>(), recentRepo.recentSearches.first())

        // Record for Account B, then entering demo mode wipes disk store.
        recentRepo.record("stripe")
        assertEquals(listOf("stripe"), recentRepo.recentSearches.first())
        repository.enterDemo()
        assertEquals(emptyList<String>(), recentRepo.recentSearches.first())

        // Sign back in to Account B, record again, then sign out wipes history.
        assertTrue(repository.signIn("token-b-1").isSuccess)
        recentRepo.record("github")
        assertEquals(listOf("github"), recentRepo.recentSearches.first())
        repository.signOut()
        assertEquals(emptyList<String>(), recentRepo.recentSearches.first())
    }
}
