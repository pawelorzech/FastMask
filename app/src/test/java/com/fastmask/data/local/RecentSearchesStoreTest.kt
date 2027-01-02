package com.fastmask.data.local

import com.fastmask.ui.list.MaskedEmailListViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class RecentSearchesStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun testCrypto(): AesGcmEnvelopeCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    private fun store(
        dir: File = temp.root,
        crypto: AesGcmCrypto = testCrypto(),
    ) = RecentSearchesStore(
        filesDirProvider = { dir },
        crypto = crypto,
    )

    @Test
    fun `encrypts queries on disk and round-trips through AES-256-GCM`() = runTest {
        val dir = temp.newFolder("roundtrip")
        val crypto = testCrypto()
        val firstStore = store(dir, crypto)

        firstStore.record("account:alice", "  amazon.com  ")
        firstStore.record("account:alice", "github")

        val file = File(dir, RecentSearchesStore.FILE_NAME)
        assertTrue(file.exists())
        val rawBytes = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(rawBytes))
        val rawText = rawBytes.toString(Charsets.UTF_8)
        assertFalse("Plaintext query must not appear on disk", rawText.contains("amazon.com"))
        assertFalse("Plaintext query must not appear on disk", rawText.contains("github"))

        val reloadedStore = store(dir, crypto)
        assertEquals(listOf("github", "amazon.com"), reloadedStore.read("account:alice"))
        assertEquals(
            listOf("github", "amazon.com"),
            reloadedStore.recentSearches { "account:alice" }.first(),
        )
    }

    @Test
    fun `deduplicates case-insensitively with newest first and ignores blank queries`() {
        val store = store()
        store.record("owner-1", "   ")
        store.record("owner-1", "")
        store.record("owner-1", "Amazon")
        store.record("owner-1", "github")
        store.record("owner-1", "  amazon  ")

        assertEquals(listOf("amazon", "github"), store.read("owner-1"))
    }

    @Test
    fun `caps query length at MAX_SEARCH_QUERY_LENGTH and evicts oldest beyond 25 entries`() {
        assertEquals(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH, RecentSearchesStore.MAX_QUERY_LENGTH)
        val store = store()

        val longQuery = "a".repeat(MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH + 40)
        store.record("owner-1", longQuery)
        assertEquals(
            MaskedEmailListViewModel.MAX_SEARCH_QUERY_LENGTH,
            store.read("owner-1").single().length,
        )

        store.clear()
        for (i in 1..30) {
            store.record("owner-1", "query-$i")
        }

        val saved = store.read("owner-1")
        assertEquals(RecentSearchesStore.MAX_ENTRIES, saved.size)
        assertEquals("query-30", saved.first())
        assertEquals("query-6", saved.last())
        assertFalse(saved.contains("query-5"))
    }

    @Test
    fun `isolates entries by owner`() {
        val dir = temp.newFolder("owner")
        val crypto = testCrypto()
        val store = store(dir, crypto)

        store.record("account:a", "secret-a")
        assertEquals(listOf("secret-a"), store.read("account:a"))
        assertEquals(emptyList<String>(), store.read("account:b"))
    }

    @Test
    fun `corrupt envelope and missing key fail closed to empty list without crashing`() {
        val dir = temp.newFolder("corrupt")
        val file = File(dir, RecentSearchesStore.FILE_NAME)
        file.writeBytes("not-an-fmks-envelope".toByteArray())

        val corruptStore = store(dir, testCrypto())
        assertEquals(emptyList<String>(), corruptStore.read("owner-1"))

        val missingKeyCrypto = AesGcmEnvelopeCipher(
            keyProvider = { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() },
            decryptKeyProvider = { throw KeyMissingException("missing") },
        )
        val validStore = store(dir, missingKeyCrypto)
        validStore.record("owner-1", "stripe")
        val freshReader = store(dir, missingKeyCrypto)
        assertEquals(emptyList<String>(), freshReader.read("owner-1"))
    }

    @Test
    fun `remove deletes single query case-insensitively and clear removes encrypted file`() {
        val dir = temp.newFolder("remove-clear")
        val store = store(dir, testCrypto())
        store.record("owner-1", "Amazon")
        store.record("owner-1", "GitHub")

        store.remove("owner-1", "amazon")
        assertEquals(listOf("GitHub"), store.read("owner-1"))

        assertTrue(store.clear())
        assertEquals(emptyList<String>(), store.read("owner-1"))
        assertFalse(File(dir, RecentSearchesStore.FILE_NAME).exists())
    }

    @Test
    fun `clear returns false and retains entries when deletion fails or throws`() {
        val dir = temp.newFolder("clear-fail")
        var allowDelete = false
        var throwOnDelete = false
        val store = RecentSearchesStore(
            filesDirProvider = { dir },
            crypto = testCrypto(),
            deleteFile = { file ->
                if (throwOnDelete) throw SecurityException("denied")
                if (allowDelete) file.delete() else false
            },
        )
        store.record("owner-1", "amazon.com")

        // deleteFile returns false -> clear returns false and preserves data.
        assertFalse(store.clear())
        assertTrue(File(dir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(listOf("amazon.com"), store.read("owner-1"))

        // deleteFile throws -> clear returns false and preserves data.
        throwOnDelete = true
        assertFalse(store.clear())
        assertEquals(listOf("amazon.com"), store.read("owner-1"))

        // Removing the last entry while delete fails also retains persisted data.
        throwOnDelete = false
        store.remove("owner-1", "amazon.com")
        assertTrue(File(dir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(listOf("amazon.com"), store.read("owner-1"))

        // Once deletion succeeds, clear returns true and wipes the file.
        allowDelete = true
        assertTrue(store.clear())
        assertFalse(File(dir, RecentSearchesStore.FILE_NAME).exists())
        assertEquals(emptyList<String>(), store.read("owner-1"))
    }
}
