package com.fastmask.data.repository

import com.fastmask.data.local.AesGcmEnvelopeCipher
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.testutil.FakeSessionRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

@OptIn(ExperimentalCoroutinesApi::class)
class RecentSearchesRepositoryImplTest {

    private lateinit var tempDir: File
    private lateinit var store: RecentSearchesStore
    private lateinit var tokenStorage: TokenStorage

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("fastmask-recent-searches-repo-test").toFile()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        store = RecentSearchesStore(
            filesDirProvider = { tempDir },
            crypto = AesGcmEnvelopeCipher(keyProvider = { key }),
        )
        tokenStorage = mockk(relaxed = true) {
            every { getToken() } returns "token-a"
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `account session persists queries and drops writes from stale account generation`() = runTest {
        val session = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = session,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        val gen1 = session.accountGeneration
        repo.record("amazon.com", expectedGeneration = gen1)
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        // Simulate account switch advancing generation.
        session.signIn("token-b")
        val staleResult = repo.record("stale-query", expectedGeneration = gen1)
        assertEquals(Unit, staleResult)

        // Stale write must not be persisted.
        repo.remove("amazon.com", expectedGeneration = gen1)
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        // Current generation write succeeds.
        val gen2 = session.accountGeneration
        repo.record("github", expectedGeneration = gen2)
        assertEquals(listOf("github", "amazon.com"), repo.recentSearches.first())
    }

    @Test
    fun `demo session keeps queries strictly in memory and never writes to disk`() = runTest {
        val session = FakeSessionRepository(initial = Session.DEMO)
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = session,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        repo.record("newsletter")
        repo.record("stripe")
        assertEquals(listOf("stripe", "newsletter"), repo.recentSearches.first())
        assertFalse(
            "Demo mode must never write recent searches to disk",
            File(tempDir, RecentSearchesStore.FILE_NAME).exists(),
        )

        repo.remove("stripe")
        assertEquals(listOf("newsletter"), repo.recentSearches.first())

        assertEquals(ClearRecentSearchesResult.CLEARED, repo.clear())
        assertEquals(emptyList<String>(), repo.recentSearches.first())
    }

    @Test
    fun `clear returns STALE for stale generation and FAILED until durable deletion succeeds`() = runTest {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        var allowDelete = false
        val failingStore = RecentSearchesStore(
            filesDirProvider = { tempDir },
            crypto = AesGcmEnvelopeCipher(keyProvider = { key }),
            deleteFile = { file -> if (allowDelete) file.delete() else false },
        )
        val session = FakeSessionRepository(initial = Session.ACCOUNT)
        val repo = RecentSearchesRepositoryImpl(
            store = failingStore,
            tokenStorage = tokenStorage,
            sessionRepository = session,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        val gen1 = session.accountGeneration
        repo.record("amazon.com", expectedGeneration = gen1)
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        assertEquals(
            ClearRecentSearchesResult.STALE,
            repo.clear(expectedGeneration = gen1 - 1L),
        )
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        assertEquals(
            ClearRecentSearchesResult.FAILED,
            repo.clear(expectedGeneration = gen1),
        )
        assertTrue(File(tempDir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        allowDelete = true
        assertEquals(
            ClearRecentSearchesResult.CLEARED,
            repo.clear(expectedGeneration = gen1),
        )
        assertFalse(File(tempDir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(emptyList<String>(), repo.recentSearches.first())
    }

    @Test
    fun `signed out session emits empty list and ignores writes`() = runTest {
        val session = FakeSessionRepository(initial = Session.SIGNED_OUT)
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = session,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        repo.record("should-not-save")
        assertEquals(emptyList<String>(), repo.recentSearches.first())
        assertFalse(File(tempDir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(ClearRecentSearchesResult.STALE, repo.clear())
    }
}
