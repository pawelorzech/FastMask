package com.fastmask.data.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SettingsBackupCryptoTest {

    private val crypto = SettingsBackupCrypto()

    @Test
    fun `round trip encrypts and decrypts payload and clears passphrase arrays`() {
        val plaintext = """{"version":1,"preferences":{"accent":"SAGE"}}""".toByteArray(Charsets.UTF_8)
        val encryptPassphrase = "correct horse battery staple".toCharArray()

        val envelope = crypto.encrypt(plaintext, encryptPassphrase)

        // Passphrase array must be cleared after key derivation.
        assertTrue(encryptPassphrase.all { it == '\u0000' })
        assertTrue(crypto.hasEnvelopeHeader(envelope))
        // Ciphertext must never contain plaintext.
        assertFalse(envelope.decodeToString().contains("SAGE"))

        val decryptPassphrase = "correct horse battery staple".toCharArray()
        val decrypted = crypto.decrypt(envelope, decryptPassphrase)
        assertTrue(decryptPassphrase.all { it == '\u0000' })
        assertArrayEquals(plaintext, decrypted)
    }

    @Test
    fun `each encryption uses a fresh random salt and IV`() {
        val plaintext = "same payload".toByteArray(Charsets.UTF_8)

        val first = crypto.encrypt(plaintext, "strong-passphrase".toCharArray())
        val second = crypto.encrypt(plaintext, "strong-passphrase".toCharArray())

        val firstSalt = first.copyOfRange(
            SettingsBackupCrypto.SALT_OFFSET,
            SettingsBackupCrypto.SALT_OFFSET + SettingsBackupCrypto.SALT_LENGTH_BYTES,
        )
        val secondSalt = second.copyOfRange(
            SettingsBackupCrypto.SALT_OFFSET,
            SettingsBackupCrypto.SALT_OFFSET + SettingsBackupCrypto.SALT_LENGTH_BYTES,
        )
        val firstIv = first.copyOfRange(
            SettingsBackupCrypto.IV_OFFSET,
            SettingsBackupCrypto.IV_OFFSET + SettingsBackupCrypto.IV_LENGTH_BYTES,
        )
        val secondIv = second.copyOfRange(
            SettingsBackupCrypto.IV_OFFSET,
            SettingsBackupCrypto.IV_OFFSET + SettingsBackupCrypto.IV_LENGTH_BYTES,
        )

        assertFalse(firstSalt.contentEquals(secondSalt))
        assertFalse(firstIv.contentEquals(secondIv))
        assertFalse(first.contentEquals(second))
    }

    @Test
    fun `wrong passphrase is rejected with WrongBackupPassphraseException`() {
        val plaintext = "secret local config".toByteArray(Charsets.UTF_8)
        val envelope = crypto.encrypt(plaintext, "right-passphrase".toCharArray())

        val wrong = "wrong-passphrase".toCharArray()
        assertThrows(WrongBackupPassphraseException::class.java) {
            crypto.decrypt(envelope, wrong)
        }
        assertTrue(wrong.all { it == '\u0000' })
    }

    @Test
    fun `tampering with header iterations salt iv or ciphertext fails authentication`() {
        val plaintext = "authenticated header payload".toByteArray(Charsets.UTF_8)
        val envelope = crypto.encrypt(plaintext, "my-secret-pass".toCharArray())

        // 1. Tamper with iteration count (still >= MIN_KDF_ITERATIONS so header validation passes,
        //    proving AAD + key derivation rejects tampered iterations).
        val tamperedIterations = envelope.copyOf()
        ByteBuffer.wrap(tamperedIterations, SettingsBackupCrypto.ITERATIONS_OFFSET, Int.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(SettingsBackupCrypto.DEFAULT_KDF_ITERATIONS + 1)
        assertThrows(WrongBackupPassphraseException::class.java) {
            crypto.decrypt(tamperedIterations, "my-secret-pass".toCharArray())
        }

        // 2. Tamper with salt byte
        val tamperedSalt = envelope.copyOf()
        tamperedSalt[SettingsBackupCrypto.SALT_OFFSET] =
            (tamperedSalt[SettingsBackupCrypto.SALT_OFFSET].toInt() xor 0x01).toByte()
        assertThrows(WrongBackupPassphraseException::class.java) {
            crypto.decrypt(tamperedSalt, "my-secret-pass".toCharArray())
        }

        // 3. Tamper with IV byte
        val tamperedIv = envelope.copyOf()
        tamperedIv[SettingsBackupCrypto.IV_OFFSET] =
            (tamperedIv[SettingsBackupCrypto.IV_OFFSET].toInt() xor 0x01).toByte()
        assertThrows(WrongBackupPassphraseException::class.java) {
            crypto.decrypt(tamperedIv, "my-secret-pass".toCharArray())
        }

        // 4. Tamper with ciphertext byte
        val tamperedCiphertext = envelope.copyOf()
        tamperedCiphertext[SettingsBackupCrypto.HEADER_LENGTH_BYTES] =
            (tamperedCiphertext[SettingsBackupCrypto.HEADER_LENGTH_BYTES].toInt() xor 0x01).toByte()
        assertThrows(WrongBackupPassphraseException::class.java) {
            crypto.decrypt(tamperedCiphertext, "my-secret-pass".toCharArray())
        }
    }

    @Test
    fun `rejects invalid magic unsupported version low iterations and truncated files`() {
        val envelope = crypto.encrypt("hello".toByteArray(), "passphrase-123".toCharArray())

        // Bad magic
        val badMagic = envelope.copyOf()
        badMagic[0] = 0x00
        assertFalse(crypto.hasEnvelopeHeader(badMagic))
        assertThrows(InvalidBackupEnvelopeException::class.java) {
            crypto.decrypt(badMagic, "passphrase-123".toCharArray())
        }

        // Unsupported version
        val badVersion = envelope.copyOf()
        badVersion[SettingsBackupCrypto.VERSION_OFFSET] = 2
        assertFalse(crypto.hasEnvelopeHeader(badVersion))
        assertThrows(InvalidBackupEnvelopeException::class.java) {
            crypto.decrypt(badVersion, "passphrase-123".toCharArray())
        }

        // Too few iterations
        val lowIterations = envelope.copyOf()
        ByteBuffer.wrap(lowIterations, SettingsBackupCrypto.ITERATIONS_OFFSET, Int.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(1_000)
        assertThrows(InvalidBackupEnvelopeException::class.java) {
            crypto.decrypt(lowIterations, "passphrase-123".toCharArray())
        }

        // Truncated
        val truncated = envelope.copyOfRange(0, SettingsBackupCrypto.HEADER_LENGTH_BYTES)
        assertFalse(crypto.hasEnvelopeHeader(truncated))
        assertThrows(InvalidBackupEnvelopeException::class.java) {
            crypto.decrypt(truncated, "passphrase-123".toCharArray())
        }
    }

    @Test
    fun `rejects passphrases shorter than 8 characters and still clears array`() {
        val shortPass = "short7!".toCharArray()
        assertThrows(IllegalArgumentException::class.java) {
            crypto.encrypt("payload".toByteArray(), shortPass)
        }
        assertTrue(shortPass.all { it == '\u0000' })
    }

    @Test
    fun `new archives use 600k PBKDF2 iterations and minimum 210k archives remain decryptable`() {
        val plaintext = "owasp-kdf-iterations".toByteArray(Charsets.UTF_8)

        val defaultEnvelope = crypto.encrypt(plaintext, "strong-passphrase".toCharArray())
        val recordedIterations = ByteBuffer.wrap(
            defaultEnvelope,
            SettingsBackupCrypto.ITERATIONS_OFFSET,
            Int.SIZE_BYTES,
        ).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(600_000, recordedIterations)
        assertEquals(SettingsBackupCrypto.DEFAULT_KDF_ITERATIONS, recordedIterations)
        assertArrayEquals(plaintext, crypto.decrypt(defaultEnvelope, "strong-passphrase".toCharArray()))

        // Older archive created at MIN_KDF_ITERATIONS (210,000) must still decrypt with default crypto.
        val legacyCrypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS)
        val legacyEnvelope = legacyCrypto.encrypt(plaintext, "strong-passphrase".toCharArray())
        val legacyIterations = ByteBuffer.wrap(
            legacyEnvelope,
            SettingsBackupCrypto.ITERATIONS_OFFSET,
            Int.SIZE_BYTES,
        ).order(ByteOrder.BIG_ENDIAN).int
        assertEquals(210_000, legacyIterations)
        assertArrayEquals(plaintext, crypto.decrypt(legacyEnvelope, "strong-passphrase".toCharArray()))
    }
}
