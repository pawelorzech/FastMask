package com.fastmask.data.local

import kotlinx.coroutines.flow.first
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

class RecentSearchesStoreTest {

    private lateinit var tempDir: File
    private val ownerA = "account:owner-a"
    private val ownerB = "account:owner-b"

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("fastmask-recent-searches-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun testCrypto(): AesGcmCrypto {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    @Test
    fun `encrypts payload on disk and round-trips across fresh store instances`() {
        val crypto = testCrypto()
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)

        store.record(ownerA, "amazon.com")
        store.record(ownerA, "github")

        val file = File(tempDir, RecentSearchesStore.FILE_NAME)
        assertTrue(file.exists())
        val raw = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(raw))
        val rawText = String(raw, Charsets.UTF_8)
        assertFalse("Plaintext query must not appear in encrypted file", rawText.contains("amazon.com"))
        assertFalse("Plaintext query must not appear in encrypted file", rawText.contains("github"))

        val freshStore = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)
        assertEquals(listOf("github", "amazon.com"), freshStore.read(ownerA))
    }

    @Test
    fun `trims whitespace, ignores blank queries, and caps length at 256`() {
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = testCrypto())

        store.record(ownerA, "   ")
        store.record(ownerA, "")
        assertEquals(emptyList<String>(), store.read(ownerA))

        val longQuery = "a".repeat(300)
        store.record(ownerA, "  $longQuery  ")
        store.record(ownerA, "  stripe.com  ")

        val saved = store.read(ownerA)
        assertEquals(2, saved.size)
        assertEquals("stripe.com", saved[0])
        assertEquals(RecentSearchesStore.MAX_QUERY_LENGTH, saved[1].length)
        assertEquals("a".repeat(RecentSearchesStore.MAX_QUERY_LENGTH), saved[1])
    }

    @Test
    fun `deduplicates case-insensitively with newest first and evicts past 25 entries`() {
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = testCrypto())

        for (i in 1..27) {
            store.record(ownerA, "query-$i")
        }

        val afterEviction = store.read(ownerA)
        assertEquals(RecentSearchesStore.MAX_ENTRIES, afterEviction.size)
        assertEquals("query-27", afterEviction.first())
        assertEquals("query-3", afterEviction.last())
        assertFalse(afterEviction.contains("query-1"))
        assertFalse(afterEviction.contains("query-2"))

        // Case-insensitive duplicate promotes to newest with the latest casing.
        store.record(ownerA, "QUERY-10")
        val afterDedup = store.read(ownerA)
        assertEquals(RecentSearchesStore.MAX_ENTRIES, afterDedup.size)
        assertEquals("QUERY-10", afterDedup.first())
        assertEquals(1, afterDedup.count { it.equals("query-10", ignoreCase = true) })
    }

    @Test
    fun `isolates queries by account owner`() {
        val crypto = testCrypto()
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)

        store.record(ownerA, "amazon.com")
        assertEquals(listOf("amazon.com"), store.read(ownerA))
        assertEquals(emptyList<String>(), store.read(ownerB))
    }

    @Test
    fun `corrupt envelope and missing key fail closed to empty list without throwing`() {
        val file = File(tempDir, RecentSearchesStore.FILE_NAME)
        file.writeBytes("not-a-valid-envelope".toByteArray())

        val crypto = testCrypto()
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)
        assertEquals(emptyList<String>(), store.read(ownerA))

        // Valid envelope header with truncated/corrupt body -> CorruptEnvelopeException caught.
        val corruptEnvelope = byteArrayOf(0x46, 0x4D, 0x4B, 0x53, 1, 12, 0, 1, 2)
        file.writeBytes(corruptEnvelope)
        assertEquals(emptyList<String>(), store.read(ownerA))

        // Missing key during decrypt -> KeyMissingException caught.
        val validStore = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)
        validStore.record(ownerA, "github")
        val missingKeyCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
                throw KeyMissingException("missing")
            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray =
                throw KeyMissingException("missing")
            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean = true
        }
        val missingKeyStore = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = missingKeyCrypto)
        assertEquals(emptyList<String>(), missingKeyStore.read(ownerA))
    }

    @Test
    fun `remove deletes single query and clear wipes file and flow`() = runTest {
        val crypto = testCrypto()
        val store = RecentSearchesStore(filesDirProvider = { tempDir }, crypto = crypto)

        store.record(ownerA, "amazon.com")
        store.record(ownerA, "github")
        assertEquals(listOf("github", "amazon.com"), store.recentSearches { ownerA }.first())

        store.remove(ownerA, "GITHUB")
        assertEquals(listOf("amazon.com"), store.recentSearches { ownerA }.first())

        assertTrue(store.clear())
        assertEquals(emptyList<String>(), store.recentSearches { ownerA }.first())
        assertFalse(File(tempDir, RecentSearchesStore.FILE_NAME).exists())
    }

    @Test
    fun `clear returns false and retains persisted history when filesystem deletion fails until retry succeeds`() = runTest {
        val crypto = testCrypto()
        var allowDelete = false
        val store = RecentSearchesStore(
            filesDirProvider = { tempDir },
            crypto = crypto,
            deleteFile = { file -> if (allowDelete) file.delete() else false },
        )

        store.record(ownerA, "amazon.com")
        store.record(ownerA, "github")
        val persistedFile = File(tempDir, RecentSearchesStore.FILE_NAME)
        assertTrue(persistedFile.exists())

        assertFalse("clear must report failure when file deletion returns false", store.clear())
        assertTrue("Persisted file still exists after failed deletion", persistedFile.exists())
        assertEquals(listOf("github", "amazon.com"), store.read(ownerA))
        assertEquals(listOf("github", "amazon.com"), store.recentSearches { ownerA }.first())

        allowDelete = true
        assertTrue("clear must succeed once filesystem deletion succeeds", store.clear())
        assertFalse(persistedFile.exists())
        assertEquals(emptyList<String>(), store.read(ownerA))
        assertEquals(emptyList<String>(), store.recentSearches { ownerA }.first())
    }

    @Test
    fun `removing last query does not claim removal when filesystem deletion fails or throws`() = runTest {
        val crypto = testCrypto()
        var throwOnDelete = true
        val store = RecentSearchesStore(
            filesDirProvider = { tempDir },
            crypto = crypto,
            deleteFile = { file ->
                if (throwOnDelete) throw SecurityException("delete denied") else file.delete()
            },
        )

        store.record(ownerA, "amazon.com")
        val persistedFile = File(tempDir, RecentSearchesStore.FILE_NAME)
        assertTrue(persistedFile.exists())

        val afterFailedRemove = store.remove(ownerA, "amazon.com")
        assertEquals(listOf("amazon.com"), afterFailedRemove)
        assertTrue(persistedFile.exists())
        assertEquals(listOf("amazon.com"), store.read(ownerA))
        assertEquals(listOf("amazon.com"), store.recentSearches { ownerA }.first())

        throwOnDelete = false
        val afterRetryRemove = store.remove(ownerA, "amazon.com")
        assertEquals(emptyList<String>(), afterRetryRemove)
        assertFalse(persistedFile.exists())
        assertEquals(emptyList<String>(), store.recentSearches { ownerA }.first())
    }
}
