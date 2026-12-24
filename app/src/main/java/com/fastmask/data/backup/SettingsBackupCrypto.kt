package com.fastmask.data.backup

import com.fastmask.domain.model.MIN_BACKUP_PASSPHRASE_LENGTH
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal class InvalidBackupEnvelopeException(message: String) : GeneralSecurityException(message)

internal class WrongBackupPassphraseException(cause: Throwable? = null) :
    GeneralSecurityException("Invalid backup passphrase or tampered archive", cause)

/**
 * Password-based authenticated encryption for `.fastmask-backup` archives.
 *
 * Versioned binary envelope (following `KeystoreAesGcm.kt`):
 *
 *   [0..3]   Magic bytes: "FMBK" (0x46, 0x4D, 0x42, 0x4B)
 *   [4]      Format version: 1
 *   [5..8]   PBKDF2-HMAC-SHA256 iteration count (4-byte big-endian int, default 600,000, >= 210,000)
 *   [9..24]  16-byte random salt
 *   [25..36] 12-byte random IV
 *   [37..]   AES-256-GCM ciphertext + 16-byte authentication tag
 *
 * The entire 37-byte header (`[0..36]`) is bound as GCM associated data (AAD) so
 * tampering with magic, version, iteration count, salt, or IV fails authentication.
 */
