package com.fastmask.data.local

import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
class MaskedEmailCacheUnitTest {

    private lateinit var tempDir: File
    private val owner = "owner-a"
    private val otherOwner = "owner-b"
    private val takenAt: Instant = Instant.parse("2026-07-24T09:00:00Z")

    private val failingLegacyReader = object : LegacyCacheReader {
        override fun readBytes(file: File): ByteArray {
            throw GeneralSecurityException("Not a legacy encrypted file")
        }
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("fastmask-cache-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun defaultTestCrypto(): AesGcmCrypto {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    private fun testCrypto(
        delegate: AesGcmCrypto = defaultTestCrypto(),
        onEncrypt: ((ByteArray, ByteArray) -> ByteArray)? = null,
        onDecrypt: ((ByteArray, ByteArray) -> ByteArray)? = null,
    ): AesGcmCrypto = object : AesGcmCrypto {
        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
            onEncrypt?.invoke(plaintext, associatedData) ?: delegate.encrypt(plaintext, associatedData)

        override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
            onDecrypt?.invoke(envelope, associatedData) ?: delegate.decrypt(envelope, associatedData)

        override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
            delegate.hasEnvelopeHeader(bytes)
    }

    private fun mask(
        id: String,
        state: EmailState = EmailState.ENABLED,
        createdAt: Instant? = Instant.parse("2026-07-01T08:00:00Z"),
    ) = MaskedEmail(
        id = id,
        email = "$id@fastmail.com",
        state = state,
        forDomain = "example.com",
        description = "note for $id",
        createdBy = "test",
        url = "https://example.com",
        emailPrefix = id,
        createdAt = createdAt,
        lastMessageAt = Instant.parse("2026-07-20T08:00:00Z"),
    )

    @Test
    fun writeThenReadRoundTripsAndPersistsAcrossRestartWithoutStagingDir() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val masks = listOf(mask("one"), mask("two", EmailState.DISABLED))

        cache.refresh(owner, takenAt) { Result.success(masks) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertFalse(
            "cache_staging workaround must not be created",
            File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).exists(),
        )
        val file = File(tempDir, MaskedEmailCache.FILE_NAME)
        assertTrue(file.exists())
        val raw = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("one@fastmail.com"))

