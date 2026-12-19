package com.fastmask.data.local

import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.measureNanoTime

@OptIn(ExperimentalCoroutinesApi::class)
class MaskedEmailCacheUnitTest {

    private lateinit var tempDir: File
    private val owner = "owner-a"
    private val otherOwner = "owner-b"
    private val takenAt: Instant = Instant.parse("2026-07-24T09:00:00Z")

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("fastmask-cache-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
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

    private fun plainStorage(
        onWrite: (File, ByteArray) -> Unit = { f, bytes -> f.writeBytes(bytes) },
        onRead: (File) -> ByteArray = { f -> f.readBytes() },
    ): EncryptedFileStorage = object : EncryptedFileStorage {
        override fun write(file: File, bytes: ByteArray) = onWrite(file, bytes)
        override fun read(file: File): ByteArray = onRead(file)
    }

    @Test
    fun `refresh returns fetched masks before disk encryption completes and updates peekMemory immediately`() = runBlocking {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                storage = plainStorage(
                    onWrite = { file, bytes ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        file.writeBytes(bytes)
                    },
                ),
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
                File(tempDir, "masked_emails_cache.bin").exists(),
            )
            assertTrue("background writer should start on ioDispatcher", writeStarted.await(5, TimeUnit.SECONDS))

            allowWriteFinish.countDown()
            cache.awaitPendingWrites()

            assertTrue(File(tempDir, "masked_emails_cache.bin").exists())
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
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                storage = plainStorage(
                    onWrite = { file, bytes ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        file.writeBytes(bytes)
                    },
                ),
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
        try {
            val seedCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                storage = plainStorage(),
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
                storage = plainStorage(
                    onRead = { file ->
                        readStarted.countDown()
                        assertTrue(allowReadFinish.await(5, TimeUnit.SECONDS))
                        file.readBytes()
                    },
                ),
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
    fun `clear immediately hides masks from peekMemory and prevents in-flight write from recreating cache file`() = runBlocking {
        val writeStarted = CountDownLatch(1)
        val allowWriteFinish = CountDownLatch(1)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val cache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = scope,
                ioDispatcher = Dispatchers.IO,
                storage = plainStorage(
                    onWrite = { file, bytes ->
                        writeStarted.countDown()
                        assertTrue(allowWriteFinish.await(5, TimeUnit.SECONDS))
                        file.writeBytes(bytes)
                    },
                ),
            )
            cache.refresh(owner, takenAt) { Result.success(listOf(mask("secret"))) }
            assertNotNull(cache.peekMemory("secret"))
            assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

            // Start clear() on another thread: it clears memory immediately, then waits for diskLock.
            val clearDone = CountDownLatch(1)
            val clearThread = Thread {
                cache.clear()
                clearDone.countDown()
            }
            clearThread.start()

            // Wait briefly for clear() to clear memoryCache before releasing the in-flight write.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (cache.peekMemory("secret") != null && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertNull("clear() must immediately hide cached masks from peekMemory", cache.peekMemory("secret"))

            // Now let the in-flight write finish its encryption step.
            allowWriteFinish.countDown()
            assertTrue("clear() should finish after in-flight write releases diskLock", clearDone.await(5, TimeUnit.SECONDS))
            cache.awaitPendingWrites()

            assertNull(cache.peekMemory("secret"))
            assertNull(cache.read(owner))
            assertFalse("cache file must not be recreated after clear", File(tempDir, "masked_emails_cache.bin").exists())
            assertFalse(
                "staging file must not remain after clear",
                File(File(tempDir, "cache_staging"), "masked_emails_cache.bin").exists(),
            )
        } finally {
            allowWriteFinish.countDown()
            scope.cancel()
        }
    }

    @Test
    fun `clear cancels queued writes so they never hit disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writeCount = AtomicInteger(0)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            storage = plainStorage(
                onWrite = { file, bytes ->
                    writeCount.incrementAndGet()
                    file.writeBytes(bytes)
                },
            ),
        )

        cache.refresh(owner, takenAt) { Result.success(listOf(mask("queued"))) }
        assertNotNull(cache.peekMemory("queued"))

        // Clear before the StandardTestDispatcher ever executes the queued writer coroutine.
        cache.clear()
        assertNull(cache.peekMemory("queued"))

        testScheduler.advanceUntilIdle()
        cache.awaitPendingWrites()

        assertEquals(0, writeCount.get())
        assertFalse(File(tempDir, "masked_emails_cache.bin").exists())
        assertNull(cache.read(owner))
    }

    @Test
    fun `queued writes are conflated so only the newest valid ticket is written to disk`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val writeCount = AtomicInteger(0)
        val cache = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            storage = plainStorage(
                onWrite = { file, bytes ->
                    writeCount.incrementAndGet()
                    file.writeBytes(bytes)
                },
            ),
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
            storage = plainStorage(),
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
            storage = plainStorage(),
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
        val writer = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            storage = plainStorage(),
        )
        writer.refresh(owner, takenAt) { Result.success(listOf(mask("m1"), mask("m2"))) }
        testScheduler.advanceUntilIdle()
        writer.awaitPendingWrites()

        // Cold instance with empty memoryCache.
        val reader = MaskedEmailCache(
            filesDirProvider = { tempDir },
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            storage = plainStorage(),
        )
        assertNull(reader.peekMemory("m1"))
        assertNull(reader.read(otherOwner))
        assertNull(reader.peekMemory("m1"))

        val restored = reader.read(owner)
        assertEquals(listOf("m1", "m2"), restored?.masks?.map { it.id })
        assertEquals("m2", reader.peekMemory("m2")?.id)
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
        val beforeFile = File(beforeDir, "masked_emails_cache.bin")
        val beforeStagingDir = File(beforeDir, "cache_staging").apply { mkdirs() }

        fun beforeRefresh(list: List<MaskedEmail>): List<MaskedEmail> {
            synchronized(beforeLock) {
                val payload = MaskedEmailSnapshotCodec.payload(list, owner, takenAt)
                val staging = File(beforeStagingDir, "masked_emails_cache.bin")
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
        try {
            val afterCache = MaskedEmailCache(
                filesDirProvider = { tempDir },
                appScope = afterScope,
                ioDispatcher = Dispatchers.IO,
                storage = plainStorage(
                    onWrite = { file, bytes ->
                        Thread.sleep(simulatedEncryptMs)
                        file.writeBytes(bytes)
                    },
                ),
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
}
