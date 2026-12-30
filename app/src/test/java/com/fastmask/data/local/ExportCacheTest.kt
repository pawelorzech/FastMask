package com.fastmask.data.local

import android.content.Context
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskCsv
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.repository.ExportOutcome
import com.fastmask.testutil.mask
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.management.ManagementFactory
import java.time.Instant
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The exported CSV is the only place in the app where every mask is written to
 * disk in plaintext, so its lifetime rules are worth pinning down. Everything
 * goes through the public surface: [ExportCache.export], [ExportCache.clear]
 * and [ExportCache.pruneExpired], asserting on the files that end up on disk.
 */
class ExportCacheTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun cache(
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    ): Pair<ExportCache, File> {
        val cacheDir = temp.newFolder("cache")
        val context = mockk<Context>()
        every { context.cacheDir } returns cacheDir
        return ExportCache(context, ioDispatcher) to File(cacheDir, "exports")
    }

    private suspend fun ExportCache.exportMasks(vararg ids: String): ExportOutcome =
        export { Result.success(ids.map { mask(it) }) }

    @Test
    fun `export writes a timestamped csv with the fetched masks`() = runBlocking {
        val (cache, dir) = cache()

        val outcome = cache.exportMasks("a")

        val file = (outcome as ExportOutcome.Written).file
        assertEquals(dir, file.parentFile)
        assertTrue(file.name, Regex("""fastmask-masks-\d+\.csv""").matches(file.name))
        assertTrue(file.readText().startsWith("email"))
        assertTrue(file.readText().contains("a@fastmail.com"))
    }

    // Ageing out rather than wiping: a share target may still be reading a URI
    // it was granted (a slow upload), so only clearly-stale files go.
    @Test
    fun `export removes exports older than an hour and keeps recent ones`() = runBlocking {
        val (cache, dir) = cache()
        val now = System.currentTimeMillis()
        dir.mkdirs()
        val stale = File(dir, "old.csv").apply {
            writeText("x")
            setLastModified(now - TimeUnit.HOURS.toMillis(2))
        }
        val recent = File(dir, "recent.csv").apply {
            writeText("x")
            setLastModified(now - TimeUnit.MINUTES.toMillis(5))
        }

        cache.exportMasks("a")

        assertTrue("a two-hour-old export should be gone", !stale.exists())
        assertTrue("a five-minute-old export may still be in use", recent.exists())
    }

    /*
     * Audit 2026-07-27. Ageing used to happen only inside the export, so the
     * documented "one hour" retention elapsed only on the NEXT export. A user
     * who exports once — the common case — left a plaintext CSV of every mask
     * they own sitting in the cache directory indefinitely, while every other
     * on-disk copy of that data is Keystore-encrypted. pruneExpired() is now
     * callable on its own and runs at every cold start.
     */
    @Test
    fun `pruneExpired ages out old exports without writing a new one`() {
        val (cache, dir) = cache()
        val now = TimeUnit.DAYS.toMillis(10)
        dir.mkdirs()
        val stale = File(dir, "old.csv").apply {
            writeText("x")
            setLastModified(now - TimeUnit.HOURS.toMillis(2))
        }
        val recent = File(dir, "recent.csv").apply {
            writeText("x")
            setLastModified(now - TimeUnit.MINUTES.toMillis(5))
        }

        cache.pruneExpired(now = now)

        assertTrue("a two-hour-old export should be gone", !stale.exists())
        assertTrue("a five-minute-old export may still be in use", recent.exists())
        assertEquals("pruning must not create an export", 1, dir.listFiles()!!.size)
    }

    // Signing out is the point at which the account's data should stop being on
    // the device — an export written minutes earlier must not outlive it.
    @Test
    fun `clear removes every export regardless of age`() = runBlocking {
        val (cache, dir) = cache()
        cache.exportMasks("a")
        File(dir, "earlier.csv").writeText("x")
        assertEquals(2, dir.listFiles()?.size)

        cache.clear()

        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `clear on a directory that was never created is a no-op`() {
        val (cache, dir) = cache()
        assertTrue(!dir.exists())

        cache.clear()
    }

    // An export is built from a network fetch, so "tap Export on a slow link,
    // then Log out from the same screen before it lands" used to write the
    // account's whole mask list — in plaintext — into the cache directory AFTER
    // the sign-out that was supposed to erase it. Ageing it out an hour later is
    // the wrong remedy for a file that should never have existed.
    @Test
    fun `a sign-out during the fetch abandons the write`() = runBlocking {
        val (cache, dir) = cache()

        val outcome = cache.export {
            cache.clear() // the sign-out lands while the fetch is still in flight
            Result.success(listOf(mask("a")))
        }

        assertEquals(ExportOutcome.Cancelled, outcome)
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `an export that started after the sign-out is written normally`() = runBlocking {
        val (cache, dir) = cache()
        cache.clear()

        // This export's fetch began after the sign-out, so it belongs to the new session.
        val outcome = cache.exportMasks("a")

        assertTrue(outcome is ExportOutcome.Written)
        assertEquals(1, dir.listFiles()?.size)
    }

    @Test
    fun `export reports a failed fetch without touching the disk`() = runBlocking {
        val (cache, dir) = cache()
        val boom = RuntimeException("boom")

        val outcome = cache.export { Result.failure(boom) }

        assertEquals(ExportOutcome.FetchFailed(boom), outcome)
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `clear cannot finish between generation check and file write`() {
        val (cache, dir) = cache()
        val executor = Executors.newFixedThreadPool(2)
        val writeReachedDiskBoundary = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        val clearThread = AtomicReference<Thread>()
        cache.fileWriter = { file, text ->
            writeReachedDiskBoundary.countDown()
            check(releaseWrite.await(5, TimeUnit.SECONDS))
            file.writeText(text)
        }

        try {
            val export = executor.submit<ExportOutcome> { runBlocking { cache.exportMasks("a") } }
            assertTrue(writeReachedDiskBoundary.await(5, TimeUnit.SECONDS))

            val clear = executor.submit {
                clearThread.set(Thread.currentThread())
                cache.clear()
            }
            // Deterministic instead of a negative timed wait: a thread contending for a monitor
            // reports BLOCKED. If clear() did not need the lock the write holds, the thread would
            // finish instead and never be seen blocked.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (clearThread.get()?.state != Thread.State.BLOCKED && !clear.isDone && System.nanoTime() < deadline) {
                Thread.onSpinWait()
            }
            assertEquals(
                "clear must wait until the in-flight file write leaves the critical section",
                Thread.State.BLOCKED,
                clearThread.get()?.state,
            )

            releaseWrite.countDown()
            assertTrue(export.get(5, TimeUnit.SECONDS) is ExportOutcome.Written)
            clear.get(5, TimeUnit.SECONDS)
            assertEquals("clear must leave no plaintext export behind", 0, dir.listFiles()?.size ?: 0)
        } finally {
            releaseWrite.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `export builds csv on ioDispatcher rather than caller thread`() = runBlocking {
        val ioThread = AtomicReference<Thread>()
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "export-io-test").also(ioThread::set)
        }
        try {
            val (cache, _) = cache(ioDispatcher = ioExecutor.asCoroutineDispatcher())
            val backing = listOf(mask("a"), mask("b"))
            val observedThreads = Collections.synchronizedSet(mutableSetOf<Thread>())
            val trackingMasks = object : AbstractList<MaskedEmail>() {
                override val size: Int get() = backing.size
                override fun get(index: Int): MaskedEmail {
                    observedThreads += Thread.currentThread()
                    return backing[index]
                }
            }
            val callerThread = Thread.currentThread()

            val outcome = cache.export { Result.success(trackingMasks) }

            assertTrue(outcome is ExportOutcome.Written)
            assertTrue("expected masks to be iterated during CSV build", observedThreads.isNotEmpty())
            assertFalse(
                "CSV serialization must not run on the caller thread",
                callerThread in observedThreads,
            )
            assertEquals(
                "expected all CSV iterations on ioDispatcher thread",
                setOf(ioThread.get()),
                observedThreads,
            )
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `clear during fetch cancels export without iterating masks`() = runBlocking {
        val (cache, dir) = cache()
        val backing = listOf(mask("a"), mask("b"))
        val elementReads = AtomicInteger(0)
        val trackingMasks = object : AbstractList<MaskedEmail>() {
            override val size: Int get() = backing.size
            override fun get(index: Int): MaskedEmail {
                elementReads.incrementAndGet()
                return backing[index]
            }
        }

        val outcome = cache.export {
            cache.clear()
            Result.success(trackingMasks)
        }

        assertEquals(ExportOutcome.Cancelled, outcome)
        assertEquals("abandoned export must skip CSV serialization", 0, elementReads.get())
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `export propagates CancellationException instead of reporting write failure`() = runBlocking {
        val (cache, dir) = cache()
        cache.fileWriter = { _, _ -> throw CancellationException("export cancelled") }

        try {
            cache.exportMasks("a")
            fail("Expected CancellationException to propagate")
        } catch (expected: CancellationException) {
            assertEquals("export cancelled", expected.message)
        }
        assertEquals(0, dir.listFiles()?.size ?: 0)
    }

    @Test
    fun `cancelling export during csv serialization skips writing plaintext file`() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "export-cancel-test")
        }
        val buildEntered = CountDownLatch(1)
        val releaseBuild = CountDownLatch(1)
        val fileWriterCalled = AtomicBoolean(false)
        try {
            val (cache, dir) = cache(ioDispatcher = ioExecutor.asCoroutineDispatcher())
            cache.fileWriter = { file, text ->
                fileWriterCalled.set(true)
                file.writeText(text)
            }
            val backing = listOf(mask("a"))
            val blockingMasks = object : AbstractList<MaskedEmail>() {
                override val size: Int get() = backing.size
                override fun get(index: Int): MaskedEmail {
                    buildEntered.countDown()
                    check(releaseBuild.await(5, TimeUnit.SECONDS))
                    return backing[index]
                }
            }

            val job = launch(Dispatchers.Default) {
                cache.export { Result.success(blockingMasks) }
            }

            assertTrue(buildEntered.await(5, TimeUnit.SECONDS))
            job.cancel()
            releaseBuild.countDown()
            job.join()

            assertTrue(job.isCancelled)
            assertFalse("cancelled export must not invoke fileWriter", fileWriterCalled.get())
            assertEquals("cancelled export must not persist plaintext csv", 0, dir.listFiles()?.size ?: 0)
        } finally {
            releaseBuild.countDown()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `export of 5000 masks keeps caller thread cpu work near zero with identical csv output`() {
        val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "export-caller-bench")
        }
        val ioThreadId = AtomicLong(-1L)
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            @Suppress("DEPRECATION")
            Thread(runnable, "export-io-bench").also { ioThreadId.set(it.id) }
        }
        try {
            val (cache, _) = cache(ioDispatcher = ioExecutor.asCoroutineDispatcher())
            val baseTime = Instant.parse("2026-01-15T10:30:00Z")
            val masks = List(5_000) { i ->
                mask(
                    id = "mask-$i",
                    state = if (i % 3 == 0) EmailState.DISABLED else EmailState.ENABLED,
                    forDomain = "service-$i.example.com",
                    description = if (i % 10 == 0) "=HYPERLINK(\"https://example.com/$i\",\"note, $i\")" else "Account #$i, \"quoted\" note",
                    url = "https://service-$i.example.com/signup",
                    createdAt = baseTime.plusSeconds(i.toLong()),
                    lastMessageAt = baseTime.plusSeconds(i.toLong() + 60L),
                )
            }

            // Warm up JIT and both threads before measuring.
            callerExecutor.submit {
                runBlocking { cache.export { Result.success(masks.take(200)) } }
            }.get(10, TimeUnit.SECONDS)

            val threadBean = ManagementFactory.getThreadMXBean()
            val measureCpu = threadBean.isThreadCpuTimeSupported && threadBean.isThreadCpuTimeEnabled
            var callerCpuNs = 0L
            var ioCpuNs = 0L

            val outcome = callerExecutor.submit<ExportOutcome> {
                runBlocking {
                    @Suppress("DEPRECATION")
                    val callerId = Thread.currentThread().id
                    val ioId = ioThreadId.get()
                    val callerStart = if (measureCpu) threadBean.getThreadCpuTime(callerId) else 0L
                    val ioStart = if (measureCpu && ioId > 0) threadBean.getThreadCpuTime(ioId) else 0L

                    val result = cache.export { Result.success(masks) }

                    if (measureCpu) {
                        callerCpuNs = threadBean.getThreadCpuTime(callerId) - callerStart
                        if (ioId > 0) {
                            ioCpuNs = threadBean.getThreadCpuTime(ioId) - ioStart
                        }
                    }
                    result
                }
            }.get(30, TimeUnit.SECONDS)

            val file = (outcome as ExportOutcome.Written).file
            assertEquals(MaskCsv.build(masks), file.readText())
            if (measureCpu) {
                println(
                    "ExportCache 5000-mask CPU: caller=${"%.2f".format(callerCpuNs / 1_000_000.0)}ms, " +
                        "io=${"%.2f".format(ioCpuNs / 1_000_000.0)}ms",
                )
                assertTrue(
                    "expected caller CPU (${callerCpuNs}ns) to be far lower than IO CPU (${ioCpuNs}ns)",
                    callerCpuNs * 5 < ioCpuNs,
                )
            }
        } finally {
            callerExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }
}
