package com.fastmask.data.local

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class AutoBackupPassphraseStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newCipher(): AesGcmEnvelopeCipher {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    @Test
    fun saveAndReadRoundTripEncryptsOnDiskAndZeroesCallerBuffer() = runTest {
        val dir = tempFolder.newFolder("files")
        val store = AutoBackupPassphraseStoreImpl(dir, newCipher())
        assertFalse(store.hasPassphrase())
        assertFalse(store.hasPassphraseFlow.first())

        val input = "correct-horse-battery-staple".toCharArray()
        assertTrue(store.savePassphrase(input))

        // Caller buffer must be zeroed after saving.
        assertTrue(input.all { it == '\u0000' })
        assertTrue(store.hasPassphrase())
        assertTrue(store.hasPassphraseFlow.first())

        val file = File(dir, AutoBackupPassphraseStoreImpl.FILE_NAME)
        assertTrue(file.isFile)
        val rawText = file.readBytes().toString(Charsets.UTF_8)
        assertFalse("Plaintext passphrase must never appear on disk", rawText.contains("correct-horse"))

        val read = store.readPassphrase()
        assertArrayEquals("correct-horse-battery-staple".toCharArray(), read)
        read?.fill('\u0000')
    }

    @Test
    fun rejectsPassphraseShorterThanMinimum() = runTest {
        val dir = tempFolder.newFolder("short")
        val store = AutoBackupPassphraseStoreImpl(dir, newCipher())

        val shortChars = "1234567".toCharArray()
        assertFalse(store.savePassphrase(shortChars))
        assertTrue(shortChars.all { it == '\u0000' })
        assertFalse(store.hasPassphrase())
        assertNull(store.readPassphrase())
    }

    @Test
    fun corruptCiphertextReturnsNullAndClearsFlag() = runTest {
        val dir = tempFolder.newFolder("corrupt")
        val store = AutoBackupPassphraseStoreImpl(dir, newCipher())
        assertTrue(store.savePassphrase("valid-passphrase-123".toCharArray()))

        // Tamper with ciphertext bytes so AEAD tag verification fails permanently.
        val file = File(dir, AutoBackupPassphraseStoreImpl.FILE_NAME)
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        file.writeBytes(bytes)

        assertNull(store.readPassphrase())
        assertFalse(store.hasPassphraseFlow.first())
    }

    @Test
    fun clearPassphraseRemovesFileAndUpdatesFlow() = runTest {
        val dir = tempFolder.newFolder("clear")
        val store = AutoBackupPassphraseStoreImpl(dir, newCipher())
        assertTrue(store.savePassphrase("another-strong-passphrase".toCharArray()))
        val file = File(dir, AutoBackupPassphraseStoreImpl.FILE_NAME)
        assertTrue(file.exists())

        store.clearPassphrase()

        assertFalse(file.exists())
        assertFalse(store.hasPassphrase())
        assertFalse(store.hasPassphraseFlow.first())
        assertNull(store.readPassphrase())
    }
}
