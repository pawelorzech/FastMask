package com.fastmask.data.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Authenticated encryption contract for local encrypted files.
 *
 * Each store binds a fixed logical purpose label as GCM associated data (AAD)
 * instead of the file name, so writing to a sibling temp file and atomically
 * renaming into place never invalidates the authentication tag.
 */
internal interface AesGcmCrypto {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray
    fun hasEnvelopeHeader(bytes: ByteArray): Boolean
}

/**
 * Thrown when an encrypted file's envelope header, version, IV length, or
 * minimum payload length is permanently malformed.
 */
internal class CorruptEnvelopeException(message: String) : GeneralSecurityException(message)

/**
 * Thrown when `KeyStore.containsAlias` succeeds and reports that the key alias
 * does not exist (e.g., after an OS backup restore copied files without the
 * Keystore key).
 */
internal class KeyMissingException(message: String) : GeneralSecurityException(message)

/**
 * Versioned AES-256-GCM binary envelope:
 *
 *   [0..3]  Magic bytes: "FMKS" (0x46, 0x4D, 0x4B, 0x53)
 *   [4]     Format version: 1
 *   [5]     IV length in bytes: 12
 *   [6..17] 12-byte random IV generated fresh by the cipher on every encrypt call
 *   [18..]  Ciphertext + 16-byte GCM authentication tag
 */
internal class AesGcmEnvelopeCipher(
    private val keyProvider: () -> SecretKey,
    private val decryptKeyProvider: () -> SecretKey = keyProvider,
    private val resetKey: (() -> Unit)? = null,
    private val invalidateKey: (() -> Unit)? = null,
) : AesGcmCrypto {

    private class KeyInitFailureException(cause: InvalidKeyException) :
        GeneralSecurityException(cause.message, cause)

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray {
        return try {
            encryptAttempt(plaintext, associatedData)
        } catch (firstError: Exception) {
            if (firstError !is GeneralSecurityException && firstError !is ProviderException) {
                throw firstError
            }
            // Retry once without deleting the key so a transient Keystore error
            // never destroys the key protecting existing tokens or offline cache.
            try {
                encryptAttempt(plaintext, associatedData)
            } catch (retryError: Exception) {
                val reset = resetKey
                if (reset != null && isPermanentKeyFailure(retryError)) {
                    reset()
                    try {
                        encryptAttempt(plaintext, associatedData)
                    } catch (afterResetError: KeyInitFailureException) {
                        throw afterResetError.cause as InvalidKeyException
                    }
                } else {
                    throw unwrapKeyInitFailure(retryError)
                }
            }
        }
    }

    private fun isPermanentKeyFailure(error: Throwable): Boolean =
        error is KeyPermanentlyInvalidatedException || error is KeyInitFailureException

    private fun unwrapKeyInitFailure(error: Exception): Exception =
        if (error is KeyInitFailureException) error.cause as InvalidKeyException else error

    private fun encryptAttempt(
        plaintext: ByteArray,
        associatedData: ByteArray,
    ): ByteArray {
        val key = keyProvider()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // Do not pass a caller-supplied IV: AndroidKeyStore with
        // setRandomizedEncryptionRequired(true) generates a fresh 12-byte random IV
        // per init() call and rejects caller-provided IVs.
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (e: InvalidKeyException) {
            invalidateKey?.invoke()
            throw KeyInitFailureException(e)
        }
        val iv = cipher.iv
        if (iv == null || iv.size != IV_LENGTH_BYTES) {
            throw GeneralSecurityException("Unexpected GCM IV length: ${iv?.size}")
        }
        cipher.updateAAD(associatedData)
        val ciphertext = cipher.doFinal(plaintext)

        val envelope = ByteArray(HEADER_LENGTH_BYTES + IV_LENGTH_BYTES + ciphertext.size)
        MAGIC.copyInto(envelope, destinationOffset = 0)
        envelope[VERSION_OFFSET] = FORMAT_VERSION
        envelope[IV_LENGTH_OFFSET] = IV_LENGTH_BYTES.toByte()
        iv.copyInto(envelope, destinationOffset = HEADER_LENGTH_BYTES)
        ciphertext.copyInto(envelope, destinationOffset = HEADER_LENGTH_BYTES + IV_LENGTH_BYTES)
        return envelope
    }

    override fun decrypt(envelope: ByteArray, associatedData: ByteArray): ByteArray {
        if (!hasEnvelopeHeader(envelope)) {
            throw CorruptEnvelopeException("Invalid encrypted envelope header")
        }
        if (envelope.size < MIN_ENVELOPE_LENGTH_BYTES) {
            throw CorruptEnvelopeException("Encrypted envelope truncated")
        }
        val version = envelope[VERSION_OFFSET]
        if (version != FORMAT_VERSION) {
            throw CorruptEnvelopeException("Unsupported encrypted envelope version: $version")
        }
        val ivLength = envelope[IV_LENGTH_OFFSET].toInt() and 0xFF
        if (ivLength != IV_LENGTH_BYTES) {
            throw CorruptEnvelopeException("Unexpected IV length in envelope: $ivLength")
        }
        val iv = envelope.copyOfRange(HEADER_LENGTH_BYTES, HEADER_LENGTH_BYTES + ivLength)
        val ciphertextOffset = HEADER_LENGTH_BYTES + ivLength
        val ciphertextLength = envelope.size - ciphertextOffset
        if (ciphertextLength < TAG_LENGTH_BYTES) {
            throw CorruptEnvelopeException("Encrypted payload shorter than GCM tag")
        }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.DECRYPT_MODE, decryptKeyProvider(), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        } catch (e: InvalidKeyException) {
            invalidateKey?.invoke()
            throw e
        }
        cipher.updateAAD(associatedData)
        return cipher.doFinal(envelope, ciphertextOffset, ciphertextLength)
    }

    override fun hasEnvelopeHeader(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val MAGIC = byteArrayOf(0x46, 0x4D, 0x4B, 0x53) // "FMKS"
        private const val VERSION_OFFSET = 4
        private const val IV_LENGTH_OFFSET = 5
        private const val HEADER_LENGTH_BYTES = 6
        internal const val FORMAT_VERSION: Byte = 1
        internal const val IV_LENGTH_BYTES = 12
        private const val TAG_LENGTH_BITS = 128
        private const val TAG_LENGTH_BYTES = TAG_LENGTH_BITS / 8
        private const val MIN_ENVELOPE_LENGTH_BYTES =
            HEADER_LENGTH_BYTES + IV_LENGTH_BYTES + TAG_LENGTH_BYTES
    }
}

