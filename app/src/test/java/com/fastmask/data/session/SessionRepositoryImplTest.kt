package com.fastmask.data.session

import android.content.Context
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.JmapRequest
import com.fastmask.data.api.JmapResponse
import com.fastmask.data.api.JmapService
import com.fastmask.data.api.JmapSession
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.JmapSessionStore
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PersistedJmapSession
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ExportOutcome
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    }
    private val maskCache = mockk<MaskedEmailCache>(relaxed = true)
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
        verify { jmapApi.clearSession() }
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
        verify { jmapApi.clearSession() }
        assertEquals(Session.SIGNED_OUT, repository.session.value)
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
    fun `signOut signIn and enterDemo clear both in-memory and persisted JMAP session metadata`() = runTest {
        var persisted: PersistedJmapSession? = PersistedJmapSession(
            ownerHash = "old-token".sha256Hex(),
            apiUrl = "https://api.fastmail.com/jmap/api/",
            accountId = "acc-old",
        )
        val sessionStore = object : JmapSessionStore {
            override fun read(): PersistedJmapSession? = persisted
            override fun write(session: PersistedJmapSession) { persisted = session }
            override fun clear() { persisted = null }
        }
        var sessionFetches = 0
        val realJmapApi = JmapApi(
            jmapService = object : JmapService {
                override suspend fun getSession(url: String, authHeader: String): JmapSession {
                    sessionFetches++
                    return JmapSession(
                        apiUrl = "https://api.fastmail.com/jmap/api/",
                        primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-new"),
                        accounts = emptyMap(),
                    )
                }

                override suspend fun executeMethod(
                    url: String,
                    authHeader: String,
                    request: JmapRequest,
                ): JmapResponse = error("unused")
            },
            json = Json { ignoreUnknownKeys = true },
            sessionStore = sessionStore,
        )
        val repo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = realJmapApi,
            store = store,
            demoRepository = demoRepository,
            exportCache = exportCache,
            maskCache = maskCache,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        // signOut clears persisted metadata
        repo.signOut()
        assertNull(persisted)

        // signIn clears old metadata first, then persists new account's metadata
        persisted = PersistedJmapSession(
            ownerHash = "stale-token".sha256Hex(),
            apiUrl = "https://api.fastmail.com/jmap/api/",
            accountId = "acc-stale",
        )
        assertTrue(repo.signIn("new-token").isSuccess)
        assertEquals(1, sessionFetches)
        assertEquals("new-token".sha256Hex(), persisted?.ownerHash)
        assertEquals("acc-new", persisted?.accountId)

        // enterDemo clears both in-memory and persisted metadata
        repo.enterDemo()
        assertNull(persisted)
    }
}
