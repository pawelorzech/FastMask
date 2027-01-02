package com.fastmask.data.repository

import com.fastmask.data.local.AesGcmEnvelopeCipher
import com.fastmask.data.local.RecentSearchesStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.ClearRecentSearchesResult
import com.fastmask.testutil.FakeSessionRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class RecentSearchesRepositoryImplTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun testCrypto(): AesGcmEnvelopeCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    @Test
    fun `demo mode stores recent searches in memory only without writing to disk`() = runTest {
        val dir = temp.newFolder("demo")
        val store = RecentSearchesStore(filesDirProvider = { dir }, crypto = testCrypto())
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns null
        }
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        repo.record("amazon.com")
        repo.record("github")
        assertEquals(listOf("github", "amazon.com"), repo.recentSearches.first())
        assertFalse(
            "Demo mode must never write recent searches to disk",
            File(dir, RecentSearchesStore.FILE_NAME).exists(),
        )

        repo.remove("github")
        assertEquals(listOf("amazon.com"), repo.recentSearches.first())

        assertEquals(ClearRecentSearchesResult.CLEARED, repo.clear())
        assertEquals(emptyList<String>(), repo.recentSearches.first())
    }

    @Test
    fun `account mode guards writes by expectedGeneration and signed out emits empty`() = runTest {
        val dir = temp.newFolder("account")
        val store = RecentSearchesStore(filesDirProvider = { dir }, crypto = testCrypto())
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "token-a"
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        val currentGen = sessionRepo.accountGeneration
        repo.record("linear", expectedGeneration = currentGen)
        assertEquals(listOf("linear"), repo.recentSearches.first())
        assertTrue(File(dir, RecentSearchesStore.FILE_NAME).exists())

        // Stale generation write must be dropped.
        repo.record("stale-query", expectedGeneration = currentGen + 99L)
        assertEquals(listOf("linear"), repo.recentSearches.first())

        // Signed-out emits empty list and ignores writes.
        sessionRepo.signOut()
        assertEquals(emptyList<String>(), repo.recentSearches.first())
        repo.record("ignored-while-signed-out")
        assertEquals(emptyList<String>(), repo.recentSearches.first())
        assertEquals(ClearRecentSearchesResult.STALE, repo.clear())
    }

    @Test
    fun `clear reports STALE on generation mismatch and FAILED when store deletion fails`() = runTest {
        val dir = temp.newFolder("clear-outcomes")
        var allowDelete = false
        val store = RecentSearchesStore(
            filesDirProvider = { dir },
            crypto = testCrypto(),
            deleteFile = { file -> if (allowDelete) file.delete() else false },
        )
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "token-a"
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:a"
        }
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        val currentGen = sessionRepo.accountGeneration
        repo.record("linear", expectedGeneration = currentGen)
        assertEquals(listOf("linear"), repo.recentSearches.first())

        // Stale generation clear does not apply and reports STALE.
        assertEquals(ClearRecentSearchesResult.STALE, repo.clear(expectedGeneration = currentGen + 42L))
        assertEquals(listOf("linear"), repo.recentSearches.first())

        // Failed durable delete reports FAILED and retains entries.
        assertEquals(ClearRecentSearchesResult.FAILED, repo.clear(expectedGeneration = currentGen))
        assertEquals(listOf("linear"), repo.recentSearches.first())

        // Retry after delete succeeds reports CLEARED.
        allowDelete = true
        assertEquals(ClearRecentSearchesResult.CLEARED, repo.clear(expectedGeneration = currentGen))
        assertEquals(emptyList<String>(), repo.recentSearches.first())
    }

    @Test
    fun `demo history resets across sign-out and repeated enterDemo without an active collector`() = runTest {
        val dir = temp.newFolder("demo-reset")
        val store = RecentSearchesStore(filesDirProvider = { dir }, crypto = testCrypto())
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns null
        }
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val repo = RecentSearchesRepositoryImpl(
            store = store,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            ioDispatcher = UnconfinedTestDispatcher(),
        )

        repo.record("stripe")
        assertEquals(listOf("stripe"), repo.recentSearches.first())

        // Re-enter demo while session remains DEMO and no collector is active.
        sessionRepo.enterDemo()
        assertEquals(emptyList<String>(), repo.recentSearches.first())

        repo.record("github")
        assertEquals(listOf("github"), repo.recentSearches.first())

        // Exit demo and re-enter without any active collector.
        sessionRepo.signOut()
        sessionRepo.enterDemo()
        assertEquals(emptyList<String>(), repo.recentSearches.first())
    }
}