internal class SettingsBackupCrypto(
    private val secureRandom: SecureRandom = SecureRandom(),
    private val defaultIterations: Int = DEFAULT_KDF_ITERATIONS,
) {
    init {
        require(defaultIterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            "KDF iterations must be within $MIN_KDF_ITERATIONS..$MAX_KDF_ITERATIONS"
        }
    }

    /**
     * Encrypts [plaintext] using [passphrase] and returns the versioned binary envelope.
     * Always clears [passphrase] before returning.
     */
    fun encrypt(plaintext: ByteArray, passphrase: CharArray): ByteArray {
        val keyBytes = try {
            if (passphrase.size < MIN_BACKUP_PASSPHRASE_LENGTH) {
                throw IllegalArgumentException("Passphrase must be at least $MIN_BACKUP_PASSPHRASE_LENGTH characters")
            }
            val salt = ByteArray(SALT_LENGTH_BYTES).also(secureRandom::nextBytes)
            val iv = ByteArray(IV_LENGTH_BYTES).also(secureRandom::nextBytes)
            val header = buildHeader(
                version = FORMAT_VERSION,
                iterations = defaultIterations,
                salt = salt,
                iv = iv,
            )
            val derived = deriveAesKeyBytes(passphrase, salt, defaultIterations)
            try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                val keySpec = SecretKeySpec(derived, KEY_ALGORITHM)
                cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_LENGTH_BITS, iv))
                cipher.updateAAD(header)
                val ciphertextAndTag = cipher.doFinal(plaintext)

                ByteArray(header.size + ciphertextAndTag.size).also { envelope ->
                    header.copyInto(envelope, destinationOffset = 0)
                    ciphertextAndTag.copyInto(envelope, destinationOffset = header.size)
                }
            } finally {
                derived.fill(0)
            }
        } finally {
            passphrase.fill('\u0000')
        }
        return keyBytes
    }

    /**
     * Decrypts [envelope] using [passphrase].
     * Always clears [passphrase] before returning.
     *
     * Throws [InvalidBackupEnvelopeException] for malformed/unsupported headers and
     * [WrongBackupPassphraseException] when GCM authentication fails.
     */
    fun decrypt(envelope: ByteArray, passphrase: CharArray): ByteArray {
        return try {
            if (!hasEnvelopeHeader(envelope)) {
                throw InvalidBackupEnvelopeException("Invalid backup envelope magic")
            }
            if (envelope.size < MIN_ENVELOPE_LENGTH_BYTES) {
                throw InvalidBackupEnvelopeException("Backup envelope truncated")
            }
            val version = envelope[VERSION_OFFSET]
            if (version != FORMAT_VERSION) {
                throw InvalidBackupEnvelopeException("Unsupported backup envelope version: $version")
            }
            val iterations = ByteBuffer.wrap(envelope, ITERATIONS_OFFSET, Int.SIZE_BYTES)
                .order(ByteOrder.BIG_ENDIAN)
                .int
            if (iterations < MIN_KDF_ITERATIONS || iterations > MAX_KDF_ITERATIONS) {
                throw InvalidBackupEnvelopeException("Unsupported KDF iteration count: $iterations")
            }

            val salt = envelope.copyOfRange(SALT_OFFSET, SALT_OFFSET + SALT_LENGTH_BYTES)
            val iv = envelope.copyOfRange(IV_OFFSET, IV_OFFSET + IV_LENGTH_BYTES)
            val header = envelope.copyOfRange(0, HEADER_LENGTH_BYTES)
            val ciphertextLength = envelope.size - HEADER_LENGTH_BYTES
            if (ciphertextLength < TAG_LENGTH_BYTES) {
                throw InvalidBackupEnvelopeException("Backup payload shorter than GCM tag")
            }

            val derived = deriveAesKeyBytes(passphrase, salt, iterations)
            try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                val keySpec = SecretKeySpec(derived, KEY_ALGORITHM)
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_LENGTH_BITS, iv))
                cipher.updateAAD(header)
                try {
                    cipher.doFinal(envelope, HEADER_LENGTH_BYTES, ciphertextLength)
                } catch (e: AEADBadTagException) {
                    throw WrongBackupPassphraseException(e)
                }
            } finally {
                derived.fill(0)
            }
        } finally {
            passphrase.fill('\u0000')
        }
    }

    fun hasEnvelopeHeader(bytes: ByteArray): Boolean {
        if (bytes.size < MIN_ENVELOPE_LENGTH_BYTES) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return bytes[VERSION_OFFSET] == FORMAT_VERSION
    }

    private fun buildHeader(
        version: Byte,
        iterations: Int,
        salt: ByteArray,
        iv: ByteArray,
    ): ByteArray {
        val header = ByteArray(HEADER_LENGTH_BYTES)
        MAGIC.copyInto(header, destinationOffset = 0)
        header[VERSION_OFFSET] = version
        ByteBuffer.wrap(header, ITERATIONS_OFFSET, Int.SIZE_BYTES)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(iterations)
        salt.copyInto(header, destinationOffset = SALT_OFFSET)
        iv.copyInto(header, destinationOffset = IV_OFFSET)
        return header
    }

    private fun deriveAesKeyBytes(
        passphrase: CharArray,
        salt: ByteArray,
        iterations: Int,
    ): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_LENGTH_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            val secret = factory.generateSecret(spec)
            secret.encoded
        } finally {
            spec.clearPassword()
        }
    }

    companion object {
        private const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
        private const val KEY_ALGORITHM = "AES"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

        internal val MAGIC = byteArrayOf(0x46, 0x4D, 0x42, 0x4B) // "FMBK"
        internal const val FORMAT_VERSION: Byte = 1

        internal const val DEFAULT_KDF_ITERATIONS = 600_000
        internal const val MIN_KDF_ITERATIONS = 210_000
        internal const val MAX_KDF_ITERATIONS = 5_000_000

        internal const val VERSION_OFFSET = 4
        internal const val ITERATIONS_OFFSET = 5
        internal const val SALT_OFFSET = 9
        internal const val SALT_LENGTH_BYTES = 16
        internal const val IV_OFFSET = SALT_OFFSET + SALT_LENGTH_BYTES // 25
        internal const val IV_LENGTH_BYTES = 12
        internal const val HEADER_LENGTH_BYTES = IV_OFFSET + IV_LENGTH_BYTES // 37

        private const val KEY_LENGTH_BITS = 256
        private const val TAG_LENGTH_BITS = 128
        internal const val TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8
        internal const val MIN_ENVELOPE_LENGTH_BYTES = HEADER_LENGTH_BYTES + TAG_LENGTH_BYTES
    }
}