internal interface KeyStoreBackend {
    fun containsAlias(alias: String): Boolean
    fun getKey(alias: String): Key?
    fun deleteEntry(alias: String)
}

internal class KeystoreKeyManager(
    private val alias: String,
    private val openKeyStore: () -> KeyStoreBackend,
    private val generateKey: () -> SecretKey,
) {
    private val lock = Any()

    @Volatile
    private var cachedKey: SecretKey? = null

    /**
     * Returns the existing key if [alias] is present, or generates a new key
     * ONLY when `containsAlias` succeeds and returns `false`. Any Keystore or
     * provider exception propagates instead of silently overwriting a valid key.
     */
    fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(lock) {
            cachedKey?.let { return@synchronized it }
            val keyStore = openKeyStore()
            val resolved = if (keyStore.containsAlias(alias)) {
                val existing = keyStore.getKey(alias)
                existing as? SecretKey
                    ?: throw InvalidKeyException("AndroidKeyStore alias $alias did not return a SecretKey")
            } else {
                generateKey()
            }
            cachedKey = resolved
            resolved
        }
    }

    /**
     * Returns the existing key for decryption without generating a replacement.
     * Throws [KeyMissingException] only when `containsAlias` succeeds and
     * reports the alias absent; any Keystore/provider exception propagates.
     */
    fun getExistingKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(lock) {
            cachedKey?.let { return@synchronized it }
            val keyStore = openKeyStore()
            if (!keyStore.containsAlias(alias)) {
                throw KeyMissingException("AndroidKeyStore alias $alias is missing")
            }
            val existing = keyStore.getKey(alias)
            val resolved = existing as? SecretKey
                ?: throw InvalidKeyException("AndroidKeyStore alias $alias did not return a SecretKey")
            cachedKey = resolved
            resolved
        }
    }

    fun invalidateCachedKey() {
        synchronized(lock) {
            cachedKey = null
        }
    }

    fun deleteKey() = synchronized(lock) {
        cachedKey = null
        runCatching {
            val keyStore = openKeyStore()
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
        }
    }
}

/**
 * Manages the shared AES-256-GCM key in AndroidKeyStore (minSdk 26+).
 *
 * Uses an alias distinct from `androidx.security:security-crypto`'s master key
 * (`_androidx_security_master_key_`) so legacy files remain readable during
 * the Release 1 migration.
 */
internal object AndroidKeystoreKeyProvider {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "com.fastmask.storage.aes256gcm.v1"
    private const val KEY_SIZE_BITS = 256

    private val manager = KeystoreKeyManager(
        alias = KEY_ALIAS,
        openKeyStore = {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            object : KeyStoreBackend {
                override fun containsAlias(alias: String): Boolean = keyStore.containsAlias(alias)
                override fun getKey(alias: String): Key? = keyStore.getKey(alias, null)
                override fun deleteEntry(alias: String) = keyStore.deleteEntry(alias)
            }
        },
        generateKey = {
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_SIZE_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            generator.init(spec)
            generator.generateKey()
        },
    )

    fun getOrCreateKey(): SecretKey = manager.getOrCreateKey()

    fun getExistingKey(): SecretKey = manager.getExistingKey()

    fun invalidateCachedKey() = manager.invalidateCachedKey()

    fun deleteKey() = manager.deleteKey()
}

internal val KeystoreAesGcm: AesGcmCrypto = AesGcmEnvelopeCipher(
    keyProvider = AndroidKeystoreKeyProvider::getOrCreateKey,
    decryptKeyProvider = AndroidKeystoreKeyProvider::getExistingKey,
    resetKey = AndroidKeystoreKeyProvider::deleteKey,
    invalidateKey = AndroidKeystoreKeyProvider::invalidateCachedKey,
)

/**
 * Writes [bytes] to [temp], fsyncs the descriptor, and atomically replaces
 * [target]. Cleans up [temp] on failure so a partial write never replaces or
 * corrupts the live file.
 */
internal fun writeFileAtomically(target: File, temp: File, bytes: ByteArray): Boolean {
    return try {
        target.parentFile?.mkdirs()
        temp.parentFile?.mkdirs()
        temp.delete()
        FileOutputStream(temp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        Files.move(
            temp.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        true
    } catch (_: Exception) {
        temp.delete()
        false
    }
}
