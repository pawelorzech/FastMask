package com.fastmask.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator

class TokenStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testCrypto(): AesGcmCrypto {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    private class FakeLegacyTokenStore(
        var token: String? = null,
        var present: Boolean = token != null,
        var failOnRead: Boolean = false,
    ) : LegacyTokenStore {
        var deleteCount = 0

        override fun hasLegacyStore(): Boolean = present

        override fun readToken(): String? {
            if (failOnRead) throw GeneralSecurityException("Corrupt legacy prefs")
            return token
        }

        override fun deleteLegacyStore() {
            deleteCount++
            present = false
            token = null
        }
    }

    @Test
    fun saveGetHasAndClearRoundTrip() {
        val dir = tempFolder.newFolder("files")
        val storage = TokenStorage(dir, testCrypto(), FakeLegacyTokenStore())

        assertFalse(storage.hasToken())
        assertNull(storage.getToken())

        storage.saveToken("fmu1-test-token")

        assertTrue(storage.hasToken())
        assertEquals("fmu1-test-token", storage.getToken())

        storage.clearToken()

        assertFalse(storage.hasToken())
        assertNull(storage.getToken())
        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
    }

    @Test
    fun tokenNeverAppearsInPlaintextOnDisk() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val storage = TokenStorage(dir, crypto, FakeLegacyTokenStore())

        storage.saveToken("fmu1-super-secret-token")

        val file = File(dir, TokenStorage.FILE_NAME)
        assertTrue(file.exists())
        val raw = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("fmu1-super-secret-token"))
    }

    @Test
    fun tokenPersistsAcrossFreshInstanceRestart() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()

        TokenStorage(dir, crypto, FakeLegacyTokenStore()).saveToken("fmu1-persisted")

        val restarted = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        assertEquals("fmu1-persisted", restarted.getToken())
    }

    @Test
    fun lazyMigrationOnReadWritesNewFileAndDeletesLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val legacy = FakeLegacyTokenStore(token = "fmu1-legacy-token")
        val storage = TokenStorage(dir, crypto, legacy)

        assertEquals("fmu1-legacy-token", storage.getToken())
        assertFalse("Legacy store should be deleted after verified migration", legacy.present)
        assertEquals(1, legacy.deleteCount)
        assertTrue(File(dir, TokenStorage.FILE_NAME).exists())

        // Fresh instance with no legacy store reads back from the migrated file.
        val restarted = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        assertEquals("fmu1-legacy-token", restarted.getToken())
    }

    @Test
    fun lazyMigrationPreservesLegacyStoreIfNewWriteFails() {
        val dir = tempFolder.newFolder("files")
        val failingCrypto = object : AesGcmCrypto {
            override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
                throw GeneralSecurityException("Keystore temporarily unavailable")
            }

            override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
                throw GeneralSecurityException("Not used")
            }

            override fun hasEnvelopeHeader(bytes: ByteArray): Boolean = false
        }
        val legacy = FakeLegacyTokenStore(token = "fmu1-legacy-token")
        val storage = TokenStorage(dir, failingCrypto, legacy)

        assertEquals("fmu1-legacy-token", storage.getToken())
        assertTrue("Legacy store must remain intact if migration fails", legacy.present)
        assertEquals(0, legacy.deleteCount)
        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
    }

    @Test
    fun corruptTokenFileClearsStoreAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val storage = TokenStorage(dir, crypto, FakeLegacyTokenStore())
        storage.saveToken("fmu1-good")

        val file = File(dir, TokenStorage.FILE_NAME)
        file.writeBytes(ByteArray(48) { 0x5A })

        assertNull(storage.getToken())
        assertFalse("Corrupt token file should be deleted", file.exists())
        assertFalse(storage.hasToken())
    }

    @Test
    fun corruptLegacyStoreDeletesLegacyAndReturnsNull() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(present = true, failOnRead = true)
        val storage = TokenStorage(dir, testCrypto(), legacy)

        assertNull(storage.getToken())
        assertFalse(legacy.present)
        assertEquals(1, legacy.deleteCount)
    }

    @Test
    fun saveTokenDeletesLeftoverLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(token = "fmu1-old")
        val storage = TokenStorage(dir, testCrypto(), legacy)

        storage.saveToken("fmu1-new")

        assertFalse(legacy.present)
        assertEquals("fmu1-new", storage.getToken())
    }

    @Test
    fun clearTokenDeletesNewFileTempFileAndLegacyStore() {
        val dir = tempFolder.newFolder("files")
        val legacy = FakeLegacyTokenStore(token = "fmu1-old")
        val storage = TokenStorage(dir, testCrypto(), legacy)
        val tempFile = File(dir, TokenStorage.TEMP_FILE_NAME).apply { writeBytes(byteArrayOf(1, 2)) }
        File(dir, TokenStorage.FILE_NAME).writeBytes(byteArrayOf(3, 4))

        storage.clearToken()

        assertFalse(File(dir, TokenStorage.FILE_NAME).exists())
        assertFalse(tempFile.exists())
        assertFalse(legacy.present)
    }
}
