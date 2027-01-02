package com.fastmask.data.repository

import com.fastmask.core.sha256Hex
import com.fastmask.data.api.FastmailEndpoints
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.JmapRequest
import com.fastmask.data.api.JmapResponse
import com.fastmask.data.api.JmapService
import com.fastmask.data.api.JmapSession
import com.fastmask.data.api.MaskedEmailChangesResponse
import com.fastmask.data.api.MaskedEmailChangesResult
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.data.api.MaskedEmailGetResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.fastmask.data.local.AesGcmCrypto
import com.fastmask.data.local.AesGcmEnvelopeCipher
import com.fastmask.data.local.CachedSnapshotState
import com.fastmask.data.local.LegacyCacheReader
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.SyncedMasks
import com.fastmask.data.local.TokenStorage
import com.fastmask.ui.list.ListSyncCoordinator
import com.fastmask.ui.list.MaskedEmailListUiState
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import com.fastmask.domain.error.InvalidRequestException
import com.fastmask.domain.error.StaleAccountException
import com.fastmask.domain.error.isDefinitiveRejection
import com.fastmask.domain.model.BatchMutationResult
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.CreateMaskedEmailParams
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailChange
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.review.ReviewTrigger
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.system.measureNanoTime

/** DTO → domain mapping: dates, states, delta sync, and the not-authenticated guard. */
class MaskedEmailRepositoryImplTest {

    private val jmapApi = mockk<JmapApi>()
    private val tokenStorage = mockk<TokenStorage>()
    private val cache = mockk<MaskedEmailCache>(relaxed = true)
    private val reviewTrigger = mockk<ReviewTrigger>(relaxed = true)
    private val sessionRepository = com.fastmask.testutil.FakeSessionRepository(
        initial = com.fastmask.domain.model.Session.ACCOUNT,
    )
    private val appScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    private val repo = MaskedEmailRepositoryImpl(jmapApi, tokenStorage, cache, UnconfinedTestDispatcher(), appScope, reviewTrigger, sessionRepository)

    private var cachedSnapshot: CachedSnapshotState? = null
    private var lastSynced: SyncedMasks? = null

    // A relaxed mock would not run the fetch; the real cache does, then writes.
    init {
        coEvery { cache.refreshWithState(any(), any(), any()) } coAnswers {
            val result = thirdArg<FetchMasksWithState>().invoke(cachedSnapshot)
            result.onSuccess { synced -> lastSynced = synced }.map { it.masks }
        }
    }

    private fun dto(
        id: String = "m1",
        email: String = "$id@fastmail.com",
        createdAt: String? = null,
        lastMessageAt: String? = null,
        state: EmailState = EmailState.ENABLED,
        description: String? = null,
    ) = MaskedEmailDto(
        id = id,
        email = email,
        state = state,
        description = description,
        createdAt = createdAt,
        lastMessageAt = lastMessageAt,
    )

    private fun domainMask(
        id: String,
        state: EmailState = EmailState.ENABLED,
        description: String? = null,
    ) = MaskedEmail(
        id = id,
        email = "$id@fastmail.com",
        state = state,
        forDomain = null,
        description = description,
        createdBy = null,
        url = null,
        emailPrefix = null,
        createdAt = null,
        lastMessageAt = null,
    )

    private fun getResponse(
        vararg dtos: MaskedEmailDto,
        state: String = "s1",
    ) = MaskedEmailGetResponse(state = state, list = dtos.toList())

