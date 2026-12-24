package com.fastmask.data.repository

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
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

class PinnedMasksRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun createStore(): PinnedMasksStore {
        val file = File(temp.newFolder("ds"), "pinned_masks.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
        return PinnedMasksStore(dataStore)
    }

    @Test
    fun `account mode persists pins keyed by hashed token`() = runTest {
        var token: String? = "fmu1-account-a"
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } answers { token }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val store = createStore()
        val repo = PinnedMasksRepositoryImpl(store, tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        assertTrue(repo.togglePinned("m1"))
        assertEquals(setOf("m1"), repo.pinnedIds.first())

        // Different account token does not see account A's pins.
        token = "fmu1-account-b"
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }

    @Test
    fun `demo mode keeps pins strictly in memory and resets on sign out`() = runTest {
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "fmu1-account-a"
        }
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val store = createStore()
        val repo = PinnedMasksRepositoryImpl(store, tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        assertTrue(repo.togglePinned("demo-1"))
        assertEquals(setOf("demo-1"), repo.pinnedIds.first())

        // Nothing written to persistent store while in demo mode.
        assertEquals(emptySet<String>(), store.pinnedIds { "any" }.first())

        // Leaving demo resets in-memory demo pins.
        sessionRepo.signOut()
        assertEquals(emptySet<String>(), repo.pinnedIds.first())

        sessionRepo.enterDemo()
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }

    @Test
    fun `signed out mode emits empty and ignores mutations`() = runTest {
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns null
        }
        val sessionRepo = FakeSessionRepository(initial = Session.SIGNED_OUT)
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        assertFalse(repo.togglePinned("m1"))
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }

    @Test
    fun `batch setPinned updates multiple ids in account and demo modes`() = runTest {
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "fmu1-account-a"
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        repo.setPinned(setOf("m1", "m2"), pinned = true)
        assertEquals(setOf("m1", "m2"), repo.pinnedIds.first())

        repo.setPinned(setOf("m1"), pinned = false)
        assertEquals(setOf("m2"), repo.pinnedIds.first())

        sessionRepo.enterDemo()
        repo.setPinned(setOf("d1", "d2"), pinned = true)
        assertEquals(setOf("d1", "d2"), repo.pinnedIds.first())

        repo.setPinned(setOf("d1", "d2"), pinned = false)
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }

    @Test
    fun `prune with stale expectedGeneration does not remove new account pins`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var currentToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { currentToken != null }
            every { getToken() } answers { currentToken }
            every { saveToken(any()) } answers { currentToken = firstArg() }
            every { clearToken() } answers { currentToken = null }
        }
        val jmapApi = mockk<JmapApi> {
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
            justRun { clearSession() }
        }
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } returns false
            coJustRun { startDemo() }
            coJustRun { endDemo() }
            every { tutorialCompleted } returns flowOf(true)
            coJustRun { completeTutorial() }
        }
        val mockContext = mockk<Context> {
            every { cacheDir } returns temp.newFolder("cache")
        }
        val pinnedStore = createStore()
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(mockContext, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = pinnedStore,
            watchedMasksStore = mockk<WatchedMasksStore>(relaxed = true),
            watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
            watchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val repo = PinnedMasksRepositoryImpl(pinnedStore, tokenStorage, sessionRepo, dispatcher)

        assertTrue(sessionRepo.signIn("token-a").isSuccess)
        val genA = sessionRepo.accountGeneration
        repo.setPinned("mask-a", pinned = true)
        assertEquals(setOf("mask-a"), repo.pinnedIds.first())

        assertTrue(sessionRepo.signIn("token-b").isSuccess)
        val genB = sessionRepo.accountGeneration
        repo.setPinned(setOf("mask-b", "stale-b"), pinned = true)
        assertEquals(setOf("mask-b", "stale-b"), repo.pinnedIds.first())

        // Stale prune from account A must not remove account B's pins.
        repo.prune(validIds = setOf("mask-a"), expectedGeneration = genA)
        assertEquals(setOf("mask-b", "stale-b"), repo.pinnedIds.first())

        // Matching generation prune removes only stale IDs for account B.
        repo.prune(validIds = setOf("mask-b"), expectedGeneration = genB)
        assertEquals(setOf("mask-b"), repo.pinnedIds.first())
    }

    @Test
    fun `prune with stale expectedGeneration does not remove demo pins after switching to demo`() = runTest {
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "fmu1-account-a"
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())
        val genA = sessionRepo.accountGeneration

        sessionRepo.enterDemo()
        repo.setPinned("demo-1", pinned = true)
        assertEquals(setOf("demo-1"), repo.pinnedIds.first())

        repo.prune(validIds = emptySet(), expectedGeneration = genA)
        assertEquals(setOf("demo-1"), repo.pinnedIds.first())
    }
}
