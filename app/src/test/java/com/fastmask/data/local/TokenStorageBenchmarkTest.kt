package com.fastmask.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.Key
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Before-and-after microbenchmarks for [TokenStorage.getToken] and
 * [KeystoreKeyManager.getExistingKey], covering both single-threaded and
 * concurrent repository call patterns.
 */
class TokenStorageBenchmarkTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun generateTestKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun benchmarkTokenStorageGetTokenSingleThreadedAndConcurrent() {
        val dir = tempFolder.newFolder("token_bench")
        val key = generateTestKey()
        val baseCrypto = AesGcmEnvelopeCipher(keyProvider = { key })
        val token = "fmu1-benchmark-api-token-value"
        val emptyLegacy = object : LegacyTokenStore {
            override fun hasLegacyStore(): Boolean = false
            override fun readToken(): String? = null
            override fun deleteLegacyStore() = Unit
        }
        TokenStorage(dir, baseCrypto, emptyLegacy).saveToken(token)

        val uncachedDecrypts = AtomicInteger(0)
        val uncachedCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                baseCrypto.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                uncachedDecrypts.incrementAndGet()
                return baseCrypto.decrypt(envelope, associatedData)
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                baseCrypto.hasEnvelopeHeader(bytes)
        }

        val cachedDecrypts = AtomicInteger(0)
        val cachedCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                baseCrypto.encrypt(plaintext, associatedData)

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                cachedDecrypts.incrementAndGet()
                return baseCrypto.decrypt(envelope, associatedData)
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean =
                baseCrypto.hasEnvelopeHeader(bytes)
        }

        // Warm up JIT
        repeat(50) {
            TokenStorage(dir, baseCrypto, emptyLegacy).getToken()
        }

        val iterations = 500
        // Before (uncached): simulates every call reading disk + AES-GCM decrypting under a lock
        val beforeStartNs = System.nanoTime()
        repeat(iterations) {
            assertEquals(token, TokenStorage(dir, uncachedCrypto, emptyLegacy).getToken())
        }
        val beforeElapsedNs = System.nanoTime() - beforeStartNs

        // After (cached): single TokenStorage instance serving steady-state reads from memory
        val cachedStorage = TokenStorage(dir, cachedCrypto, emptyLegacy)
        val afterStartNs = System.nanoTime()
        repeat(iterations) {
            assertEquals(token, cachedStorage.getToken())
        }
        val afterElapsedNs = System.nanoTime() - afterStartNs

        // Concurrent benchmark (8 threads x 200 reads)
        val threads = 8
        val perThread = 200
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val concurrentUncachedStartNs = System.nanoTime()
            val uncachedTasks = List(threads) {
                Callable {
                    repeat(perThread) {
                        assertEquals(token, TokenStorage(dir, baseCrypto, emptyLegacy).getToken())
                    }
                }
            }
            pool.invokeAll(uncachedTasks).forEach { it.get() }
            val concurrentUncachedNs = System.nanoTime() - concurrentUncachedStartNs

            val concurrentCachedStorage = TokenStorage(dir, cachedCrypto, emptyLegacy)
            val concurrentCachedStartNs = System.nanoTime()
            val cachedTasks = List(threads) {
                Callable {
                    repeat(perThread) {
                        assertEquals(token, concurrentCachedStorage.getToken())
                    }
                }
            }
            pool.invokeAll(cachedTasks).forEach { it.get() }
            val concurrentCachedNs = System.nanoTime() - concurrentCachedStartNs

            println(
                "TokenStorage.getToken ($iterations seq): " +
                    "before=${beforeElapsedNs / 1_000_000.0}ms (${uncachedDecrypts.get()} decrypts), " +
                    "after=${afterElapsedNs / 1_000_000.0}ms (1 decrypt), " +
                    "speedup=${"%.1f".format(beforeElapsedNs.toDouble() / afterElapsedNs.coerceAtLeast(1L))}x",
            )
            println(
                "TokenStorage.getToken (${threads}x$perThread concurrent): " +
                    "before=${concurrentUncachedNs / 1_000_000.0}ms, " +
                    "after=${concurrentCachedNs / 1_000_000.0}ms, " +
                    "speedup=${"%.1f".format(concurrentUncachedNs.toDouble() / concurrentCachedNs.coerceAtLeast(1L))}x",
            )

            assertEquals(iterations, uncachedDecrypts.get())
            // 1 decrypt for sequential cachedStorage + 1 decrypt for concurrentCachedStorage
            assertEquals(2, cachedDecrypts.get())
            assertTrue(
                "Cached sequential reads should be faster than uncached disk+decrypt reads",
                afterElapsedNs < beforeElapsedNs,
            )
            assertTrue(
                "Cached concurrent reads should be faster than uncached concurrent reads",
                concurrentCachedNs < concurrentUncachedNs,
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun benchmarkKeystoreKeyManagerGetExistingKey() {
        val key = generateTestKey()
        val uncachedLoads = AtomicInteger(0)
        val cachedLoads = AtomicInteger(0)

        fun createManager(counter: AtomicInteger) = KeystoreKeyManager(
            alias = "bench-alias",
            openKeyStore = {
                counter.incrementAndGet()
                // Minimal deterministic work representing KeyStore.load + Binder IPC lookup
                val backend = object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = alias == "bench-alias"
                    override fun getKey(alias: String): Key? = key
                    override fun deleteEntry(alias: String) = Unit
                }
                Thread.yield()
                backend
            },
            generateKey = { error("Not expected") },
        )

        val iterations = 2_000
        // Warm up
        repeat(100) { createManager(AtomicInteger()).getExistingKey() }

        // Before (uncached): opens KeyStore and queries alias on every call
        val beforeStartNs = System.nanoTime()
        repeat(iterations) {
            assertEquals(key, createManager(uncachedLoads).getExistingKey())
        }
        val beforeElapsedNs = System.nanoTime() - beforeStartNs

        // After (cached): reuses opaque SecretKey handle after first load
        val cachedManager = createManager(cachedLoads)
        val afterStartNs = System.nanoTime()
        repeat(iterations) {
            assertEquals(key, cachedManager.getExistingKey())
        }
        val afterElapsedNs = System.nanoTime() - afterStartNs

        println(
            "KeystoreKeyManager.getExistingKey ($iterations calls): " +
                "before=${beforeElapsedNs / 1_000_000.0}ms (${uncachedLoads.get()} loads), " +
                "after=${afterElapsedNs / 1_000_000.0}ms (${cachedLoads.get()} load), " +
                "speedup=${"%.1f".format(beforeElapsedNs.toDouble() / afterElapsedNs.coerceAtLeast(1L))}x",
        )

        assertEquals(iterations, uncachedLoads.get())
        assertEquals(1, cachedLoads.get())
        assertTrue(
            "Cached KeystoreKeyManager.getExistingKey should be faster than uncached KeyStore loads",
            afterElapsedNs < beforeElapsedNs,
        )
    }
}