        // Fresh instance simulates process restart.
        val restarted = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val restored = restarted.read(owner)
        assertEquals(takenAt, restored?.cachedAt)
        assertEquals(masks, restored?.masks)
    }

    @Test
    fun lazyMigrationOfLegacySnapshotWithMatchingOwnerRewritesFileAndCleansStaging() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val masks = listOf(mask("legacy-one"))
        val legacyJson = MaskedEmailSnapshotCodec.encode(
            MaskedEmailSnapshotCodec.payload(masks, owner, takenAt),
        ).toByteArray(Charsets.UTF_8)

        val cacheFile = File(tempDir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_TINK_CIPHERTEXT".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply {
            mkdirs()
            resolve(MaskedEmailCache.FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        }

        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson
        }

        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = legacyReader,
        )
        val migrated = cache.read(owner)

        assertEquals(takenAt, migrated?.cachedAt)
        assertEquals(masks, migrated?.masks)
        assertTrue(crypto.hasEnvelopeHeader(cacheFile.readBytes()))
        assertFalse("Legacy cache_staging dir should be removed after migration", stagingDir.exists())

        // Fresh instance with a failing legacy reader must read back the migrated new-format file.
        val restarted = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        assertEquals(masks, restarted.read(owner)?.masks)
    }

    @Test
    fun legacySnapshotWithoutOwnerIsTreatedAsAbsentAndDeleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val legacyJson = """{"cachedAtEpochMs":${takenAt.toEpochMilli()},"masks":[{"id":"old","email":"old@fastmail.com","state":"ENABLED"}]}"""
        val cacheFile = File(tempDir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_NO_OWNER".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson.toByteArray(Charsets.UTF_8)
        }

        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = legacyReader,
        )

        assertNull(cache.read(owner))
        assertFalse("Legacy ownerless file should be deleted", cacheFile.exists())
        assertFalse("Legacy cache_staging should be deleted", stagingDir.exists())
    }

    @Test
    fun legacySnapshotWithMismatchedOwnerIsTreatedAsAbsentAndDeleted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val legacyJson = MaskedEmailSnapshotCodec.encode(
            MaskedEmailSnapshotCodec.payload(listOf(mask("secret-a")), owner, takenAt),
        ).toByteArray(Charsets.UTF_8)
        val cacheFile = File(tempDir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_OWNER_A".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson
        }

        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = legacyReader,
        )

        assertNull(cache.read(otherOwner))
        assertFalse("Legacy mismatched-owner file should be deleted", cacheFile.exists())
        assertFalse(stagingDir.exists())
    }

    @Test
    fun corruptCacheReadsAsNull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        cache.refresh(owner, takenAt) { Result.success(listOf(mask("one"))) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        File(tempDir, MaskedEmailCache.FILE_NAME).writeBytes(ByteArray(64) { 0x7A })

        assertNull(cache.read(owner))
    }

    @Test
    fun strandedTempFileDoesNotAffectLiveSnapshot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        cache.refresh(owner, takenAt) { Result.success(listOf(mask("good"))) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        File(tempDir, MaskedEmailCache.TEMP_FILE_NAME).writeBytes(ByteArray(32) { 0x5A })
        File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
            .resolve(MaskedEmailCache.FILE_NAME).writeBytes(ByteArray(32) { 0x5A })

        assertEquals(listOf("good"), cache.read(owner)?.masks?.map { it.id })
    }

    @Test
    fun clearRemovesAllArtifactsAndSuppressesInFlightWrite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        cache.refresh(owner, takenAt) { Result.success(listOf(mask("initial"))) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        val tempFile = File(tempDir, MaskedEmailCache.TEMP_FILE_NAME).apply { writeBytes(byteArrayOf(1)) }
        val stagingDir = File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }

        val result = cache.refresh(owner, takenAt) {
            cache.clear()
            Result.success(listOf(mask("after-logout")))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals(listOf("after-logout"), result.getOrThrow().map { it.id })
        assertNull(cache.read(owner))
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
        assertFalse(tempFile.exists())
        assertFalse(stagingDir.exists())
    }

    @Test
    fun failedFetchLeavesSnapshotAlone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        cache.refresh(owner, takenAt) { Result.success(listOf(mask("good"))) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        val result = cache.refresh(owner, takenAt) { Result.failure(IOException("offline")) }

        assertTrue(result.isFailure)
        assertEquals(listOf("good"), cache.read(owner)?.masks?.map { it.id })
    }

    @Test
    fun `refresh returns fetched masks before disk encryption completes and updates peekMemory immediately`() = runBlocking {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onEncrypt = { plaintext, aad ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        baseCrypto.encrypt(plaintext, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )
            val m1 = mask("m1")
            val m2 = mask("m2", EmailState.DISABLED)

            val result = cache.refresh(owner, takenAt) { Result.success(listOf(m1, m2)) }

            assertEquals(listOf(m1, m2), result.getOrThrow())
            // Memory snapshot is immediately available even before disk write finishes.
            assertSame(m1, cache.peekMemory("m1"))
            assertSame(m2, cache.peekMemory("m2"))
            assertFalse(
                "disk file should not exist yet while encryption is blocked",
                File(tempDir, MaskedEmailCache.FILE_NAME).exists(),
            )
            assertTrue("background writer should start on ioDispatcher", writeStarted.await(5, TimeUnit.SECONDS))

            allowWriteFinish.countDown()
            cache.awaitPendingWrites()

            assertTrue(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
            assertEquals(listOf(m1, m2), cache.read(owner)?.masks)
        } finally {
            allowWriteFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `peekMemory never blocks while a slow disk write holds diskLock`() = runBlocking {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onEncrypt = { plaintext, aad ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        baseCrypto.encrypt(plaintext, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )
            val masks = (1..500).map { mask("m-$it") }
            cache.refresh(owner, takenAt) { Result.success(masks) }
            assertTrue("disk write should be in progress", writeStarted.await(5, TimeUnit.SECONDS))

            // While diskLock is held indefinitely by the blocked write, peekMemory must return immediately.
            val peeked = AtomicReference<MaskedEmail?>()
            val elapsedNs = measureNanoTime {
                peeked.set(cache.peekMemory("m-500"))
            }

            assertEquals("m-500", peeked.get()?.id)
            assertTrue(
                "peekMemory should complete in sub-millisecond time while disk write is blocked, took ${elapsedNs}ns",
                elapsedNs < TimeUnit.MILLISECONDS.toNanos(5),
            )

            allowWriteFinish.countDown()
            cache.awaitPendingWrites()
        } finally {
            allowWriteFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `peekMemory never blocks while a slow disk read holds diskLock`() = runBlocking {
        val readStarted = CountDownLatch(1)
        val allowReadFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            val seedCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = baseCrypto,
                legacyReader = failingLegacyReader,
            )
            val m1 = mask("m1")
            seedCache.refresh(owner, takenAt) { Result.success(listOf(m1)) }
            seedCache.awaitPendingWrites()

            // New instance with a slow read; first refresh populates memory, then trigger a disk read
            // by querying a different owner (or modifying file stats).
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onDecrypt = { envelope, aad ->
                        readStarted.countDown()
                        assertTrue(allowReadFinish.await(5, TimeUnit.SECONDS))
                        baseCrypto.decrypt(envelope, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )
            cache.refresh(owner, takenAt) { Result.success(listOf(m1)) }
            cache.awaitPendingWrites()

            // Start a slow read for otherOwner on another thread (misses memory owner check and holds diskLock).
            val readJob = async(Dispatchers.IO) { cache.read(otherOwner) }
            assertTrue("disk read should be in progress", readStarted.await(5, TimeUnit.SECONDS))

            val peeked: MaskedEmail?
            val elapsedNs = measureNanoTime {
                peeked = cache.peekMemory("m1")
            }

            assertEquals("m1", peeked?.id)
            assertTrue(
                "peekMemory should not block on slow disk read, took ${elapsedNs}ns",
                elapsedNs < TimeUnit.MILLISECONDS.toNanos(5),
            )

            allowReadFinish.countDown()
            assertNull(readJob.await())
        } finally {
            allowReadFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `clear serializes with in-flight write and leaves neither memory nor disk files behind`() = runBlocking {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onEncrypt = { plaintext, aad ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        baseCrypto.encrypt(plaintext, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )
            cache.refresh(owner, takenAt) { Result.success(listOf(mask("secret"))) }
            assertNotNull(cache.peekMemory("secret"))
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            // Start clear() on another thread while the in-flight write holds diskLock.
            val clearStarted = CountDownLatch(1)
            val clearDone = CountDownLatch(1)
            val clearThread = Thread {
                clearStarted.countDown()
                cache.clear()
                clearDone.countDown()
            }
            clearThread.start()
            assertTrue(clearStarted.await(5, TimeUnit.SECONDS))

            // Let the in-flight write finish; clear() acquires diskLock next, invalidates memory, and deletes disk files.
            allowWriteFinish.countDown()
            assertTrue("clear() should finish after in-flight write releases diskLock", clearDone.await(5, TimeUnit.SECONDS))
            cache.awaitPendingWrites()

            assertNull(cache.peekMemory("secret"))
            assertNull(cache.read(owner))
            assertFalse("cache file must not remain after clear", File(tempDir, MaskedEmailCache.FILE_NAME).exists())
            assertFalse("temp file must not remain after clear", File(tempDir, MaskedEmailCache.TEMP_FILE_NAME).exists())
            assertFalse(
                "staging file must not remain after clear",
                File(File(tempDir, MaskedEmailCache.LEGACY_STAGING_DIR), MaskedEmailCache.FILE_NAME).exists(),
            )
        } finally {
            allowWriteFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `read racing sign-out clear cannot repopulate memory from old disk file`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            // 1) Deterministic race: read() is inside crypto.decrypt() when clear() is called.
            val seedCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = baseCrypto,
                legacyReader = failingLegacyReader,
            )
            seedCache.refresh(owner, takenAt) { Result.success(listOf(mask("old-secret"))) }
            seedCache.awaitPendingWrites()

            val readEntered = CountDownLatch(1)
            val allowReadFinish = CountDownLatch(1)
            val racingCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onDecrypt = { envelope, aad ->
                        readEntered.countDown()
                        assertTrue(allowReadFinish.await(5, TimeUnit.SECONDS))
                        baseCrypto.decrypt(envelope, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )

            val readThread = Thread { racingCache.read(owner) }
            readThread.start()
            assertTrue(readEntered.await(5, TimeUnit.SECONDS))

            val clearDone = CountDownLatch(1)
            val clearThread = Thread {
                racingCache.clear()
                clearDone.countDown()
            }
            clearThread.start()
            allowReadFinish.countDown()
            readThread.join(5_000)
            assertTrue(clearDone.await(5, TimeUnit.SECONDS))

            assertNull("peekMemory must be null after clear racing read", racingCache.peekMemory("old-secret"))
            assertNull("read must be null after clear racing read", racingCache.read(owner))
            assertFalse("cache file must be deleted", File(tempDir, MaskedEmailCache.FILE_NAME).exists())

            // 2) Repeated concurrent races between cold read() and clear() on the same disk file.
            repeat(50) { round ->
                val roundMask = mask("round-$round")
                seedCache.refresh(owner, takenAt) { Result.success(listOf(roundMask)) }
                seedCache.awaitPendingWrites()

                val coldCache = MaskedEmailCache(
                    filesDirProvider = { tempDir },
                    appScope = scope,
                    ioDispatcher = Dispatchers.IO,
                    crypto = baseCrypto,
                    legacyReader = failingLegacyReader,
                )
                val ready = CountDownLatch(2)
                val start = CountDownLatch(1)
                val tRead = Thread {
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    coldCache.read(owner)
                }
                val tClear = Thread {
                    ready.countDown()
                    start.await(5, TimeUnit.SECONDS)
                    coldCache.clear()
                }
                tRead.start()
                tClear.start()
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                tRead.join(5_000)
                tClear.join(5_000)

                assertNull("round $round: peekMemory must not be repopulated after clear", coldCache.peekMemory("round-$round"))
                assertNull("round $round: read must return null after clear", coldCache.read(owner))
                assertFalse("round $round: cache file must not exist after clear", File(tempDir, MaskedEmailCache.FILE_NAME).exists())
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `failed async write keeps latest in-memory snapshot instead of regressing to older disk snapshot`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var failWrites = false
        val baseCrypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(
                delegate = baseCrypto,
                onEncrypt = { plaintext, aad ->
                    if (failWrites) throw IOException("simulated disk full")
                    baseCrypto.encrypt(plaintext, aad)
                },
            ),
            legacyReader = failingLegacyReader,
        )

        // Seed v1 onto disk.
        val v1 = mask("v1")
        cache.refresh(owner, takenAt) { Result.success(listOf(v1)) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertTrue(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
        assertEquals(listOf("v1"), cache.read(owner)?.masks?.map { it.id })

        // Fail async persistence for v2 while v1 remains on disk.
        failWrites = true
        val v2 = mask("v2")
        val v2Time = takenAt.plusSeconds(60)
        cache.refresh(owner, v2Time) { Result.success(listOf(v2)) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        // After the writer job drains, read() and peekMemory() must keep v2 and not regress to v1 on disk.
        val afterFailure = cache.read(owner)
        assertEquals(listOf("v2"), afterFailure?.masks?.map { it.id })
        assertEquals(v2Time, afterFailure?.cachedAt)
        assertSame(v2, cache.peekMemory("v2"))
        assertNull(cache.peekMemory("v1"))
        assertEquals(listOf("v2"), cache.read(owner)?.masks?.map { it.id })

        // A newer refresh succeeds and supersedes v2.
        failWrites = false
        val v3 = mask("v3")
        cache.refresh(owner, takenAt.plusSeconds(120)) { Result.success(listOf(v3)) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(listOf("v3"), cache.read(owner)?.masks?.map { it.id })
        assertSame(v3, cache.peekMemory("v3"))

        // And clear() after a failed write drops both memory and disk.
        failWrites = true
        cache.refresh(owner, takenAt.plusSeconds(180)) { Result.success(listOf(mask("v4"))) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(listOf("v4"), cache.read(owner)?.masks?.map { it.id })

        cache.clear()
        assertNull(cache.peekMemory("v4"))
        assertNull(cache.read(owner))
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
    }

    @Test
    fun `clear cancels queued writes so they never hit disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writeCount = AtomicInteger(0)
        val baseCrypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(
                delegate = baseCrypto,
                onEncrypt = { plaintext, aad ->
                    writeCount.incrementAndGet()
                    baseCrypto.encrypt(plaintext, aad)
                },
            ),
            legacyReader = failingLegacyReader,
        )

        cache.refresh(owner, takenAt) { Result.success(listOf(mask("queued"))) }
        assertNotNull(cache.peekMemory("queued"))

        // Clear before the StandardTestDispatcher ever executes the queued writer coroutine.
        cache.clear()
        assertNull(cache.peekMemory("queued"))

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals(0, writeCount.get())
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
        assertNull(cache.read(owner))
    }

    @Test
    fun `queued writes are conflated so only the newest valid ticket is written to disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writeCount = AtomicInteger(0)
        val baseCrypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(
                delegate = baseCrypto,
                onEncrypt = { plaintext, aad ->
                    writeCount.incrementAndGet()
                    baseCrypto.encrypt(plaintext, aad)
                },
            ),
            legacyReader = failingLegacyReader,
        )

        cache.refresh(owner, takenAt) { Result.success(listOf(mask("v1"))) }
        cache.refresh(owner, takenAt.plusSeconds(10)) { Result.success(listOf(mask("v2"))) }
        cache.refresh(owner, takenAt.plusSeconds(20)) { Result.success(listOf(mask("v3"))) }

        assertEquals("v3", cache.peekMemory("v3")?.id)
        assertNull(cache.peekMemory("v1"))

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals("intermediate queued writes should be conflated into one disk write", 1, writeCount.get())
        assertEquals(listOf("v3"), cache.read(owner)?.masks?.map { it.id })
    }

    @Test
    fun `older fetch finishing after newer fetch does not overwrite memory or disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        val slowGate = CompletableDeferred<Unit>()

        val slowRefresh = async {
            cache.refresh(owner, takenAt) {
                slowGate.await()
                Result.success(listOf(mask("old")))
            }
        }
        testScheduler.runCurrent()

        cache.refresh(owner, takenAt.plusSeconds(60)) {
            Result.success(listOf(mask("new")))
        }
        slowGate.complete(Unit)
        slowRefresh.await()
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals("new", cache.peekMemory("new")?.id)
        assertNull(cache.peekMemory("old"))
        assertEquals(listOf("new"), cache.read(owner)?.masks?.map { it.id })
    }

    @Test
    fun `regression - write does not re-decode serialized payload and preserves exact instances`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        val preciseCreatedAt = Instant.ofEpochSecond(1_700_000_000L, 123_456L)
        val preciseNow = Instant.ofEpochSecond(1_750_000_000L, 987_654L)
        val original = mask("m1", createdAt = preciseCreatedAt)

        cache.refresh(owner, preciseNow) { Result.success(listOf(original)) }
        assertSame("peekMemory before disk flush should return original instance", original, cache.peekMemory("m1"))

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        // If writeToDisk re-decoded via MaskedEmailSnapshotCodec.decoded(payload),
        // it would allocate a new MaskedEmail and truncate sub-millisecond nanos.
        val afterFlush = cache.peekMemory("m1")
        assertSame("writeToDisk must not re-decode payload into new MaskedEmail instances", original, afterFlush)
        assertEquals(preciseCreatedAt, afterFlush?.createdAt)
        assertEquals(preciseNow, cache.read(owner)?.cachedAt)
    }

    @Test
    fun `read publishes decoded disk snapshot to volatile memory index and enforces owner check`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val writer = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        writer.refresh(owner, takenAt) { Result.success(listOf(mask("m1"), mask("m2"))) }
        testScheduler.advanceUntilIdle()
        writer.awaitPendingWrites()

        // Cold instance with empty memoryCache.
        val reader = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        assertNull(reader.peekMemory("m1"))
        assertNull(reader.read(otherOwner))
        assertNull(reader.peekMemory("m1"))

        val restored = reader.read(owner)
        assertEquals(listOf("m1", "m2"), restored?.masks?.map { it.id })
        assertEquals("m2", reader.peekMemory("m2")?.id)
    }

    @Test
    fun `upsert and remove patch existing memory snapshot immediately and persist asynchronously preserving cachedAt`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1", EmailState.ENABLED)
        val m2 = mask("m2", EmailState.ENABLED)
        cache.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(m1, m2), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        // Update existing mask in place
        val m1Updated = m1.copy(state = EmailState.DISABLED, description = "updated")
        cache.upsert(owner, m1Updated)
        assertSame(m1Updated, cache.peekMemory("m1"))
        assertEquals(takenAt, cache.read(owner)?.cachedAt)
        assertEquals("state-1", cache.readWithState(owner)?.jmapState)

        // Append new mask
        val m3 = mask("m3", EmailState.ENABLED)
        cache.upsert(owner, m3)
        assertSame(m3, cache.peekMemory("m3"))

        // Remove mask
        cache.remove(owner, "m2")
        assertNull(cache.peekMemory("m2"))

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        // Verify persisted disk snapshot from a cold reader
        val coldReader = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldReader.readWithState(owner)
        assertEquals("state-1", restored?.jmapState)
        assertEquals(takenAt, restored?.masks?.cachedAt)
        assertEquals(listOf("m1", "m3"), restored?.masks?.masks?.map { it.id })
        assertEquals(EmailState.DISABLED, restored?.masks?.masks?.first { it.id == "m1" }?.state)
    }

    @Test
    fun `upsert and remove on cold cache patch disk snapshot and do not fabricate when absent or wrong owner`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val emptyCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        // No snapshot exists yet: upsert/remove must be a no-op
        emptyCache.upsert(owner, mask("orphan"))
        emptyCache.remove(owner, "orphan")
        testScheduler.advanceUntilIdle()
        emptyCache.awaitPendingWrites()
        assertNull(emptyCache.peekMemory("orphan"))
        assertNull(emptyCache.read(owner))
        assertFalse(File(tempDir, "masked_emails_cache.bin").exists())

        // Seed disk snapshot
        emptyCache.refresh(owner, takenAt) { Result.success(listOf(mask("m1"), mask("m2"))) }
        testScheduler.advanceUntilIdle()
        emptyCache.awaitPendingWrites()

        // Cold instance: wrong owner must not patch
        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        coldCache.upsert(otherOwner, mask("m1", EmailState.DISABLED))
        coldCache.remove(otherOwner, "m2")
        testScheduler.advanceUntilIdle()
        coldCache.awaitPendingWrites()
        assertEquals(EmailState.ENABLED, coldCache.read(owner)?.masks?.first { it.id == "m1" }?.state)

        // Cold instance: matching owner patches from disk
        val coldCache2 = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1Disabled = mask("m1", EmailState.DISABLED)
        coldCache2.upsert(owner, m1Disabled)
        assertSame(m1Disabled, coldCache2.peekMemory("m1"))
        testScheduler.advanceUntilIdle()
        coldCache2.awaitPendingWrites()

        val restored = coldCache2.read(owner)
        assertEquals(takenAt, restored?.cachedAt)
        assertEquals(EmailState.DISABLED, restored?.masks?.first { it.id == "m1" }?.state)
    }

    @Test
    fun `upsert claims ticket so older in-flight refresh cannot overwrite patched mask`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = testCrypto(),
            legacyReader = failingLegacyReader,
        )
        val m1Enabled = mask("m1", EmailState.ENABLED)
        cache.refresh(owner, takenAt) { Result.success(listOf(m1Enabled)) }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        val slowGate = CompletableDeferred<Unit>()
        val slowRefresh = async {
            cache.refresh(owner, takenAt.plusSeconds(10)) {
                slowGate.await()
                Result.success(listOf(m1Enabled))
            }
        }
        testScheduler.runCurrent()

        val m1Disabled = m1Enabled.copy(state = EmailState.DISABLED)
        cache.upsert(owner, m1Disabled)

        slowGate.complete(Unit)
        slowRefresh.await()
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals(EmailState.DISABLED, cache.peekMemory("m1")?.state)
        assertEquals(EmailState.DISABLED, cache.read(owner)?.masks?.single()?.state)
    }

    @Test
    fun `patchAll applies all patches atomically in one pass preserving cachedAt and jmapState with one encrypted write`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1", EmailState.ENABLED)
        val m2 = mask("m2", EmailState.ENABLED)
        val m3 = mask("m3", EmailState.ENABLED)
        cache.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(m1, m2, m3), jmapState = "state-42"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())

        val patched = cache.patchAll(
            owner,
            mapOf(
                "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED, description = "paused"),
                "m3" to UpdateMaskedEmailParams(state = EmailState.DELETED, url = ""),
            ),
        )

        assertNotNull(patched)
        assertEquals(listOf("m1", "m3"), patched!!.map { it.id })
        assertEquals(EmailState.DISABLED, patched[0].state)
        assertEquals("paused", patched[0].description)
        assertEquals(EmailState.DELETED, patched[1].state)
        assertNull(patched[1].url)
        assertEquals(EmailState.DISABLED, cache.peekMemory("m1")?.state)
        assertEquals(EmailState.ENABLED, cache.peekMemory("m2")?.state)
        assertEquals(EmailState.DELETED, cache.peekMemory("m3")?.state)
        assertEquals("state-42", cache.readWithState(owner)?.jmapState)
        assertEquals(takenAt, cache.read(owner)?.cachedAt)

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(2, encryptCount.get())

        // Cold restart reads back the atomically patched snapshot with unchanged jmapState.
        val coldReader = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldReader.readWithState(owner)
        assertEquals("state-42", restored?.jmapState)
        assertEquals(takenAt, restored?.masks?.cachedAt)
        assertEquals(EmailState.DISABLED, restored?.masks?.masks?.first { it.id == "m1" }?.state)
        assertEquals(EmailState.ENABLED, restored?.masks?.masks?.first { it.id == "m2" }?.state)
        assertEquals(EmailState.DELETED, restored?.masks?.masks?.first { it.id == "m3" }?.state)
        assertNull(restored?.masks?.masks?.first { it.id == "m3" }?.url)
    }

    @Test
    fun `patchAll returns null without mutating cache when empty, wrong owner, or any id is missing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val emptyCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )

        // Empty cache
        assertNull(emptyCache.patchAll(owner, mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED))))
        testScheduler.advanceUntilIdle()
        emptyCache.awaitPendingWrites()
        assertEquals(0, encryptCount.get())
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())

        // Seed cache with m1 and m2
        emptyCache.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(mask("m1"), mask("m2")), jmapState = "s1"))
        }
        testScheduler.advanceUntilIdle()
        emptyCache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())

        // Wrong owner must return null without mutating
        assertNull(emptyCache.patchAll(otherOwner, mapOf("m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED))))
        assertEquals(EmailState.ENABLED, emptyCache.peekMemory("m1")?.state)

        // Partial ID match (m1 exists, missing does not) must return null atomically without mutating m1
        assertNull(
            emptyCache.patchAll(
                owner,
                mapOf(
                    "m1" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                    "missing" to UpdateMaskedEmailParams(state = EmailState.DISABLED),
                ),
            ),
        )
        testScheduler.advanceUntilIdle()
        emptyCache.awaitPendingWrites()

        assertEquals(1, encryptCount.get())
        assertEquals(EmailState.ENABLED, emptyCache.peekMemory("m1")?.state)
        assertEquals(EmailState.ENABLED, emptyCache.peekMemory("m2")?.state)
        assertEquals("s1", emptyCache.readWithState(owner)?.jmapState)
    }

    @Test
    fun `patchAll on cold cache loads disk snapshot, patches atomically, and preserves jmapState`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val seeder = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        seeder.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(mask("m1"), mask("m2")), jmapState = "s9"))
        }
        testScheduler.advanceUntilIdle()
        seeder.awaitPendingWrites()

        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val patched = coldCache.patchAll(
            owner,
            mapOf("m2" to UpdateMaskedEmailParams(state = EmailState.DELETED)),
        )
        assertNotNull(patched)
        assertEquals(listOf("m2"), patched!!.map { it.id })
        assertEquals(EmailState.DELETED, coldCache.peekMemory("m2")?.state)
        assertEquals("s9", coldCache.readWithState(owner)?.jmapState)

        testScheduler.advanceUntilIdle()
        coldCache.awaitPendingWrites()
        assertEquals(EmailState.DELETED, coldCache.read(owner)?.masks?.first { it.id == "m2" }?.state)
    }

    @Test
    fun `refreshWithState preserves jmapState in memory before flush and restores it on cold read`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val crypto = testCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1")
        val m2 = mask("m2")

        var observedInitial: CachedSnapshotState? = CachedSnapshotState(CachedMasks(emptyList(), takenAt), "sentinel")
        val first = cache.refreshWithState(owner, takenAt) { current ->
            observedInitial = current
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }

        assertNull(observedInitial)
        assertEquals(listOf(m1), first.getOrThrow())
        // Before disk flush completes, readWithState serves the unwritten in-memory snapshot + jmapState.
        val beforeFlush = cache.readWithState(owner)
        assertEquals("state-1", beforeFlush?.jmapState)
        assertEquals(listOf(m1), beforeFlush?.masks?.masks)

        // A second refreshWithState before flush sees the prior jmapState from memory.
        var observedBeforeSecond: CachedSnapshotState? = null
        cache.refreshWithState(owner, takenAt.plusSeconds(10)) { current ->
            observedBeforeSecond = current
            Result.success(SyncedMasks(masks = listOf(m1, m2), jmapState = "state-2"))
        }
        assertEquals("state-1", observedBeforeSecond?.jmapState)

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        // Cold instance reads masks and jmapState from disk.
        val coldReader = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldReader.readWithState(owner)
        assertEquals("state-2", restored?.jmapState)
        assertEquals(listOf("m1", "m2"), restored?.masks?.masks?.map { it.id })
        assertEquals("m2", coldReader.peekMemory("m2")?.id)
    }

    @Test
    fun `refreshWithState skips encrypt when unchanged but updates validatedAt freshness and notifies widgets`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1")
        val m2 = mask("m2", EmailState.DISABLED)

        cache.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(m1, m2), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())

        val emissions = AtomicInteger(0)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            cache.snapshotUpdates.collect { emissions.incrementAndGet() }
        }
        val validatedAt = takenAt.plusSeconds(900)
        try {
            val result = cache.refreshWithState(owner, validatedAt) { current ->
                assertEquals("state-1", current?.jmapState)
                Result.success(
                    SyncedMasks(
                        masks = current!!.masks.masks,
                        jmapState = current.jmapState,
                        unchanged = true,
                    ),
                )
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            assertEquals(listOf(m1, m2), result.getOrThrow())
            assertEquals("unchanged sync must not re-encrypt snapshot", 1, encryptCount.get())
            assertEquals("unchanged sync must emit snapshotUpdates to refresh widget timestamp", 1, emissions.get())
            val inMemory = cache.read(owner)
            assertEquals("cachedAt must advance to last validated time", validatedAt, inMemory?.cachedAt)
            assertEquals("contentUpdatedAt must remain at last content mutation time", takenAt, inMemory?.contentUpdatedAt)
            assertEquals("state-1", cache.readWithState(owner)?.jmapState)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `unchanged successful refresh persists validatedAt across offline failure and cold restart`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1")
        val initialTime = takenAt
        val validatedTime = takenAt.plusSeconds(1_800)
        val offlineAttemptTime = takenAt.plusSeconds(2_400)

        // 1. Seed snapshot at initialTime.
        cache.refreshWithState(owner, initialTime) {
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())

        // 2. Successful unchanged refresh at validatedTime (skips encryption, persists freshness).
        cache.refreshWithState(owner, validatedTime) { current ->
            Result.success(
                SyncedMasks(
                    masks = current!!.masks.masks,
                    jmapState = current.jmapState,
                    unchanged = true,
                ),
            )
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())
        assertTrue(File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists())

        // 3. Subsequent offline refresh fails; cached freshness must stay at validatedTime.
        val offlineResult = cache.refreshWithState(owner, offlineAttemptTime) {
            Result.failure(IOException("offline"))
        }
        assertTrue(offlineResult.isFailure)
        val afterOffline = cache.read(owner)
        assertEquals(validatedTime, afterOffline?.cachedAt)
        assertEquals(initialTime, afterOffline?.contentUpdatedAt)

        // 4. Cold restart reads from disk and sees fresh validatedTime alongside original contentUpdatedAt.
        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val coldRead = coldCache.read(owner)
        assertEquals(listOf(m1), coldRead?.masks)
        assertEquals(validatedTime, coldRead?.cachedAt)
        assertEquals(initialTime, coldRead?.contentUpdatedAt)
        assertEquals("state-1", coldCache.readWithState(owner)?.jmapState)

        // Different owner must not read this account's cache or freshness.
        assertNull(coldCache.read("other-owner"))

        // 5. A later changed sync updates both cachedAt and contentUpdatedAt and cleans up freshness sidecar.
        val changedTime = takenAt.plusSeconds(3_600)
        val m2 = mask("m2")
        coldCache.refreshWithState(owner, changedTime) {
            Result.success(SyncedMasks(masks = listOf(m1, m2), jmapState = "state-2", unchanged = false))
        }
        testScheduler.advanceUntilIdle()
        coldCache.awaitPendingWrites()
        assertFalse(File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists())
        val afterChange = coldCache.read(owner)
        assertEquals(changedTime, afterChange?.cachedAt)
        assertEquals(changedTime, afterChange?.contentUpdatedAt)
    }

    @Test
    fun `refreshWithState persists and emits snapshotUpdates when jmapState changes or cache is empty`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val emissions = AtomicInteger(0)
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            cache.snapshotUpdates.collect { emissions.incrementAndGet() }
        }
        try {
            val m1 = mask("m1")

            // Even if caller marks unchanged=true, an absent cache snapshot must still be persisted.
            cache.refreshWithState(owner, takenAt) { current ->
                assertNull(current)
                Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1", unchanged = true))
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()
            assertEquals(1, encryptCount.get())
            assertEquals(1, emissions.get())

            // Changed jmapState with unchanged=false must persist the new state token and emit.
            val nextTime = takenAt.plusSeconds(60)
            cache.refreshWithState(owner, nextTime) { current ->
                assertEquals("state-1", current?.jmapState)
                Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = "state-2", unchanged = false))
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            assertEquals(2, encryptCount.get())
            assertEquals(2, emissions.get())
            assertEquals("state-2", cache.readWithState(owner)?.jmapState)
            assertEquals(nextTime, cache.read(owner)?.cachedAt)

            // Cold reader confirms updated jmapState was persisted to disk.
            val coldReader = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = backgroundScope,
                ioDispatcher = dispatcher,
                crypto = baseCrypto,
                legacyReader = failingLegacyReader,
            )
            assertEquals("state-2", coldReader.readWithState(owner)?.jmapState)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `unchanged refreshWithState does not resurrect cleared cache or clobber concurrent upsert`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encryptCount = AtomicInteger(0)
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                encryptCount.incrementAndGet()
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1", EmailState.ENABLED)
        cache.refreshWithState(owner, takenAt) {
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(1, encryptCount.get())

        // Concurrent upsert during an unchanged fetch must not be overwritten.
        val m1Disabled = m1.copy(state = EmailState.DISABLED)
        cache.refreshWithState(owner, takenAt.plusSeconds(30)) { current ->
            cache.upsert(owner, m1Disabled)
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = "state-1", unchanged = true))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(2, encryptCount.get()) // 1 initial + 1 upsert; 0 from unchanged refresh
        assertEquals(EmailState.DISABLED, cache.peekMemory("m1")?.state)
        assertEquals(EmailState.DISABLED, cache.read(owner)?.masks?.single()?.state)

        // Concurrent clear() during an unchanged fetch must not resurrect cleared data.
        cache.refreshWithState(owner, takenAt.plusSeconds(60)) { current ->
            cache.clear()
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = "state-1", unchanged = true))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(2, encryptCount.get())
        assertNull(cache.peekMemory("m1"))
        assertNull(cache.read(owner))
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())
        assertFalse(File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists())
    }

    @Test
    fun `failed encrypted snapshot write followed by unchanged validation does not certify stale disk snapshot on restart`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var failEncrypt = false
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                if (failEncrypt) throw IOException("simulated encrypt failure")
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val v1 = mask("v1")
        val v2 = mask("v2")
        val t1 = takenAt
        val t2 = takenAt.plusSeconds(600)
        val t3 = takenAt.plusSeconds(1_200)

        // 1. Seed v1 onto disk.
        cache.refreshWithState(owner, t1) {
            Result.success(SyncedMasks(masks = listOf(v1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertTrue(File(tempDir, MaskedEmailCache.FILE_NAME).exists())

        // 2. Full snapshot write for v2 fails while in-memory content/state advances.
        failEncrypt = true
        cache.refreshWithState(owner, t2) {
            Result.success(SyncedMasks(masks = listOf(v1, v2), jmapState = "state-2"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(listOf("v1", "v2"), cache.read(owner)?.masks?.map { it.id })

        // 3. Subsequent unchanged validation advances in-memory cachedAt but must not write a sidecar for unpersisted v2.
        cache.refreshWithState(owner, t3) { current ->
            assertEquals("state-2", current?.jmapState)
            Result.success(
                SyncedMasks(
                    masks = current!!.masks.masks,
                    jmapState = current.jmapState,
                    unchanged = true,
                ),
            )
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertEquals(t3, cache.read(owner)?.cachedAt)
        assertFalse(
            "freshness sidecar must not be written when current snapshot failed to persist",
            File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists(),
        )

        // 4. Cold restart loads old v1 encrypted file and must keep v1's cachedAt (t1), not t3.
        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldCache.readWithState(owner)
        assertEquals(listOf("v1"), restored?.masks?.masks?.map { it.id })
        assertEquals("state-1", restored?.jmapState)
        assertEquals(t1, restored?.masks?.cachedAt)
        assertEquals(t1, restored?.masks?.contentUpdatedAt)
    }

    @Test
    fun `failed atomic snapshot write followed by unchanged validation preserves prior snapshot freshness on restart`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val baseCrypto = defaultTestCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val v1 = mask("v1")
        val v2 = mask("v2")
        val t1 = takenAt
        val t1Validated = takenAt.plusSeconds(300)
        val t2 = takenAt.plusSeconds(600)
        val t3 = takenAt.plusSeconds(1_200)

        // 1. Seed v1 onto disk and record a valid unchanged validation at t1Validated.
        cache.refreshWithState(owner, t1) {
            Result.success(SyncedMasks(masks = listOf(v1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        cache.refreshWithState(owner, t1Validated) { current ->
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = current.jmapState, unchanged = true))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertTrue(File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists())

        // 2. Block atomic snapshot replacement by placing a non-empty directory at TEMP_FILE_NAME.
        //    Freshness temp file remains writable, so only the snapshot atomic write fails.
        val blockingTempDir = File(tempDir, MaskedEmailCache.TEMP_FILE_NAME).apply {
            mkdirs()
            resolve("blocker").writeText("block")
        }
        try {
            cache.refreshWithState(owner, t2) {
                Result.success(SyncedMasks(masks = listOf(v1, v2), jmapState = "state-2"))
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()
            assertEquals(listOf("v1", "v2"), cache.read(owner)?.masks?.map { it.id })

            // 3. Unchanged validation for unpersisted v2 must not overwrite the sidecar with t3.
            cache.refreshWithState(owner, t3) { current ->
                assertEquals("state-2", current?.jmapState)
                Result.success(
                    SyncedMasks(
                        masks = current!!.masks.masks,
                        jmapState = current.jmapState,
                        unchanged = true,
                    ),
                )
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()
            assertEquals(t3, cache.read(owner)?.cachedAt)
        } finally {
            blockingTempDir.deleteRecursively()
        }

        // 4. Cold restart loads v1 and keeps v1's genuine t1Validated freshness, not t3.
        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldCache.readWithState(owner)
        assertEquals(listOf("v1"), restored?.masks?.masks?.map { it.id })
        assertEquals("state-1", restored?.jmapState)
        assertEquals(t1Validated, restored?.masks?.cachedAt)
        assertEquals(t1, restored?.masks?.contentUpdatedAt)
    }

    @Test
    fun `unchanged validation skips sidecar when no snapshot exists on disk and cold read rejects mismatched sidecars`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var failEncrypt = true
        val baseCrypto = defaultTestCrypto()
        val crypto = testCrypto(
            delegate = baseCrypto,
            onEncrypt = { plaintext, aad ->
                if (failEncrypt) throw IOException("disk unavailable")
                baseCrypto.encrypt(plaintext, aad)
            },
        )
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = crypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1")
        val t1 = takenAt
        val t2 = takenAt.plusSeconds(600)

        // 1. Initial write fails: no snapshot file exists on disk.
        cache.refreshWithState(owner, t1) {
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertFalse(File(tempDir, MaskedEmailCache.FILE_NAME).exists())

        // Unchanged validation must not create a sidecar when there is no persisted snapshot.
        cache.refreshWithState(owner, t2) { current ->
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = current.jmapState, unchanged = true))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertFalse(File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).exists())

        // 2. Now allow persistence and seed a valid snapshot on disk.
        failEncrypt = false
        cache.refreshWithState(owner, t1) {
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        assertTrue(File(tempDir, MaskedEmailCache.FILE_NAME).exists())

        // 3. Record valid freshness so we can capture the exact snapshotSha256 on disk.
        cache.refreshWithState(owner, t2) { current ->
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = current.jmapState, unchanged = true))
        }
        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()
        val validFreshness = MaskedEmailSnapshotCodec.decodeFreshness(
            File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).readText(Charsets.UTF_8),
        )
        assertEquals("state-1", validFreshness.jmapState)

        val forgedTime = takenAt.plusSeconds(9_999)
        fun readCold(): CachedMasks? = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        ).read(owner)

        // Mismatched snapshot hash must be ignored.
        File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).writeText(
            MaskedEmailSnapshotCodec.encodeFreshness(
                validFreshness.copy(
                    validatedAtEpochMs = forgedTime.toEpochMilli(),
                    snapshotSha256 = "0".repeat(64),
                ),
            ),
            Charsets.UTF_8,
        )
        assertEquals(t1, readCold()?.cachedAt)

        // Mismatched jmapState must be ignored.
        File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).writeText(
            MaskedEmailSnapshotCodec.encodeFreshness(
                validFreshness.copy(
                    validatedAtEpochMs = forgedTime.toEpochMilli(),
                    jmapState = "state-other",
                ),
            ),
            Charsets.UTF_8,
        )
        assertEquals(t1, readCold()?.cachedAt)

        // Legacy/incomplete sidecar missing snapshotSha256 must be ignored.
        File(tempDir, MaskedEmailCache.FRESHNESS_FILE_NAME).writeText(
            """{"owner":"$owner","validatedAtEpochMs":${forgedTime.toEpochMilli()}}""",
            Charsets.UTF_8,
        )
        assertEquals(t1, readCold()?.cachedAt)
    }

    @Test
    fun `unchanged validation queued behind pending snapshot write persists bound freshness once snapshot lands`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val baseCrypto = defaultTestCrypto()
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val m1 = mask("m1")
        val t1 = takenAt
        val t2 = takenAt.plusSeconds(600)

        // Enqueue full write without letting the background writer execute yet.
        cache.refreshWithState(owner, t1) {
            Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
        }
        // Immediately perform unchanged validation before disk write completes.
        cache.refreshWithState(owner, t2) { current ->
            Result.success(SyncedMasks(masks = current!!.masks.masks, jmapState = current.jmapState, unchanged = true))
        }

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        val coldCache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = baseCrypto,
            legacyReader = failingLegacyReader,
        )
        val restored = coldCache.readWithState(owner)
        assertEquals(listOf("m1"), restored?.masks?.masks?.map { it.id })
        assertEquals("state-1", restored?.jmapState)
        assertEquals(t2, restored?.masks?.cachedAt)
        assertEquals(t1, restored?.masks?.contentUpdatedAt)
    }

    /**
     * Before-and-after benchmark on a 500-mask dataset comparing:
     * - Baseline (single shared lock across peekMemory + synchronous encrypted write in refresh + linear scan)
     * - Optimized MaskedEmailCache (lock-free @Volatile Map index + async conflated disk write)
     */
    @Test
    fun `benchmark 500-mask peekMemory p99 under write contention and refresh completion latency`() = runBlocking {
        val masks = (1..500).map { mask("mask-$it") }
        val simulatedEncryptMs = 20L
        val targetId = "mask-500" // worst case for linear scan

        // --- BEFORE (faithful model of previous single-lock synchronous MaskedEmailCache) ---
        val beforeDir = Files.createTempDirectory("fastmask-bench-before").toFile()
        val beforeLock = Any()
        var beforeMemory: CachedMasks? = null
        val beforeFile = File(beforeDir, MaskedEmailCache.FILE_NAME)
        val beforeStagingDir = File(beforeDir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }

        fun beforeRefresh(list: List<MaskedEmail>): List<MaskedEmail> {
            synchronized(beforeLock) {
                val payload = MaskedEmailSnapshotCodec.payload(list, owner, takenAt)
                val staging = File(beforeStagingDir, MaskedEmailCache.FILE_NAME)
                staging.delete()
                Thread.sleep(simulatedEncryptMs)
                staging.writeBytes(MaskedEmailSnapshotCodec.encode(payload).toByteArray())
                Files.move(staging.toPath(), beforeFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
                // Previous code also re-decoded payload on every write.
                beforeMemory = MaskedEmailSnapshotCodec.decode(MaskedEmailSnapshotCodec.encode(payload)).masks
            }
            return list
        }

        fun beforePeek(id: String): MaskedEmail? = synchronized(beforeLock) {
            beforeMemory?.masks?.find { it.id == id }
        }

        // Warmup + measure BEFORE refresh latency
        beforeRefresh(masks)
        val beforeRefreshSamplesUs = (1..5).map {
            measureNanoTime { beforeRefresh(masks) } / 1_000L
        }

        // Measure BEFORE peekMemory p99 while concurrent writes run
        val beforeWriterRunning = AtomicInteger(1)
        val beforeWriterThread = Thread {
            while (beforeWriterRunning.get() == 1) {
                beforeRefresh(masks)
                Thread.sleep(2)
            }
        }
        beforeWriterThread.start()
        Thread.sleep(5)
        val beforePeekSamplesUs = LongArray(200) {
            val t = measureNanoTime { assertNotNull(beforePeek(targetId)) }
            if (it % 20 == 0) Thread.sleep(1)
            t / 1_000L
        }.sorted()
        beforeWriterRunning.set(0)
        beforeWriterThread.join()
        beforeDir.deleteRecursively()

        // --- AFTER (new lock-free volatile snapshot + async conflated disk writer) ---
        val afterScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val baseCrypto = testCrypto()
        try {
            val afterCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = afterScope,
                ioDispatcher = Dispatchers.IO,
                crypto = testCrypto(
                    delegate = baseCrypto,
                    onEncrypt = { plaintext, aad ->
                        Thread.sleep(simulatedEncryptMs)
                        baseCrypto.encrypt(plaintext, aad)
                    },
                ),
                legacyReader = failingLegacyReader,
            )

            // Warmup + measure AFTER refresh latency
            afterCache.refresh(owner, takenAt) { Result.success(masks) }
            afterCache.awaitPendingWrites()
            val afterRefreshSamplesUs = (1..5).map {
                val t = measureNanoTime {
                    afterCache.refresh(owner, takenAt) { Result.success(masks) }
                } / 1_000L
                t
            }

            // Measure AFTER peekMemory p99 while concurrent writes run
            val afterWriterRunning = AtomicInteger(1)
            val afterWriterThread = Thread {
                runBlocking {
                    while (afterWriterRunning.get() == 1) {
                        afterCache.refresh(owner, takenAt) { Result.success(masks) }
                        Thread.sleep(2)
                    }
                }
            }
            afterWriterThread.start()
            Thread.sleep(5)
            val afterPeekSamplesUs = LongArray(200) {
                val t = measureNanoTime { assertNotNull(afterCache.peekMemory(targetId)) }
                if (it % 20 == 0) Thread.sleep(1)
                t / 1_000L
            }.sorted()
            afterWriterRunning.set(0)
            afterWriterThread.join()
            afterCache.awaitPendingWrites()

            val beforePeekP99Us = beforePeekSamplesUs[(beforePeekSamplesUs.size * 99) / 100]
            val afterPeekP99Us = afterPeekSamplesUs[(afterPeekSamplesUs.size * 99) / 100]
            val beforeRefreshMedianUs = beforeRefreshSamplesUs.sorted()[beforeRefreshSamplesUs.size / 2]
            val afterRefreshMedianUs = afterRefreshSamplesUs.sorted()[afterRefreshSamplesUs.size / 2]

            println(
                "BENCHMARK 500-mask: " +
                    "peekMemory p99 BEFORE=${beforePeekP99Us}us AFTER=${afterPeekP99Us}us | " +
                    "refresh median BEFORE=${beforeRefreshMedianUs}us AFTER=${afterRefreshMedianUs}us"
            )

            assertTrue(
                "AFTER peekMemory p99 (${afterPeekP99Us}us) must be much faster than BEFORE (${beforePeekP99Us}us)",
                afterPeekP99Us < 1_000L && afterPeekP99Us < beforePeekP99Us,
            )
            assertTrue(
                "AFTER refresh median (${afterRefreshMedianUs}us) must not wait for ${simulatedEncryptMs}ms encryption (BEFORE=${beforeRefreshMedianUs}us)",
                afterRefreshMedianUs < 5_000L && afterRefreshMedianUs < beforeRefreshMedianUs / 4,
            )
        } finally {
            afterScope.cancel()
        }
    }

    @Test
    fun `snapshotUpdateEvents distinguishes freshness validations from publish, patch, and clear while preserving timestamps`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            crypto = defaultTestCrypto(),
            legacyReader = failingLegacyReader,
        )
        val typedEvents = mutableListOf<com.fastmask.domain.repository.CachedSnapshotUpdate>()
        val untypedCount = AtomicInteger(0)
        val typedCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            cache.snapshotUpdateEvents.collect { typedEvents += it }
        }
        val untypedCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            cache.snapshotUpdates.collect { untypedCount.incrementAndGet() }
        }
        try {
            val m1 = mask("m1", EmailState.ENABLED)
            val m2 = mask("m2", EmailState.ENABLED)

            // 1. Initial publishAndEnqueue -> CONTENT
            cache.refreshWithState(owner, takenAt) {
                Result.success(SyncedMasks(masks = listOf(m1), jmapState = "state-1"))
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            // 2. Unchanged refresh -> recordValidated -> FRESHNESS
            val validatedAt = takenAt.plusSeconds(900)
            cache.refreshWithState(owner, validatedAt) { current ->
                Result.success(
                    SyncedMasks(
                        masks = current!!.masks.masks,
                        jmapState = current.jmapState,
                        unchanged = true,
                    ),
                )
            }
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            val afterValidation = cache.read(owner)
            assertEquals(validatedAt, afterValidation?.cachedAt)
            assertEquals(takenAt, afterValidation?.contentUpdatedAt)

            // 3. patch via upsert -> CONTENT (preserves cachedAt and contentUpdatedAt)
            cache.upsert(owner, m2)
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            val afterUpsert = cache.read(owner)
            assertEquals(validatedAt, afterUpsert?.cachedAt)
            assertEquals(takenAt, afterUpsert?.contentUpdatedAt)

            // 4. patch via patchAll -> CONTENT
            cache.patchAll(owner, mapOf("m2" to UpdateMaskedEmailParams(description = "Updated")))
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            // 5. patch via remove -> CONTENT
            cache.remove(owner, "m2")
            testScheduler.advanceUntilIdle()
            cache.awaitPendingWrites()

            // 6. clear -> CONTENT
            cache.clear()
            testScheduler.advanceUntilIdle()

            assertEquals(
                listOf(
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.FRESHNESS,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                    com.fastmask.domain.repository.CachedSnapshotUpdate.CONTENT,
                ),
                typedEvents,
            )
            assertEquals(6, untypedCount.get())
        } finally {
            typedCollector.cancel()
            untypedCollector.cancel()
        }
    }
}
