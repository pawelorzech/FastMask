package com.fastmask.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.fastmask.core.sha256Hex
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.domain.model.Session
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
    fun `rotating token keeps the same owner key and preserves pins when accountOwner is set`() = runTest {
        var token: String? = "fmu1-token-old"
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } answers { token }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT).apply {
            accountOwner = "account:stable-owner-hash"
            accountTokenFingerprint = "fmu1-token-old".sha256Hex()
        }
        val store = createStore()
        val repo = PinnedMasksRepositoryImpl(store, tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        assertTrue(repo.togglePinned("m1"))
        assertEquals(setOf("m1"), repo.pinnedIds.first())

        // Token mismatch (new token without matching binding) fails closed and hides previous pins.
        token = "fmu1-token-new"
        assertEquals(emptySet<String>(), repo.pinnedIds.first())

        // Once the binding is atomically updated for the new token, same-account pins are preserved.
        sessionRepo.accountTokenFingerprint = "fmu1-token-new".sha256Hex()
        assertEquals(setOf("m1"), repo.pinnedIds.first())

        // Switching to a different account owner hides the previous account's pins.
        sessionRepo.accountOwner = "account:other-owner-hash"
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
    fun `stale expectedGeneration does not unpin colliding ids on new account`() = runTest {
        var token: String? = "fmu1-account-a"
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } answers { token }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val genA = sessionRepo.accountGeneration
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        repo.setPinned(setOf("m1"), pinned = true, expectedGeneration = genA)
        assertEquals(setOf("m1"), repo.pinnedIds.first())

        // Switch to account B which also pins colliding ID "m1".
        sessionRepo.signOut()
        token = "fmu1-account-b"
        sessionRepo.signIn("fmu1-account-b")
        val genB = sessionRepo.accountGeneration
        repo.setPinned(setOf("m1"), pinned = true, expectedGeneration = genB)
        assertEquals(setOf("m1"), repo.pinnedIds.first())

        // Delayed unpin from account A's generation must NOT unpin B's colliding mask.
        repo.setPinned(setOf("m1"), pinned = false, expectedGeneration = genA)
        assertEquals(setOf("m1"), repo.pinnedIds.first())
    }

    @Test
    fun `prune with stale expectedGeneration does not delete pins on new account`() = runTest {
        var token: String? = "fmu1-account-a"
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } answers { token }
        }
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val genA = sessionRepo.accountGeneration
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        repo.setPinned(setOf("alice-1"), pinned = true, expectedGeneration = genA)
        assertEquals(setOf("alice-1"), repo.pinnedIds.first())

        // Switch to account B which pins its own masks.
        sessionRepo.signOut()
        token = "fmu1-account-b"
        sessionRepo.signIn("fmu1-account-b")
        val genB = sessionRepo.accountGeneration
        repo.setPinned(setOf("bob-1", "bob-2"), pinned = true, expectedGeneration = genB)
        assertEquals(setOf("bob-1", "bob-2"), repo.pinnedIds.first())

        // Stale prune from account A's generation must NOT delete account B's pins.
        repo.prune(validIds = setOf("alice-1"), expectedGeneration = genA)
        assertEquals(setOf("bob-1", "bob-2"), repo.pinnedIds.first())

        // Matching generation prunes normally.
        repo.prune(validIds = setOf("bob-1"), expectedGeneration = genB)
        assertEquals(setOf("bob-1"), repo.pinnedIds.first())

        // Default expectedGeneration = null continues to prune current account normally.
        repo.prune(validIds = emptySet())
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }

    @Test
    fun `prune in demo mode respects expectedGeneration and prunes when current or null`() = runTest {
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns null
        }
        val sessionRepo = FakeSessionRepository(initial = Session.DEMO)
        val staleGen = sessionRepo.accountGeneration - 1L
        val currentGen = sessionRepo.accountGeneration
        val repo = PinnedMasksRepositoryImpl(createStore(), tokenStorage, sessionRepo, UnconfinedTestDispatcher())

        repo.setPinned(setOf("demo-1", "demo-2"), pinned = true)
        assertEquals(setOf("demo-1", "demo-2"), repo.pinnedIds.first())

        // Stale generation is ignored in demo mode.
        repo.prune(validIds = emptySet(), expectedGeneration = staleGen)
        assertEquals(setOf("demo-1", "demo-2"), repo.pinnedIds.first())

        // Matching generation prunes normally.
        repo.prune(validIds = setOf("demo-1"), expectedGeneration = currentGen)
        assertEquals(setOf("demo-1"), repo.pinnedIds.first())

        // Default expectedGeneration = null prunes normally.
        repo.prune(validIds = emptySet())
        assertEquals(emptySet<String>(), repo.pinnedIds.first())
    }
}