    @Test
    fun `valid iso dates are parsed to instants`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(createdAt = "2026-01-15T10:30:00Z", lastMessageAt = "2026-02-01T08:00:00Z"))
        )

        val result = repo.getMaskedEmails().getOrThrow().single()

        assertEquals(Instant.parse("2026-01-15T10:30:00Z"), result.createdAt)
        assertEquals(Instant.parse("2026-02-01T08:00:00Z"), result.lastMessageAt)
    }

    @Test
    fun `malformed date degrades to null instead of crashing`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(createdAt = "not-a-date", lastMessageAt = null))
        )

        val result = repo.getMaskedEmails().getOrThrow().single()

        assertNull(result.createdAt)
        assertNull(result.lastMessageAt)
    }

    @Test
    fun `missing token fails without touching the network`() = runTest {
        every { tokenStorage.getToken() } returns null

        val result = repo.getMaskedEmails()

        assertTrue(result.isFailure)
        // No stubbing for jmapApi — a call would throw MockKException.
    }

    @Test
    fun `create normalizes website input to Fastmail forDomain origin`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val create = slot<CreateMaskedEmailParams>()
        coEvery { jmapApi.createMaskedEmail("tok", capture(create)) } returns Result.success(dto())

        val result = repo.createMaskedEmail(
            CreateMaskedEmailParams(forDomain = "https://WWW.Example.com/signup?ref=mail"),
        )

        assertTrue(result.isSuccess)
        assertEquals("https://www.example.com", create.captured.forDomain)
    }

    @Test
    fun `invalid forDomain fails before a JMAP mutation`() = runTest {
        every { tokenStorage.getToken() } returns "tok"

        val result = repo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "not a host"))

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { jmapApi.createMaskedEmail(any(), any()) }
    }

    @Test
    fun `update keeps empty forDomain as an explicit clear`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val update = slot<UpdateMaskedEmailParams>()
        coEvery { jmapApi.updateMaskedEmail("tok", "m1", capture(update)) } returns Result.success(dto())

        val result = repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(forDomain = ""))

        assertTrue(result.isSuccess)
        assertEquals("", update.captured.forDomain)
        assertFalse(update.captured.forDomain == null)
    }

    @Test
    fun `clearing url is represented as json null intent rather than an empty url`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val update = slot<UpdateMaskedEmailParams>()
        coEvery { jmapApi.updateMaskedEmail("tok", "m1", capture(update)) } returns Result.success(dto())

        repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(url = "")).getOrThrow()

        assertNull(update.captured.urlToSet)
        assertTrue(update.captured.clearsUrl)
    }

    // --- offline cache write-through (B1) ----------------------------------

    @Test
    fun `a successful fetch is written through to the cache`() = runTest {
        every { tokenStorage.getToken() } returns "token"
        coEvery { jmapApi.getMaskedEmailsWithState("token") } returns Result.success(getResponse(dto(), state = "s5"))

        val result = repo.getMaskedEmails()

        assertEquals("m1", result.getOrThrow().single().id)
        assertEquals("s5", lastSynced?.jmapState)
        // The owner marker must be present: a snapshot without one is read back
        // as "not mine" and the offline list silently stays empty.
        coVerify { cache.refreshWithState(match { owner -> owner.isNotBlank() }, any(), any()) }
    }

    /*
     * Audit 2026-07-27. The snapshot had no owner and lived under a fixed file
     * name, so the only thing separating one account's masks from another's was
     * an unchecked `File.delete()` on sign-out. These pin the binding.
     */

    @Test
    fun `the cache is read back under the same owner it was written with`() = runTest {
        every { tokenStorage.getToken() } returns "token"
        coEvery { jmapApi.getMaskedEmailsWithState("token") } returns Result.success(getResponse(dto()))
        val written = slot<String>()
        coEvery { cache.refreshWithState(capture(written), any(), any()) } coAnswers {
            thirdArg<FetchMasksWithState>().invoke(null).map { it.masks }
        }
        val readWith = slot<String>()
        every { cache.read(capture(readWith)) } returns null

        repo.getMaskedEmails()
        repo.cachedMaskedEmails()

        assertEquals(written.captured, readWith.captured)
    }

    @Test
    fun `a different token asks the cache for a different owner`() = runTest {
        val owners = mutableListOf<String>()
        coEvery { cache.refreshWithState(capture(owners), any(), any()) } coAnswers {
            thirdArg<FetchMasksWithState>().invoke(null).map { it.masks }
        }
        coEvery { jmapApi.getMaskedEmailsWithState(any()) } returns Result.success(getResponse(dto()))

        every { tokenStorage.getToken() } returns "account-a-token"
        repo.getMaskedEmails()
        every { tokenStorage.getToken() } returns "account-b-token"
        repo.getMaskedEmails()

        assertEquals(2, owners.size)
        assertTrue("two accounts must not share an owner marker", owners[0] != owners[1])
    }

    @Test
    fun `rotating token keeps the same cache owner when accountOwner is bound and fails closed on mismatch`() = runTest {
        sessionRepository.accountOwner = "account:stable-owner-hash"
        sessionRepository.accountTokenFingerprint = "account-a-old-token".sha256Hex()
        val written = slot<String>()
        coEvery { cache.refreshWithState(capture(written), any(), any()) } coAnswers {
            thirdArg<FetchMasksWithState>().invoke(null).map { it.masks }
        }
        coEvery { jmapApi.getMaskedEmailsWithState(any()) } returns Result.success(getResponse(dto()))
        val readOwners = mutableListOf<String>()
        every { cache.read(capture(readOwners)) } returns null

        every { tokenStorage.getToken() } returns "account-a-old-token"
        repo.getMaskedEmails()

        // Mismatched token (before binding updates) must fail closed to the token's own hash.
        every { tokenStorage.getToken() } returns "account-a-new-token"
        repo.cachedMaskedEmails()

        // Once binding matches the rotated token, the stable account owner is used again.
        sessionRepository.accountTokenFingerprint = "account-a-new-token".sha256Hex()
        repo.cachedMaskedEmails()

        assertEquals("account:stable-owner-hash", written.captured)
        assertEquals(
            listOf("account-a-new-token".sha256Hex(), "account:stable-owner-hash"),
            readOwners,
        )
    }

    /*
     * Audit 2026-07-27. "Archive mask" promises, in its own confirmation dialog,
     * that "Mail sent here will bounce. You can restore it later", and the list
     * backs that with an Undo snackbar that flips the state back. The call
     * underneath sent JMAP `destroy` — removal, not archival — so the restore
     * path was updating an id the server had dropped. The bug survived four
     * audit passes because the one instrumented test of that path runs in DEMO
     * mode, and the demo repository archives by flipping state, which is the
     * behaviour the UI promises and NOT the behaviour the account received.
     *
     * These two tests pin the verbs apart at the seam where they diverged.
     */

    @Test
    fun `archive flips state to deleted and never destroys`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val update = slot<UpdateMaskedEmailParams>()
        coEvery { jmapApi.updateMaskedEmail("tok", "m1", capture(update)) } returns Result.success(
            dto(state = EmailState.DELETED)
        )

        val result = repo.archiveMaskedEmail("m1")
        assertTrue(result.isSuccess)
        assertEquals(EmailState.DELETED, result.getOrThrow()?.state)

        assertEquals(EmailState.DELETED, update.captured.state)
        coVerify(exactly = 0) { jmapApi.deleteMaskedEmail(any(), any(), any()) }
    }

    @Test
    fun `destroy is the only path that reaches jmap destroy`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.deleteMaskedEmail("tok", "m1", any()) } returns Result.success(Unit)

        assertTrue(repo.destroyMaskedEmail("m1").isSuccess)

        coVerify(exactly = 1) { jmapApi.deleteMaskedEmail("tok", "m1", any()) }
        coVerify(exactly = 0) { jmapApi.updateMaskedEmail(any(), any(), any()) }
    }

    @Test
    fun `a failed fetch is returned as is`() = runTest {
        every { tokenStorage.getToken() } returns "token"
        val offline = java.io.IOException("offline")
        coEvery { jmapApi.getMaskedEmailsWithState("token") } returns Result.failure(offline)

        assertEquals(offline, repo.getMaskedEmails().exceptionOrNull())
    }

    // A sign-out during an in-flight refresh must not put the snapshot back.
    // That guard lives in the cache, which only works if the network call runs
    // inside its refresh(); the guard itself is pinned against the real cache in
    // MaskedEmailCacheTest (instrumented, it needs the Keystore).
    @Test
    fun `the network call runs inside the cache refresh`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        var insideRefresh = false
        var fetchedInside = false
        coEvery { cache.refreshWithState(any(), any(), any()) } coAnswers {
            insideRefresh = true
            thirdArg<FetchMasksWithState>().invoke(null).map { it.masks }.also { insideRefresh = false }
        }
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } coAnswers {
            fetchedInside = insideRefresh
            Result.success(getResponse(dto()))
        }

        repo.getMaskedEmails()

        assertTrue(fetchedInside)
    }

    // A request that may already have reached Fastmail must complete even when
    // the caller (a ViewModel that was cleared) stops waiting for it.
    @Test
    fun `a mutation completes after its caller is cancelled`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val gate = CompletableDeferred<Unit>()
        var completed = false
        coEvery { jmapApi.updateMaskedEmail("tok", "m1", any()) } coAnswers {
            gate.await()
            completed = true
            Result.success(dto())
        }

        val caller = launch { repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(state = EmailState.ENABLED)) }
        runCurrent() // the request is now parked inside the API call
        caller.cancel()
        caller.join()
        assertFalse(completed)

        gate.complete(Unit)
        assertTrue(completed)
    }

    // The list patches off typed deltas, so changes must follow success and carry the exact mutation.
    @Test
    fun `a successful mutation announces a typed change, patches cache, and a failed one does not`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val disabledDto = dto(state = EmailState.DISABLED).copy(id = "ok")
        val archivedDto = dto(state = EmailState.DELETED).copy(id = "ok")
        coEvery {
            jmapApi.updateMaskedEmail("tok", "ok", UpdateMaskedEmailParams(state = EmailState.DISABLED))
        } returns Result.success(disabledDto)
        coEvery {
            jmapApi.updateMaskedEmail("tok", "ok", UpdateMaskedEmailParams(state = EmailState.DELETED))
        } returns Result.success(archivedDto)
        coEvery { jmapApi.updateMaskedEmail("tok", "bad", any()) } returns Result.failure(java.io.IOException("offline"))
        coEvery { jmapApi.deleteMaskedEmail("tok", "ok", any()) } returns Result.success(Unit)
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        repo.updateMaskedEmail("bad", UpdateMaskedEmailParams(state = EmailState.DISABLED))
        assertEquals(0, changes.size)

        repo.updateMaskedEmail("ok", UpdateMaskedEmailParams(state = EmailState.DISABLED))
        assertEquals(1, changes.size)
        assertEquals(EmailState.DISABLED, (changes[0] as MaskedEmailChange.Upserted).mask.state)
        verify(exactly = 1) { cache.upsert(any(), match { it.id == "ok" && it.state == EmailState.DISABLED }) }

        repo.archiveMaskedEmail("ok")
        assertEquals(2, changes.size)
        assertEquals(EmailState.DELETED, (changes[1] as MaskedEmailChange.Upserted).mask.state)
        verify(exactly = 1) { cache.upsert(any(), match { it.id == "ok" && it.state == EmailState.DELETED }) }

        repo.destroyMaskedEmail("ok")
        assertEquals(3, changes.size)
        assertEquals(MaskedEmailChange.Destroyed("ok", accountGeneration = 0L), changes[2])
        verify(exactly = 1) { cache.remove(any(), "ok") }
    }

    @Test
    fun `update with null batched get falls back to emitting FullRefresh`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.updateMaskedEmail("tok", "m1", any()) } returns Result.success(null)
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(state = EmailState.DISABLED))

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow())
        assertEquals(listOf<MaskedEmailChange>(MaskedEmailChange.FullRefresh(accountGeneration = 0L)), changes)
    }

    @Test
    fun `archiveMaskedEmails flips states to deleted in one batch and never destroys`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val updatesSlot = slot<Map<String, UpdateMaskedEmailParams>>()
        coEvery { jmapApi.updateMaskedEmails("tok", capture(updatesSlot), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1", "m2"), failedIds = emptySet()),
        )
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes++ } }

        val result = repo.archiveMaskedEmails(listOf("m1", "m2")).getOrThrow()

        assertEquals(setOf("m1", "m2"), result.succeededIds)
        assertEquals(EmailState.DELETED, updatesSlot.captured["m1"]?.state)
        assertEquals(EmailState.DELETED, updatesSlot.captured["m2"]?.state)
        assertEquals(1, changes)
        coVerify(exactly = 0) { jmapApi.deleteMaskedEmail(any(), any(), any()) }
        coVerify(exactly = 0) { cache.refreshWithState(any(), any(), any()) }
    }

    @Test
    fun `updateMaskedEmails emits changes once on partial success and not on zero successes`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        var changes = 0
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes++ } }

        coEvery { jmapApi.updateMaskedEmails("tok", any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = emptySet(), failedIds = setOf("m1", "m2")),
        )
        repo.updateMaskedEmails(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()
        assertEquals(0, changes)

        coEvery { jmapApi.updateMaskedEmails("tok", any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        repo.updateMaskedEmails(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()
        assertEquals(1, changes)
    }

    @Test
    fun `updateMaskedEmails patches cache for succeededIds and emits single BatchUpserted`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val patchedM1 = domainMask("m1", state = EmailState.DISABLED)
        val patchesSlot = slot<Map<String, UpdateMaskedEmailParams>>()
        every { cache.patchAll(any(), capture(patchesSlot)) } returns listOf(patchedM1)
        coEvery { jmapApi.updateMaskedEmails("tok", any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.updateMaskedEmails(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED, forDomain = "Shop.Example.com/cart"),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()

        assertEquals(setOf("m1"), result.succeededIds)
        assertEquals(setOf("m2"), result.failedIds)
        assertEquals(setOf("m1"), patchesSlot.captured.keys)
        assertEquals("https://shop.example.com", patchesSlot.captured["m1"]?.forDomain)
        assertEquals(
            listOf<MaskedEmailChange>(MaskedEmailChange.BatchUpserted(listOf(patchedM1), accountGeneration = 0L)),
            changes,
        )
        coVerify(exactly = 0) { jmapApi.getMaskedEmailsWithState(any()) }
        coVerify(exactly = 0) { jmapApi.getMaskedEmailChanges(any(), any()) }
    }

    @Test
    fun `archiveMaskedEmails patches cache and emits single BatchUpserted`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val archivedM1 = domainMask("m1", state = EmailState.DELETED)
        val archivedM2 = domainMask("m2", state = EmailState.DELETED)
        every { cache.patchAll(any(), any()) } returns listOf(archivedM1, archivedM2)
        coEvery { jmapApi.updateMaskedEmails("tok", any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1", "m2"), failedIds = emptySet()),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        repo.archiveMaskedEmails(listOf("m1", "m2")).getOrThrow()

        assertEquals(
            listOf<MaskedEmailChange>(MaskedEmailChange.BatchUpserted(listOf(archivedM1, archivedM2), accountGeneration = 0L)),
            changes,
        )
        verify(exactly = 1) {
            cache.patchAll(
                any(),
                match {
                    it.keys == setOf("m1", "m2") &&
                        it["m1"]?.state == EmailState.DELETED &&
                        it["m2"]?.state == EmailState.DELETED
                },
            )
        }
    }

    @Test
    fun `updateMaskedEmails falls back to FullRefresh when cache patchAll misses`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        every { cache.patchAll(any(), any()) } returns null
        coEvery { jmapApi.updateMaskedEmails("tok", any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1", "m2"), failedIds = emptySet()),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        repo.updateMaskedEmails(
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                "m2" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()

        assertEquals(listOf<MaskedEmailChange>(MaskedEmailChange.FullRefresh(accountGeneration = 0L)), changes)
    }

    @Test
    fun `bulk update of 75 masks runs ceil(K over 50) JMAP requests with zero follow-up syncs and one encrypted write`() = runTest {
        val totalMasks = 75
        val tempDir = Files.createTempDirectory("fastmask-repo-bulk-test").toFile()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val encryptCount = AtomicInteger(0)
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val delegateCrypto = AesGcmEnvelopeCipher(keyProvider = { key })
            val countingCrypto = object : AesGcmCrypto {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    encryptCount.incrementAndGet()
                    return delegateCrypto.encrypt(plaintext, associatedData)
                }

                override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                    delegateCrypto.decrypt(envelope, associatedData)

                override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                    delegateCrypto.hasEnvelopeHeader(bytes)
            }
            val failingLegacy = object : LegacyCacheReader {
                override fun readBytes(file: File): ByteArray =
                    throw GeneralSecurityException("No legacy file")
            }
            val realCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = testScope,
                ioDispatcher = dispatcher,
                crypto = countingCrypto,
                legacyReader = failingLegacy,
            )

            val observedMethods = mutableListOf<List<String>>()
            val service = object : JmapService {
                override suspend fun getSession(url: String, authHeader: String): JmapSession = JmapSession(
                    apiUrl = "https://api.fastmail.com/jmap/api/",
                    primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-1"),
                    accounts = emptyMap(),
                )

                override suspend fun executeMethod(
                    url: String,
                    authHeader: String,
                    request: JmapRequest,
                ): JmapResponse {
                    observedMethods += request.methodCalls.map { (it[0] as JsonPrimitive).content }
                    val responses = request.methodCalls.map { call ->
                        val name = (call[0] as JsonPrimitive).content
                        val args = call[1] as kotlinx.serialization.json.JsonObject
                        val callId = (call[2] as JsonPrimitive).content
                        when (name) {
                            "MaskedEmail/get" -> buildJsonArray {
                                add(JsonPrimitive("MaskedEmail/get"))
                                add(buildJsonObject {
                                    put("accountId", "acc-1")
                                    put("state", "s1")
                                    put("list", buildJsonArray {
                                        for (i in 1..totalMasks) {
                                            add(buildJsonObject {
                                                put("id", "m$i")
                                                put("email", "m$i@fastmail.com")
                                                put("state", "enabled")
                                            })
                                        }
                                    })
                                })
                                add(JsonPrimitive(callId))
                            }
                            "MaskedEmail/set" -> {
                                val updateObj = args["update"] as kotlinx.serialization.json.JsonObject
                                buildJsonArray {
                                    add(JsonPrimitive("MaskedEmail/set"))
                                    add(buildJsonObject {
                                        put("accountId", "acc-1")
                                        put("oldState", "s1")
                                        put("newState", "s2")
                                        put("updated", buildJsonObject {
                                            for (id in updateObj.keys) {
                                                put(id, kotlinx.serialization.json.JsonNull)
                                            }
                                        })
                                    })
                                    add(JsonPrimitive(callId))
                                }
                            }
                            else -> error("Unexpected JMAP method: $name")
                        }
                    }
                    return JmapResponse(methodResponses = responses)
                }
            }

            val realApi = JmapApi(
                service,
                Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false },
            )
            every { tokenStorage.getToken() } returns "tok"
            val realRepo = MaskedEmailRepositoryImpl(
                jmapApi = realApi,
                tokenStorage = tokenStorage,
                cache = realCache,
                ioDispatcher = dispatcher,
                appScope = testScope,
                reviewTrigger = reviewTrigger,
                sessionRepository = sessionRepository,
            )
            val uiState = MutableStateFlow(MaskedEmailListUiState())
            val coordinator = ListSyncCoordinator(
                scope = testScope,
                maskedEmailRepository = realRepo,
                defaultDispatcher = dispatcher,
                uiState = uiState,
                clockMillis = { 1_000L },
            )

            // Initial load seeds cache and list with 75 enabled masks.
            coordinator.start()
            testScheduler.advanceUntilIdle()
            realCache.awaitPendingWrites()
            assertEquals("uiState.error=${uiState.value.error}", totalMasks, coordinator.emailsFlow.value.emails.size)
            assertEquals(1, encryptCount.get())
            observedMethods.clear()
            encryptCount.set(0)

            // Bulk disable all 75 masks: ceil(75 / 50) = 2 MaskedEmail/set requests, 0 get/changes calls, 1 disk write.
            val updates = (1..totalMasks).associate { i ->
                "m$i" to UpdateMaskedEmailParams(state = EmailState.DISABLED)
            }
            val result = realRepo.updateMaskedEmails(updates).getOrThrow()
            testScheduler.advanceUntilIdle()
            realCache.awaitPendingWrites()

            assertEquals(totalMasks, result.succeededIds.size)
            assertTrue(result.failedIds.isEmpty())
            assertEquals(
                listOf(listOf("MaskedEmail/set"), listOf("MaskedEmail/set")),
                observedMethods,
            )
            assertEquals(1, encryptCount.get())
            assertTrue(coordinator.emailsFlow.value.emails.all { it.state == EmailState.DISABLED })
        } finally {
            testScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            tempDir.deleteRecursively()
        }
    }

    // --- RFC 8620 delta sync -----------------------------------------------

    @Test
    fun `delta sync with no changes keeps cached masks and skips full fetch`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val existing = listOf(domainMask("m1"), domainMask("m2"))
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = existing, cachedAt = Instant.EPOCH),
            jmapState = "s10",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s10") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s10",
                    newState = "s10",
                    hasMoreChanges = false,
                ),
                created = emptyList(),
                updated = emptyList(),
            ),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(existing, result)
        assertSame(existing, result)
        assertEquals("s10", lastSynced?.jmapState)
        assertEquals(true, lastSynced?.unchanged)
        coVerify(exactly = 1) { jmapApi.getMaskedEmailChanges("tok", "s10") }
        coVerify(exactly = 0) { jmapApi.getMaskedEmailsWithState(any()) }
    }

    @Test
    fun `delta sync with empty mask changes but changed or blank jmapState marks unchanged false`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        val existing = listOf(domainMask("m1"), domainMask("m2"))
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = existing, cachedAt = Instant.EPOCH),
            jmapState = "s10",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s10") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s10",
                    newState = "s11",
                    hasMoreChanges = false,
                ),
                created = emptyList(),
                updated = emptyList(),
            ),
        )

        val advancedResult = repo.getMaskedEmails().getOrThrow()

        assertSame(existing, advancedResult)
        assertEquals("s11", lastSynced?.jmapState)
        assertEquals(false, lastSynced?.unchanged)

        coEvery { jmapApi.getMaskedEmailChanges("tok", "s10") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s10",
                    newState = "",
                    hasMoreChanges = false,
                ),
                created = emptyList(),
                updated = emptyList(),
            ),
        )

        val blankStateResult = repo.getMaskedEmails().getOrThrow()

        assertSame(existing, blankStateResult)
        assertNull(lastSynced?.jmapState)
        assertEquals(false, lastSynced?.unchanged)
    }

    @Test
    fun `benchmark 500-mask empty delta sync skips encryption while updating freshness`() = runBlocking {
        val totalMasks = 500
        val iterations = 10
        val tempDir = Files.createTempDirectory("fastmask-empty-delta-bench").toFile()
        val benchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val encryptCount = AtomicInteger(0)
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val delegateCrypto = AesGcmEnvelopeCipher(keyProvider = { key })
            val countingCrypto = object : AesGcmCrypto {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    encryptCount.incrementAndGet()
                    return delegateCrypto.encrypt(plaintext, associatedData)
                }

                override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                    delegateCrypto.decrypt(envelope, associatedData)

                override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                    delegateCrypto.hasEnvelopeHeader(bytes)
            }
            val failingLegacy = object : LegacyCacheReader {
                override fun readBytes(file: File): ByteArray =
                    throw GeneralSecurityException("No legacy file")
            }
            val realCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = benchScope,
                ioDispatcher = Dispatchers.IO,
                crypto = countingCrypto,
                legacyReader = failingLegacy,
            )

            val service = object : JmapService {
                override suspend fun getSession(url: String, authHeader: String): JmapSession = JmapSession(
                    apiUrl = "https://api.fastmail.com/jmap/api/",
                    primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-1"),
                    accounts = emptyMap(),
                )

                override suspend fun executeMethod(
                    url: String,
                    authHeader: String,
                    request: JmapRequest,
                ): JmapResponse {
                    val responses = request.methodCalls.map { call ->
                        val name = (call[0] as JsonPrimitive).content
                        val callId = (call[2] as JsonPrimitive).content
                        when (name) {
                            "MaskedEmail/get" -> {
                                val args = call[1] as kotlinx.serialization.json.JsonObject
                                val isDeltaRef = "#ids" in args
                                buildJsonArray {
                                    add(JsonPrimitive("MaskedEmail/get"))
                                    add(buildJsonObject {
                                        put("accountId", "acc-1")
                                        put("state", "s1")
                                        put("list", buildJsonArray {
                                            if (!isDeltaRef) {
                                                for (i in 1..totalMasks) {
                                                    add(buildJsonObject {
                                                        put("id", "m$i")
                                                        put("email", "m$i@fastmail.com")
                                                        put("state", "enabled")
                                                        put("forDomain", "https://example$i.com")
                                                        put("description", "mask description $i")
                                                    })
                                                }
                                            }
                                        })
                                    })
                                    add(JsonPrimitive(callId))
                                }
                            }
                            "MaskedEmail/changes" -> buildJsonArray {
                                add(JsonPrimitive("MaskedEmail/changes"))
                                add(buildJsonObject {
                                    put("accountId", "acc-1")
                                    put("oldState", "s1")
                                    put("newState", "s1")
                                    put("hasMoreChanges", false)
                                    put("created", buildJsonArray {})
                                    put("updated", buildJsonArray {})
                                    put("destroyed", buildJsonArray {})
                                })
                                add(JsonPrimitive(callId))
                            }
                            else -> error("Unexpected JMAP method: $name")
                        }
                    }
                    return JmapResponse(methodResponses = responses)
                }
            }

            val realApi = JmapApi(
                service,
                Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false },
            )
            every { tokenStorage.getToken() } returns "tok"
            val realRepo = MaskedEmailRepositoryImpl(
                jmapApi = realApi,
                tokenStorage = tokenStorage,
                cache = realCache,
                ioDispatcher = Dispatchers.IO,
                appScope = benchScope,
                reviewTrigger = reviewTrigger,
                sessionRepository = sessionRepository,
            )

            // Seed 500-mask snapshot.
            val seeded = realRepo.getMaskedEmails().getOrThrow()
            realCache.awaitPendingWrites()
            assertEquals(totalMasks, seeded.size)
            assertEquals(1, encryptCount.get())

            val emissions = AtomicInteger(0)
            val collector = benchScope.launch(Dispatchers.Unconfined) {
                realRepo.cachedSnapshotUpdates.collect { emissions.incrementAndGet() }
            }
            try {
                // Warmup + measure BEFORE (previous behavior: O(N) LinkedHashMap rebuild + unconditional publishAndEnqueue).
                val ownerKey = "tok".sha256Hex()
                realRepo.getMaskedEmails().getOrThrow()
                realCache.awaitPendingWrites()

                encryptCount.set(0)
                emissions.set(0)
                val beforeElapsedNs = measureNanoTime {
                    repeat(iterations) {
                        realCache.refreshWithState(owner = ownerKey) { current ->
                            val cached = requireNotNull(current)
                            val byId = LinkedHashMap<String, MaskedEmail>(cached.masks.masks.size)
                            for (mask in cached.masks.masks) {
                                byId[mask.id] = mask
                            }
                            realApi.getMaskedEmailChanges("tok", sinceState = requireNotNull(cached.jmapState)).getOrThrow()
                            Result.success(
                                SyncedMasks(
                                    masks = byId.values.toList(),
                                    jmapState = cached.jmapState,
                                    unchanged = false,
                                ),
                            )
                        }.getOrThrow()
                        realCache.awaitPendingWrites()
                    }
                }
                val beforeEncrypts = encryptCount.get()
                val beforeEmissions = emissions.get()

                // Measure AFTER (actual MaskedEmailRepositoryImpl.getMaskedEmails with lazy map + unchanged short-circuit).
                encryptCount.set(0)
                emissions.set(0)
                val afterElapsedNs = measureNanoTime {
                    repeat(iterations) {
                        val masks = realRepo.getMaskedEmails().getOrThrow()
                        assertEquals(totalMasks, masks.size)
                        realCache.awaitPendingWrites()
                    }
                }
                val afterEncrypts = encryptCount.get()
                val afterEmissions = emissions.get()

                val beforeAvgUs = (beforeElapsedNs / iterations) / 1_000L
                val afterAvgUs = (afterElapsedNs / iterations) / 1_000L
                println(
                    "BENCHMARK 500-mask empty delta ($iterations runs): " +
                        "BEFORE avg=${beforeAvgUs}us encrypts=$beforeEncrypts emissions=$beforeEmissions | " +
                        "AFTER avg=${afterAvgUs}us encrypts=$afterEncrypts emissions=$afterEmissions",
                )

                assertEquals(iterations, beforeEncrypts)
                assertEquals(iterations, beforeEmissions)
                assertEquals(0, afterEncrypts)
                assertEquals(iterations, afterEmissions)
                // The two times are printed only: which run is faster depends on the load of the machine.
            } finally {
                collector.cancel()
            }
        } finally {
            benchScope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `unchanged delta sync updates cached freshness across offline failure and cold restart`() = runBlocking {
        val tempDir = Files.createTempDirectory("fastmask-freshness-restart").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val encryptCount = AtomicInteger(0)
            val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            val baseCrypto = AesGcmEnvelopeCipher(keyProvider = { key })
            val countingCrypto = object : AesGcmCrypto {
                override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                    encryptCount.incrementAndGet()
                    return baseCrypto.encrypt(plaintext, associatedData)
                }

                override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                    baseCrypto.decrypt(envelope, associatedData)

                override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                    baseCrypto.hasEnvelopeHeader(bytes)
            }
            val failingLegacy = object : LegacyCacheReader {
                override fun readBytes(file: File): ByteArray =
                    throw GeneralSecurityException("No legacy file")
            }
            val realCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = countingCrypto,
                legacyReader = failingLegacy,
            )
            val seededTime = Instant.parse("2026-01-01T10:00:00Z")
            val ownerKey = "tok".sha256Hex()
            val seededMask = domainMask("m1")
            realCache.refreshWithState(owner = ownerKey, now = seededTime) {
                Result.success(SyncedMasks(masks = listOf(seededMask), jmapState = "s1"))
            }.getOrThrow()
            realCache.awaitPendingWrites()
            assertEquals(1, encryptCount.get())

            every { tokenStorage.getToken() } returns "tok"
            coEvery { jmapApi.getMaskedEmailChanges("tok", "s1") } returns Result.success(
                MaskedEmailChangesResult.Delta(
                    changes = MaskedEmailChangesResponse(
                        oldState = "s1",
                        newState = "s1",
                        hasMoreChanges = false,
                    ),
                    created = emptyList(),
                    updated = emptyList(),
                ),
            )

            val realRepo = MaskedEmailRepositoryImpl(
                jmapApi = jmapApi,
                tokenStorage = tokenStorage,
                cache = realCache,
                ioDispatcher = Dispatchers.IO,
                appScope = scope,
                reviewTrigger = reviewTrigger,
                sessionRepository = sessionRepository,
            )

            val emissions = AtomicInteger(0)
            val collector = scope.launch(Dispatchers.Unconfined) {
                realRepo.cachedSnapshotUpdates.collect { emissions.incrementAndGet() }
            }
            try {
                // 1. Unchanged sync succeeds: no re-encryption, widget update emitted, cachedAt advances.
                val synced = realRepo.getMaskedEmails().getOrThrow()
                realCache.awaitPendingWrites()
                assertEquals(listOf(seededMask), synced)
                assertEquals(1, encryptCount.get())
                assertEquals(1, emissions.get())

                val afterSync = requireNotNull(realRepo.cachedMaskedEmails())
                assertTrue(
                    "cachedAt (${afterSync.cachedAt}) must advance past initial contentUpdatedAt ($seededTime)",
                    afterSync.cachedAt.isAfter(seededTime),
                )
                assertEquals(seededTime, afterSync.contentUpdatedAt)

                // 2. Subsequent offline sync fails; cold restart still serves the validated freshness timestamp.
                coEvery { jmapApi.getMaskedEmailChanges("tok", "s1") } returns Result.failure(
                    java.io.IOException("offline"),
                )
                assertTrue(realRepo.getMaskedEmails().isFailure)

                val coldCache = MaskedEmailCache(
                    filesDirProvider = { tempDir },
                    appScope = scope,
                    ioDispatcher = Dispatchers.IO,
                    crypto = baseCrypto,
                    legacyReader = failingLegacy,
                )
                val coldRepo = MaskedEmailRepositoryImpl(
                    jmapApi = jmapApi,
                    tokenStorage = tokenStorage,
                    cache = coldCache,
                    ioDispatcher = Dispatchers.IO,
                    appScope = scope,
                    reviewTrigger = reviewTrigger,
                    sessionRepository = sessionRepository,
                )
                assertTrue(coldRepo.getMaskedEmails().isFailure)
                val coldCached = requireNotNull(coldRepo.cachedMaskedEmails())
                assertEquals(listOf(seededMask), coldCached.masks)
                assertEquals(afterSync.cachedAt.toEpochMilli(), coldCached.cachedAt.toEpochMilli())
                assertEquals(seededTime, coldCached.contentUpdatedAt)
            } finally {
                collector.cancel()
            }
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `delta sync merges created, updated, and destroyed preserving existing order`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(
                masks = listOf(
                    domainMask("m1", description = "old-1"),
                    domainMask("m2", description = "keep-2"),
                    domainMask("m3", description = "gone-3"),
                ),
                cachedAt = Instant.EPOCH,
            ),
            jmapState = "s10",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s10") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s10",
                    newState = "s11",
                    hasMoreChanges = false,
                    created = listOf("m4"),
                    updated = listOf("m1"),
                    destroyed = listOf("m3"),
                ),
                created = listOf(dto(id = "m4", description = "new-4")),
                updated = listOf(dto(id = "m1", description = "updated-1", state = EmailState.DISABLED)),
            ),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m1", "m2", "m4"), result.map { it.id })
        assertEquals("updated-1", result[0].description)
        assertEquals(EmailState.DISABLED, result[0].state)
        assertEquals("keep-2", result[1].description)
        assertEquals("new-4", result[2].description)
        assertEquals("s11", lastSynced?.jmapState)
        assertEquals(false, lastSynced?.unchanged)
    }

    @Test
    fun `cached snapshot with null jmapState upgrades via full fetch`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("old")), cachedAt = Instant.EPOCH),
            jmapState = null,
        )
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(id = "m1"), state = "s20"),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m1"), result.map { it.id })
        assertEquals("s20", lastSynced?.jmapState)
        coVerify(exactly = 0) { jmapApi.getMaskedEmailChanges(any(), any()) }
        coVerify(exactly = 1) { jmapApi.getMaskedEmailsWithState("tok") }
    }

    @Test
    fun `cannotCalculateChanges falls back cleanly to full fetch`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("m1")), cachedAt = Instant.EPOCH),
            jmapState = "stale",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "stale") } returns Result.success(
            MaskedEmailChangesResult.CannotCalculateChanges,
        )
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(id = "m1"), dto(id = "m2"), state = "s99"),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m1", "m2"), result.map { it.id })
        assertEquals("s99", lastSynced?.jmapState)
        coVerify(exactly = 1) { jmapApi.getMaskedEmailChanges("tok", "stale") }
        coVerify(exactly = 1) { jmapApi.getMaskedEmailsWithState("tok") }
    }

    @Test
    fun `hasMoreChanges paginates in order until complete`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("m1")), cachedAt = Instant.EPOCH),
            jmapState = "s1",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s1") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s1",
                    newState = "s2",
                    hasMoreChanges = true,
                    created = listOf("m2"),
                ),
                created = listOf(dto(id = "m2", description = "v1")),
                updated = emptyList(),
            ),
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s2") } returns Result.success(
            MaskedEmailChangesResult.Delta(
                changes = MaskedEmailChangesResponse(
                    oldState = "s2",
                    newState = "s3",
                    hasMoreChanges = false,
                    updated = listOf("m2"),
                    destroyed = listOf("m1"),
                ),
                created = emptyList(),
                updated = listOf(dto(id = "m2", description = "v2")),
            ),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m2"), result.map { it.id })
        assertEquals("v2", result.single().description)
        assertEquals("s3", lastSynced?.jmapState)
        coVerify(exactly = 0) { jmapApi.getMaskedEmailsWithState(any()) }
    }

    @Test
    fun `hasMoreChanges exceeding page cap falls back to full fetch`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("m1")), cachedAt = Instant.EPOCH),
            jmapState = "s0",
        )
        for (page in 0 until 5) {
            coEvery { jmapApi.getMaskedEmailChanges("tok", "s$page") } returns Result.success(
                MaskedEmailChangesResult.Delta(
                    changes = MaskedEmailChangesResponse(
                        oldState = "s$page",
                        newState = "s${page + 1}",
                        hasMoreChanges = true,
                    ),
                    created = emptyList(),
                    updated = emptyList(),
                ),
            )
        }
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(id = "m-full"), state = "s100"),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m-full"), result.map { it.id })
        assertEquals("s100", lastSynced?.jmapState)
        coVerify(exactly = 5) { jmapApi.getMaskedEmailChanges("tok", any()) }
        coVerify(exactly = 1) { jmapApi.getMaskedEmailsWithState("tok") }
    }

    @Test
    fun `network failure during delta sync fails instead of returning stale cache`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("m1")), cachedAt = Instant.EPOCH),
            jmapState = "s10",
        )
        val offline = java.io.IOException("offline")
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s10") } returns Result.failure(offline)

        val result = repo.getMaskedEmails()

        assertEquals(offline, result.exceptionOrNull())
        coVerify(exactly = 0) { jmapApi.getMaskedEmailsWithState(any()) }
    }

    @Test
    fun `unknownMethod falls back cleanly to full fetch`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        cachedSnapshot = CachedSnapshotState(
            masks = CachedMasks(masks = listOf(domainMask("m1")), cachedAt = Instant.EPOCH),
            jmapState = "s1",
        )
        coEvery { jmapApi.getMaskedEmailChanges("tok", "s1") } returns Result.success(
            MaskedEmailChangesResult.Unsupported,
        )
        coEvery { jmapApi.getMaskedEmailsWithState("tok") } returns Result.success(
            getResponse(dto(id = "m1"), dto(id = "m2"), state = "s2"),
        )

        val result = repo.getMaskedEmails().getOrThrow()

        assertEquals(listOf("m1", "m2"), result.map { it.id })
        assertEquals("s2", lastSynced?.jmapState)
        coVerify(exactly = 1) { jmapApi.getMaskedEmailChanges("tok", "s1") }
        coVerify(exactly = 1) { jmapApi.getMaskedEmailsWithState("tok") }
    }

    @Test
    fun `subsequent refreshes recover cleanly against a server offering only documented MaskedEmail methods`() = runTest {
        var serverState = "s1"
        var serverMaskIds = listOf("m1")
        val observedMethods = mutableListOf<List<String>>()

        // Simulates a server implementing only Fastmail's documented MaskedEmail/get
        // and MaskedEmail/set methods, returning unknownMethod for MaskedEmail/changes.
        val documentedOnlyService = object : JmapService {
            override suspend fun getSession(url: String, authHeader: String): JmapSession = JmapSession(
                apiUrl = "https://api.fastmail.com/jmap/api/",
                primaryAccounts = mapOf(FastmailEndpoints.MASKED_EMAIL_CAPABILITY to "acc-1"),
                accounts = emptyMap(),
            )

            override suspend fun executeMethod(
                url: String,
                authHeader: String,
                request: JmapRequest,
            ): JmapResponse {
                val methods = request.methodCalls.map { (it[0] as JsonPrimitive).content }
                observedMethods += methods
                val responses = request.methodCalls.map { call ->
                    val name = (call[0] as JsonPrimitive).content
                    val callId = (call[2] as JsonPrimitive).content
                    when (name) {
                        "MaskedEmail/get" -> {
                            val args = call[1] as kotlinx.serialization.json.JsonObject
                            if ("#ids" in args) {
                                buildJsonArray {
                                    add(JsonPrimitive("error"))
                                    add(buildJsonObject { put("type", "resultReference") })
                                    add(JsonPrimitive(callId))
                                }
                            } else {
                                buildJsonArray {
                                    add(JsonPrimitive("MaskedEmail/get"))
                                    add(buildJsonObject {
                                        put("accountId", "acc-1")
                                        put("state", serverState)
                                        put("list", buildJsonArray {
                                            serverMaskIds.forEach { id ->
                                                add(buildJsonObject {
                                                    put("id", id)
                                                    put("email", "$id@fastmail.com")
                                                    put("state", "enabled")
                                                })
                                            }
                                        })
                                    })
                                    add(JsonPrimitive(callId))
                                }
                            }
                        }
                        else -> buildJsonArray {
                            add(JsonPrimitive("error"))
                            add(buildJsonObject { put("type", "unknownMethod") })
                            add(JsonPrimitive(callId))
                        }
                    }
                }
                return JmapResponse(methodResponses = responses)
            }
        }

        val realApi = JmapApi(
            documentedOnlyService,
            Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false },
        )
        var persisted: CachedSnapshotState? = null
        val localCache = mockk<MaskedEmailCache>(relaxed = true)
        coEvery { localCache.refreshWithState(any(), any(), any()) } coAnswers {
            val result = thirdArg<FetchMasksWithState>().invoke(persisted)
            result.onSuccess { synced ->
                persisted = CachedSnapshotState(
                    masks = CachedMasks(masks = synced.masks, cachedAt = Instant.EPOCH),
                    jmapState = synced.jmapState,
                )
            }.map { it.masks }
        }
        every { tokenStorage.getToken() } returns "tok"
        val realRepo = MaskedEmailRepositoryImpl(
            realApi,
            tokenStorage,
            localCache,
            UnconfinedTestDispatcher(),
            appScope,
            reviewTrigger,
            sessionRepository,
        )

        // 1. Initial full refresh succeeds and caches state "s1".
        assertEquals(listOf("m1"), realRepo.getMaskedEmails().getOrThrow().map { it.id })
        assertEquals("s1", persisted?.jmapState)

        // 2. Subsequent refresh hits unknownMethod on /changes and recovers via /get.
        serverState = "s2"
        serverMaskIds = listOf("m1", "m2")
        assertEquals(listOf("m1", "m2"), realRepo.getMaskedEmails().getOrThrow().map { it.id })

        // 3. Further refreshes skip /changes and go directly to /get in a single round trip.
        serverState = "s3"
        serverMaskIds = listOf("m1", "m2", "m3")
        assertEquals(listOf("m1", "m2", "m3"), realRepo.getMaskedEmails().getOrThrow().map { it.id })

        assertEquals(
            listOf(
                listOf("MaskedEmail/get"),
                listOf("MaskedEmail/changes", "MaskedEmail/get", "MaskedEmail/get"),
                listOf("MaskedEmail/get"),
                listOf("MaskedEmail/get"),
            ),
            observedMethods,
        )
    }

    @Test
    fun `createMaskedEmail notifies reviewTrigger once on success`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.createMaskedEmail("tok", any()) } returns Result.success(dto(id = "created-1"))

        val result = repo.createMaskedEmail(CreateMaskedEmailParams())

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { reviewTrigger.onMaskCreated() }
    }

    @Test
    fun `createMaskedEmail does not notify reviewTrigger on failure`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.createMaskedEmail("tok", any()) } returns Result.failure(RuntimeException("boom"))

        val result = repo.createMaskedEmail(CreateMaskedEmailParams())

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }
    }

    @Test
    fun `createMaskedEmail neither fails nor delays when reviewTrigger throws or suspends`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.createMaskedEmail("tok", any()) } returns Result.success(dto(id = "created-2"))

        val throwingTrigger = object : ReviewTrigger {
            override suspend fun onMaskCreated() {
                throw IllegalStateException("DataStore corrupted")
            }
        }
        val throwingRepo = MaskedEmailRepositoryImpl(
            jmapApi,
            tokenStorage,
            cache,
            UnconfinedTestDispatcher(),
            appScope,
            throwingTrigger,
            sessionRepository,
        )
        assertTrue(throwingRepo.createMaskedEmail(CreateMaskedEmailParams()).isSuccess)

        val gate = CompletableDeferred<Unit>()
        val slowTrigger = object : ReviewTrigger {
            override suspend fun onMaskCreated() {
                gate.await()
            }
        }
        val slowRepo = MaskedEmailRepositoryImpl(
            jmapApi,
            tokenStorage,
            cache,
            UnconfinedTestDispatcher(),
            appScope,
            slowTrigger,
            sessionRepository,
        )
        // Must return immediately even while slowTrigger is still suspended.
        assertTrue(slowRepo.createMaskedEmail(CreateMaskedEmailParams()).isSuccess)
        gate.complete(Unit)
    }

    @Test
    fun `destroyMaskedEmails removes succeeded ids from cache and emits BatchDestroyed`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.deleteMaskedEmails("tok", any(), any(), any()) } returns Result.success(
            BatchMutationResult(succeededIds = setOf("m1"), failedIds = setOf("m2")),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.destroyMaskedEmails(listOf("m1", "m2")).getOrThrow()

        assertEquals(setOf("m1"), result.succeededIds)
        assertEquals(setOf("m2"), result.failedIds)
        coVerify(exactly = 1) { cache.removeAll("tok".sha256Hex(), setOf("m1")) }
        assertEquals(
            listOf(MaskedEmailChange.BatchDestroyed(setOf("m1"), accountGeneration = 0L)),
            changes,
        )
    }

    @Test
    fun `blocked account A destroy rejected after sign-out and account B sign-in with colliding IDs`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val delayedIo = StandardTestDispatcher(testScheduler)
        val delayedScope = CoroutineScope(SupervisorJob() + delayedIo)
        val delayedRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = delayedIo,
            appScope = delayedScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { delayedRepo.changes.collect { changes += it } }

        // Start A's destroy while delayedIo has not dispatched the appScope worker yet.
        val deferredBulk = launch(UnconfinedTestDispatcher(testScheduler)) {
            val result = delayedRepo.destroyMaskedEmails(listOf("m1", "m2"))
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is StaleAccountException)
        }
        val deferredSingle = launch(UnconfinedTestDispatcher(testScheduler)) {
            val result = delayedRepo.destroyMaskedEmail("m1")
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is StaleAccountException)
        }

        // Before the delayed worker runs, A signs out and B signs in with colliding IDs.
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        testScheduler.advanceUntilIdle()
        deferredBulk.join()
        deferredSingle.join()
        delayedScope.cancel()

        // Neither B's token nor A's token may invoke remote destroy, and B's cache/events stay untouched.
        coVerify(exactly = 0) { jmapApi.deleteMaskedEmails(any(), any(), any(), any()) }
        coVerify(exactly = 0) { jmapApi.deleteMaskedEmail(any(), any(), any()) }
        coVerify(exactly = 0) { cache.removeAll(any(), any()) }
        coVerify(exactly = 0) { cache.remove(any(), any()) }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `in-flight account A destroy completing after account B sign-in does not mutate B cache or emit BatchDestroyed`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val gate = CompletableDeferred<Unit>()
        coEvery { jmapApi.deleteMaskedEmails("token-account-a", any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = emptySet()))
        }
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val job = launch { repo.destroyMaskedEmails(listOf("m1")) }
        runCurrent()

        // Account switches from A to B while A's destroy is in flight.
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        gate.complete(Unit)
        job.join()

        coVerify(exactly = 0) { cache.removeAll(any(), any()) }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `destroyMaskedEmails emits FullRefresh when batch has unknown outcomes`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.deleteMaskedEmails("tok", any(), any(), any()) } returns Result.success(
            BatchMutationResult(
                succeededIds = setOf("m1"),
                failedIds = setOf("m3"),
                unknownIds = setOf("m2"),
            ),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.destroyMaskedEmails(listOf("m1", "m2", "m3")).getOrThrow()

        assertEquals(setOf("m1"), result.succeededIds)
        assertEquals(setOf("m3"), result.failedIds)
        assertEquals(setOf("m2"), result.unknownIds)
        coVerify(exactly = 1) { cache.removeAll("tok".sha256Hex(), setOf("m1")) }
        assertEquals(
            listOf(
                MaskedEmailChange.BatchDestroyed(setOf("m1"), accountGeneration = 0L),
                MaskedEmailChange.FullRefresh(accountGeneration = 0L),
            ),
            changes,
        )
    }

    @Test
    fun `destroyMaskedEmails emits FullRefresh when batch has unknown outcomes and zero confirmed successes`() = runTest {
        every { tokenStorage.getToken() } returns "tok"
        coEvery { jmapApi.deleteMaskedEmails("tok", any(), any(), any()) } returns Result.success(
            BatchMutationResult(
                succeededIds = emptySet(),
                failedIds = setOf("m3"),
                unknownIds = setOf("m1", "m2"),
            ),
        )
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.destroyMaskedEmails(listOf("m1", "m2", "m3")).getOrThrow()

        assertTrue(result.succeededIds.isEmpty())
        assertEquals(setOf("m1", "m2"), result.unknownIds)
        assertEquals(setOf("m3"), result.failedIds)
        coVerify(exactly = 0) { cache.removeAll(any(), any()) }
        assertEquals(listOf<MaskedEmailChange>(MaskedEmailChange.FullRefresh(accountGeneration = 0L)), changes)
    }

    @Test
    fun `destroyMaskedEmail passes accepted-account guard that rejects stale account before delete or reconciliation`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val guardSlot = slot<suspend () -> Unit>()
        coEvery {
            jmapApi.deleteMaskedEmail("token-account-a", "m1", capture(guardSlot))
        } coAnswers {
            // Simulate account switch between initial destroy timeout and reconciliation call.
            sessionRepository.signOut()
            currentToken = "token-account-b"
            sessionRepository.signIn("token-account-b")
            runCatching { guardSlot.captured.invoke() }
        }
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val result = repo.destroyMaskedEmail("m1")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is StaleAccountException)
        coVerify(exactly = 0) { cache.remove(any(), any()) }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `in-flight createMaskedEmail completing after enterDemo skips cache, reviewTrigger, and changes`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val gate = CompletableDeferred<Unit>()
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } coAnswers {
            gate.await()
            Result.success(dto(id = "alice-1", email = "private.alice@fastmail.com"))
        }
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        var result: Result<MaskedEmail>? = null
        val job = launch { result = repo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "example.com")) }
        runCurrent()

        currentToken = null
        sessionRepository.enterDemo()

        gate.complete(Unit)
        job.join()

        val error = result?.exceptionOrNull()
        assertTrue("Stale create must fail closed with StaleAccountException", error is StaleAccountException)
        assertFalse(
            "StaleAccountException must preserve unknown/non-definitive semantics",
            error!!.isDefinitiveRejection(),
        )
        coVerify(exactly = 0) { cache.upsert(any(), any()) }
        coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `in-flight createMaskedEmail completing after signOut or account switch skips cache, reviewTrigger, and changes`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val signOutGate = CompletableDeferred<Unit>()
        val switchGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } coAnswers {
            signOutGate.await()
            Result.success(dto(id = "alice-signout", email = "alice.signout@fastmail.com"))
        }
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        val signOutJob = launch { repo.createMaskedEmail(CreateMaskedEmailParams()) }
        runCurrent()
        currentToken = null
        sessionRepository.signOut()
        signOutGate.complete(Unit)
        signOutJob.join()

        // Sign back in as Account A, start a create, then switch to Account B.
        currentToken = "token-account-a"
        sessionRepository.signIn("token-account-a")
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } coAnswers {
            switchGate.await()
            Result.success(dto(id = "alice-switch", email = "alice.switch@fastmail.com"))
        }
        val switchJob = launch { repo.createMaskedEmail(CreateMaskedEmailParams()) }
        runCurrent()
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")
        switchGate.complete(Unit)
        switchJob.join()

        coVerify(exactly = 0) { cache.upsert(any(), any()) }
        coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `in-flight updateMaskedEmail and archiveMaskedEmail completing after enterDemo, signOut, or account switch skip cache and changes`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        // 1. updateMaskedEmail across enterDemo()
        val demoGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmail("token-account-a", "m1", any()) } coAnswers {
            demoGate.await()
            Result.success(dto(id = "m1", state = EmailState.DISABLED))
        }
        val updateDemoJob = launch { repo.updateMaskedEmail("m1", UpdateMaskedEmailParams(state = EmailState.DISABLED)) }
        runCurrent()
        currentToken = null
        sessionRepository.enterDemo()
        demoGate.complete(Unit)
        updateDemoJob.join()

        // 2. archiveMaskedEmail across signOut()
        currentToken = "token-account-a"
        sessionRepository.signIn("token-account-a")
        val signOutGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmail("token-account-a", "m2", any()) } coAnswers {
            signOutGate.await()
            Result.success(dto(id = "m2", state = EmailState.DELETED))
        }
        val archiveSignOutJob = launch { repo.archiveMaskedEmail("m2") }
        runCurrent()
        currentToken = null
        sessionRepository.signOut()
        signOutGate.complete(Unit)
        archiveSignOutJob.join()

        // 3. updateMaskedEmail + archiveMaskedEmail across Account A -> Account B switch
        currentToken = "token-account-a"
        sessionRepository.signIn("token-account-a")
        val switchGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmail("token-account-a", any(), any()) } coAnswers {
            switchGate.await()
            Result.success(dto(id = secondArg(), state = EmailState.DELETED))
        }
        val updateSwitchJob = launch { repo.updateMaskedEmail("m3", UpdateMaskedEmailParams(state = EmailState.DISABLED)) }
        val archiveSwitchJob = launch { repo.archiveMaskedEmail("m4") }
        runCurrent()
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")
        switchGate.complete(Unit)
        updateSwitchJob.join()
        archiveSwitchJob.join()

        coVerify(exactly = 0) { cache.upsert(any(), any()) }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `in-flight updateMaskedEmails and archiveMaskedEmails completing after enterDemo, signOut, or account switch skip cache and changes`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        every { cache.patchAll(any(), any()) } returns listOf(domainMask("m1", state = EmailState.DISABLED))
        val changes = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { repo.changes.collect { changes += it } }

        // 1. updateMaskedEmails across enterDemo()
        val demoGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmails("token-account-a", any(), any()) } coAnswers {
            demoGate.await()
            Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = emptySet()))
        }
        val updateDemoJob = launch {
            repo.updateMaskedEmails(mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED)))
        }
        runCurrent()
        currentToken = null
        sessionRepository.enterDemo()
        demoGate.complete(Unit)
        updateDemoJob.join()

        // 2. archiveMaskedEmails across signOut()
        currentToken = "token-account-a"
        sessionRepository.signIn("token-account-a")
        val signOutGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmails("token-account-a", any(), any()) } coAnswers {
            signOutGate.await()
            Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = emptySet()))
        }
        val archiveSignOutJob = launch { repo.archiveMaskedEmails(listOf("m1")) }
        runCurrent()
        currentToken = null
        sessionRepository.signOut()
        signOutGate.complete(Unit)
        archiveSignOutJob.join()

        // 3. updateMaskedEmails + archiveMaskedEmails across Account A -> Account B switch
        currentToken = "token-account-a"
        sessionRepository.signIn("token-account-a")
        val switchGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.updateMaskedEmails("token-account-a", any(), any()) } coAnswers {
            switchGate.await()
            Result.success(BatchMutationResult(succeededIds = setOf("m1"), failedIds = emptySet()))
        }
        val updateSwitchJob = launch {
            repo.updateMaskedEmails(mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED)))
        }
        val archiveSwitchJob = launch { repo.archiveMaskedEmails(listOf("m1")) }
        runCurrent()
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")
        switchGate.complete(Unit)
        updateSwitchJob.join()
        archiveSwitchJob.join()

        coVerify(exactly = 0) { cache.patchAll(any(), any()) }
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `dispatcher filters changes and cachedSnapshotUpdates by active session and blocks Account A create from leaking into Demo ListSyncCoordinator`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val snapshotUpdates = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        every { cache.snapshotUpdates } returns snapshotUpdates
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            appScope = appScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )
        val dispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepository,
        )

        val dispatchedChanges = mutableListOf<MaskedEmailChange>()
        val dispatchedSnapshots = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.changes.collect { dispatchedChanges += it }
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.cachedSnapshotUpdates.collect { dispatchedSnapshots += it }
        }

        // In ACCOUNT mode: real snapshot updates pass through, demo changes are filtered out.
        assertTrue(snapshotUpdates.tryEmit(Unit))
        assertEquals(1, dispatchedSnapshots.size)
        demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo-ignored.example")).getOrThrow()
        assertTrue(dispatchedChanges.isEmpty())

        // Start suspended Account A createMaskedEmail.
        val createGate = CompletableDeferred<Unit>()
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } coAnswers {
            createGate.await()
            Result.success(dto(id = "alice-1", email = "private.alice@fastmail.com"))
        }
        val createJob = launch { dispatcher.createMaskedEmail(CreateMaskedEmailParams(forDomain = "alice.example")) }
        runCurrent()

        // Switch to Demo Mode and start ListSyncCoordinator on Demo Mode.
        currentToken = null
        sessionRepository.enterDemo()
        val uiState = MutableStateFlow(MaskedEmailListUiState())
        val coordinator = ListSyncCoordinator(
            scope = backgroundScope,
            maskedEmailRepository = dispatcher,
            defaultDispatcher = UnconfinedTestDispatcher(testScheduler),
            uiState = uiState,
            clockMillis = { 1_000L },
            currentAccountGeneration = { sessionRepository.accountGeneration },
        )
        coordinator.start()
        runCurrent()

        // Complete Account A's suspended createMaskedEmail and emit a real cache snapshot update while in DEMO.
        createGate.complete(Unit)
        createJob.join()
        assertTrue(snapshotUpdates.tryEmit(Unit))
        runCurrent()

        assertFalse(coordinator.emailsFlow.value.emails.any { it.email == "private.alice@fastmail.com" })
        assertTrue(dispatchedChanges.isEmpty())
        assertEquals(1, dispatchedSnapshots.size)

        // Demo mutations in DEMO mode pass through.
        val demoCreated = dispatcher.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo.example")).getOrThrow()
        runCurrent()
        assertTrue(coordinator.emailsFlow.value.emails.any { it.id == demoCreated.id })
        assertEquals(1, dispatchedChanges.size)

        // In SIGNED_OUT mode: neither real snapshot updates nor demo changes pass through.
        sessionRepository.signOut()
        assertTrue(snapshotUpdates.tryEmit(Unit))
        demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "signed-out.example")).getOrThrow()
        runCurrent()
        assertEquals(1, dispatchedChanges.size)
        assertEquals(1, dispatchedSnapshots.size)
    }

    @Test
    fun `queued reviewTrigger onMaskCreated is skipped when account switches before execution`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } returns Result.success(
            dto(id = "alice-1", email = "alice@fastmail.com"),
        )
        // Run the first dispatch (createMaskedEmail's async worker) immediately, and hold any
        // subsequent dispatches (the queued appScope.launch { reviewTrigger.onMaskCreated() })
        // until after the account switches.
        val deferredTasks = ArrayDeque<Runnable>()
        var dispatchCount = 0
        val gatingIo = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                dispatchCount++
                if (dispatchCount == 1) {
                    block.run()
                } else {
                    deferredTasks.addLast(block)
                }
            }
        }
        val scopedApp = CoroutineScope(SupervisorJob() + gatingIo)
        val queuedRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = gatingIo,
            appScope = scopedApp,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )

        val result = queuedRepo.createMaskedEmail(CreateMaskedEmailParams())
        assertTrue(result.isSuccess)
        assertTrue("Expected reviewTrigger coroutine to be queued", deferredTasks.isNotEmpty())
        coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }

        // Account transitions after launch scheduling but before the queued reviewTrigger coroutine executes.
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        while (deferredTasks.isNotEmpty()) {
            deferredTasks.removeFirst().run()
        }
        scopedApp.cancel()

        coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }
    }

    @Test
    fun `dispatcher drops buffered demo typed and FullRefresh events after switching from Demo to Account B`() = runTest {
        var currentToken: String? = null
        every { tokenStorage.getToken() } answers { currentToken }
        sessionRepository.enterDemo()
        val demoGeneration = sessionRepository.accountGeneration
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            appScope = appScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )
        val dispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepository,
        )

        // Block the downstream collector on the first Demo event so subsequent Demo events
        // pass the upstream filter while Demo is active and remain queued inside merge's buffer.
        val collectorGate = CompletableDeferred<Unit>()
        val delivered = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.changes.collect { change ->
                delivered += change
                if (delivered.size == 1) {
                    collectorGate.await()
                }
            }
        }

        // Event 1 enters the collector and suspends on collectorGate; events 2, 3, and 4
        // (Upserted, BatchUpserted, FullRefresh) are queued in merge's buffer while Demo is active.
        val firstDemo = demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo-1.example")).getOrThrow()
        val secondDemo = demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo-2.example")).getOrThrow()
        demoRepo.updateMaskedEmails(
            mapOf(
                firstDemo.id to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                secondDemo.id to UpdateMaskedEmailParams(state = EmailState.DISABLED),
            ),
        ).getOrThrow()
        demoRepo.reseed()
        runCurrent()
        assertEquals(1, delivered.size)
        assertEquals(demoGeneration, delivered.single().accountGeneration)

        // Switch from Demo to Account B before the downstream collector resumes.
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        // Resume the blocked collector: all buffered Demo events (Upserted, BatchUpserted, FullRefresh)
        // must be dropped by the post-merge generation check and never delivered to Account B.
        collectorGate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, delivered.size)
    }

    @Test
    fun `dispatcher drops buffered real-account events after switching from Account A to Demo`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val accountAGeneration = sessionRepository.accountGeneration
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            appScope = appScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )
        val dispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepository,
        )

        val collectorGate = CompletableDeferred<Unit>()
        val delivered = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.changes.collect { change ->
                delivered += change
                if (delivered.size == 1) {
                    collectorGate.await()
                }
            }
        }

        // Event 1 enters the collector and suspends on collectorGate; events 2 (Upserted) and
        // 3 (FullRefresh) remain queued in merge's buffer while Account A is active.
        coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } returnsMany listOf(
            Result.success(dto(id = "alice-1", email = "private.alice1@fastmail.com")),
            Result.success(dto(id = "alice-2", email = "private.alice2@fastmail.com")),
        )
        coEvery { jmapApi.updateMaskedEmail("token-account-a", "alice-1", any()) } returns Result.success(null)
        realRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "alice1.example")).getOrThrow()
        realRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "alice2.example")).getOrThrow()
        realRepo.updateMaskedEmail("alice-1", UpdateMaskedEmailParams(state = EmailState.DISABLED)).getOrThrow()
        runCurrent()
        assertEquals(1, delivered.size)
        assertEquals(accountAGeneration, delivered.single().accountGeneration)

        // Switch from Account A to Demo before downstream resumes.
        currentToken = null
        sessionRepository.enterDemo()

        collectorGate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, delivered.size)
    }

    @Test
    fun `dispatcher drops buffered demo event if session switches to Account with same generation`() = runTest {
        val mutableSession = MutableStateFlow(Session.DEMO)
        val sameGenSessionRepo = object : SessionRepository by sessionRepository {
            override val session: StateFlow<Session> = mutableSession
            override val accountGeneration: Long = 5L
        }
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            appScope = appScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sameGenSessionRepo,
        )
        val dispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sameGenSessionRepo,
        )

        val collectorGate = CompletableDeferred<Unit>()
        val delivered = mutableListOf<MaskedEmailChange>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.changes.collect { change ->
                delivered += change
                if (delivered.size == 1) {
                    collectorGate.await()
                }
            }
        }

        // Event 1 blocks downstream; event 2 is tagged with generation 5 while Session.DEMO is still
        // published (simulating the clearAccountCaches() -> publish(Session.ACCOUNT) transition window).
        demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo-win-1.example")).getOrThrow()
        demoRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "demo-win-2.example")).getOrThrow()
        runCurrent()
        assertEquals(1, delivered.size)

        // Publish Session.ACCOUNT with the same generation 5 before downstream resumes.
        mutableSession.value = Session.ACCOUNT
        collectorGate.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(1, delivered.size)
    }

    @Test
    fun `delayed Account A createMaskedEmail completing after switch to Account B emits no Created event or review prompt`() = runTest {
        val mainDispatcher = UnconfinedTestDispatcher(testScheduler)
        kotlinx.coroutines.Dispatchers.setMain(mainDispatcher)
        try {
            var currentToken: String? = "token-account-a"
            every { tokenStorage.getToken() } answers { currentToken }
            val gate = CompletableDeferred<Unit>()
            coEvery { jmapApi.createMaskedEmail("token-account-a", any()) } coAnswers {
                gate.await()
                Result.success(dto(id = "alice-1", email = "private.alice@fastmail.com"))
            }

            val createVm = com.fastmask.ui.create.CreateMaskedEmailViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(),
                maskedEmailRepository = repo,
                sessionRepository = sessionRepository,
                defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
                defaultDispatcher = mainDispatcher,
            )
            val createEvents = mutableListOf<com.fastmask.ui.create.CreateMaskedEmailEvent>()
            val collector = backgroundScope.launch(mainDispatcher) {
                createVm.events.collect { createEvents += it }
            }

            createVm.create()
            runCurrent()
            assertTrue(createVm.uiState.value.isLoading)

            // Switch from Account A to Account B while Account A's create is in flight.
            sessionRepository.signOut()
            currentToken = "token-account-b"
            sessionRepository.signIn("token-account-b")

            // Complete Account A's JMAP response after switching to Account B.
            gate.complete(Unit)
            testScheduler.advanceUntilIdle()
            collector.cancel()

            assertTrue(createEvents.isEmpty())
            assertFalse(createVm.uiState.value.isLoading)
            assertNull(createVm.uiState.value.error)
            coVerify(exactly = 0) { cache.upsert(any(), any()) }
            coVerify(exactly = 0) { reviewTrigger.onMaskCreated() }
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun `getMaskedEmails fails with StaleAccountException when account generation changes during fetch`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val gate = CompletableDeferred<Unit>()
        coEvery { jmapApi.getMaskedEmailsWithState("token-account-a") } coAnswers {
            gate.await()
            Result.success(getResponse(dto(id = "alice-1", email = "alice@fastmail.com")))
        }

        val deferred = async { repo.getMaskedEmails() }
        runCurrent()

        // Switch from Account A to Account B while getMaskedEmails is in flight.
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        gate.complete(Unit)
        val result = deferred.await()

        assertTrue("Expected stale getMaskedEmails to fail", result.isFailure)
        assertTrue(
            "Expected StaleAccountException when accountGeneration changes during getMaskedEmails",
            result.exceptionOrNull() is StaleAccountException,
        )
    }

    @Test
    fun `createMaskedEmail rejects stale expectedGeneration after account switch without calling JMAP`() = runTest {
        val genA = sessionRepository.accountGeneration
        every { tokenStorage.getToken() } returns "token-account-b"
        assertTrue(sessionRepository.signIn("token-account-b").isSuccess)

        val result = repo.createMaskedEmail(
            params = CreateMaskedEmailParams(state = EmailState.ENABLED),
            expectedGeneration = genA,
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is StaleAccountException)
        coVerify(exactly = 0) { jmapApi.createMaskedEmail(any(), any()) }
        coVerify(exactly = 0) { cache.upsert(any(), any()) }
    }

    @Test
    fun `explicit expectedGeneration mismatch returns StaleAccountException before missing token error`() = runTest {
        val staleGen = sessionRepository.accountGeneration
        sessionRepository.signOut()
        every { tokenStorage.getToken() } returns null

        val createResult = repo.createMaskedEmail(
            params = CreateMaskedEmailParams(state = EmailState.ENABLED),
            expectedGeneration = staleGen,
        )
        val updateResult = repo.updateMaskedEmail(
            id = "m1",
            params = UpdateMaskedEmailParams(state = EmailState.DISABLED),
            expectedGeneration = staleGen,
        )
        val archiveResult = repo.archiveMaskedEmail(id = "m1", expectedGeneration = staleGen)
        val destroyResult = repo.destroyMaskedEmail(id = "m1", expectedGeneration = staleGen)

        assertTrue(createResult.exceptionOrNull() is StaleAccountException)
        assertTrue(updateResult.exceptionOrNull() is StaleAccountException)
        assertTrue(archiveResult.exceptionOrNull() is StaleAccountException)
        assertTrue(destroyResult.exceptionOrNull() is StaleAccountException)
        coVerify(exactly = 0) { jmapApi.createMaskedEmail(any(), any()) }
        coVerify(exactly = 0) { jmapApi.updateMaskedEmail(any(), any(), any()) }
        coVerify(exactly = 0) { jmapApi.deleteMaskedEmail(any(), any(), any()) }
    }

    @Test
    fun `invalid parameter normalization fails with InvalidRequestException before StaleAccountException`() = runTest {
        var currentToken: String? = "token-account-a"
        every { tokenStorage.getToken() } answers { currentToken }
        val delayedIo = StandardTestDispatcher(testScheduler)
        val delayedScope = CoroutineScope(SupervisorJob() + delayedIo)
        val delayedRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = delayedIo,
            appScope = delayedScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )

        var createResult: Result<MaskedEmail>? = null
        var updateResult: Result<MaskedEmail?>? = null
        var batchUpdateResult: Result<BatchMutationResult>? = null
        val createJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            createResult = delayedRepo.createMaskedEmail(CreateMaskedEmailParams(forDomain = "ftp://example.com"))
        }
        val updateJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            updateResult = delayedRepo.updateMaskedEmail("m1", UpdateMaskedEmailParams(forDomain = "ftp://example.com"))
        }
        val batchJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            batchUpdateResult = delayedRepo.updateMaskedEmails(
                mapOf("m1" to UpdateMaskedEmailParams(forDomain = "ftp://example.com")),
            )
        }

        // Switch account before the delayed workers execute so activeTokenFor would return null.
        val staleGen = sessionRepository.accountGeneration
        sessionRepository.signOut()
        currentToken = "token-account-b"
        sessionRepository.signIn("token-account-b")

        testScheduler.advanceUntilIdle()
        createJob.join()
        updateJob.join()
        batchJob.join()
        delayedScope.cancel()

        val forAccountResult = repo.updateMaskedEmailForAccount(
            id = "m1",
            params = UpdateMaskedEmailParams(forDomain = "ftp://example.com"),
            expectedOwner = "token-account-a".sha256Hex(),
            expectedGeneration = staleGen,
        )

        assertTrue(createResult?.exceptionOrNull() is InvalidRequestException)
        assertTrue(updateResult?.exceptionOrNull() is InvalidRequestException)
        assertTrue(batchUpdateResult?.exceptionOrNull() is InvalidRequestException)
        assertTrue(forAccountResult.exceptionOrNull() is InvalidRequestException)
        coVerify(exactly = 0) { jmapApi.createMaskedEmail(any(), any()) }
        coVerify(exactly = 0) { jmapApi.updateMaskedEmail(any(), any(), any()) }
        coVerify(exactly = 0) { jmapApi.updateMaskedEmails(any(), any(), any()) }
    }

    @Test
    fun `empty batch mutations return success before checking expectedGeneration or token`() = runTest {
        val staleGen = sessionRepository.accountGeneration
        sessionRepository.signOut()
        every { tokenStorage.getToken() } returns null

        val updateResult = repo.updateMaskedEmails(emptyMap(), expectedGeneration = staleGen)
        val archiveResult = repo.archiveMaskedEmails(emptyList(), expectedGeneration = staleGen)
        val destroyResult = repo.destroyMaskedEmails(emptyList(), expectedGeneration = staleGen)

        assertEquals(BatchMutationResult(emptySet(), emptySet()), updateResult.getOrThrow())
        assertEquals(BatchMutationResult(emptySet(), emptySet()), archiveResult.getOrThrow())
        assertEquals(BatchMutationResult(emptySet(), emptySet()), destroyResult.getOrThrow())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `dispatcher forwards and session-filters typed cachedSnapshotUpdateEvents`() = runTest {
        val typedUpdates = kotlinx.coroutines.flow.MutableSharedFlow<com.fastmask.domain.repository.CachedSnapshotUpdate>(
            extraBufferCapacity = 4,
        )
        every { cache.snapshotUpdateEvents } returns typedUpdates
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            appScope = appScope,
            reviewTrigger = reviewTrigger,
            sessionRepository = sessionRepository,
        )
        val dispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepository,
        )

        val received = mutableListOf<com.fastmask.domain.repository.CachedSnapshotUpdate>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            dispatcher.cachedSnapshotUpdateEvents.collect { received += it }
        }
        try {
            assertTrue(typedUpdates.tryEmit(com.fastmask.domain.repository.CachedSnapshotUpdate.FRESHNESS))
            assertTrue(typedUpdates.tryEmit(com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT))
            assertEquals(
                listOf(
                    com.fastmask.domain.repository.CachedSnapshotUpdate.FRESHNESS,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                ),
                received,
            )

            // Switching to Demo or SignedOut filters out real cache events.
            sessionRepository.enterDemo()
            assertTrue(typedUpdates.tryEmit(com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT))
            sessionRepository.signOut()
            assertTrue(typedUpdates.tryEmit(com.fastmask.domain.repository.CachedSnapshotUpdate.FRESHNESS))
            assertEquals(2, received.size)
        } finally {
            collector.cancel()
        }
    }
}

private typealias FetchMasksWithState = suspend (CachedSnapshotState?) -> Result<SyncedMasks>
