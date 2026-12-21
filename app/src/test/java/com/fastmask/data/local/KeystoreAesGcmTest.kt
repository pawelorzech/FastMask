package com.fastmask.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class KeystoreAesGcmTest {

    private fun generateTestKey(): SecretKey =
        KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptAndDecryptRoundTripWithVersionedEnvelope() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val plaintext = "fmu1-secret-token-value".toByteArray(Charsets.UTF_8)
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)

        val envelope = cipher.encrypt(plaintext, aad)

        assertTrue(cipher.hasEnvelopeHeader(envelope))
        assertEquals(AesGcmEnvelopeCipher.FORMAT_VERSION, envelope[4])
        assertEquals(AesGcmEnvelopeCipher.IV_LENGTH_BYTES, envelope[5].toInt() and 0xFF)
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
    }

    @Test
    fun encryptGeneratesFreshRandomIvOnEveryCall() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val plaintext = "identical-plaintext".toByteArray(Charsets.UTF_8)
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)

        val first = cipher.encrypt(plaintext, aad)
        val second = cipher.encrypt(plaintext, aad)

        val firstIv = first.copyOfRange(6, 18)
        val secondIv = second.copyOfRange(6, 18)
        assertFalse("Each encryption must use a fresh IV", firstIv.contentEquals(secondIv))
        assertFalse("Ciphertexts must differ for distinct IVs", first.contentEquals(second))
        assertArrayEquals(plaintext, cipher.decrypt(first, aad))
        assertArrayEquals(plaintext, cipher.decrypt(second, aad))
    }

    @Test(expected = GeneralSecurityException::class)
    fun decryptRejectsMismatchedPurposeAad() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val envelope = cipher.encrypt(
            "secret".toByteArray(Charsets.UTF_8),
            "com.fastmask.token.v1".toByteArray(Charsets.UTF_8),
        )

        cipher.decrypt(envelope, "com.fastmask.masked_email_cache.v1".toByteArray(Charsets.UTF_8))
    }

    @Test(expected = GeneralSecurityException::class)
    fun decryptRejectsTamperedCiphertext() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val envelope = cipher.encrypt("secret".toByteArray(Charsets.UTF_8), aad)

        envelope[envelope.lastIndex] = (envelope[envelope.lastIndex].toInt() xor 0x01).toByte()

        cipher.decrypt(envelope, aad)
    }

    @Test(expected = GeneralSecurityException::class)
    fun decryptRejectsTamperedIv() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val envelope = cipher.encrypt("secret".toByteArray(Charsets.UTF_8), aad)

        envelope[6] = (envelope[6].toInt() xor 0xFF).toByte()

        cipher.decrypt(envelope, aad)
    }

    @Test(expected = GeneralSecurityException::class)
    fun decryptRejectsUnknownVersion() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val envelope = cipher.encrypt("secret".toByteArray(Charsets.UTF_8), aad)

        envelope[4] = 99

        cipher.decrypt(envelope, aad)
    }

    @Test(expected = GeneralSecurityException::class)
    fun decryptRejectsTruncatedEnvelope() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })
        val truncated = byteArrayOf(0x46, 0x4D, 0x4B, 0x53, 1, 12, 0, 1, 2)

        cipher.decrypt(truncated, "com.fastmask.token.v1".toByteArray(Charsets.UTF_8))
    }

    @Test
    fun hasEnvelopeHeaderReturnsFalseForLegacyOrGarbageBytes() {
        val cipher = AesGcmEnvelopeCipher(keyProvider = ::generateTestKey)

        assertFalse(cipher.hasEnvelopeHeader(ByteArray(0)))
        assertFalse(cipher.hasEnvelopeHeader(ByteArray(64) { 0x7A }))
    }

    @Test
    fun encryptRetriesOnceWithoutDeletingKeyOnTransientFailure() {
        val key = generateTestKey()
        var attempts = 0
        var resetCalled = false
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = {
                attempts++
                if (attempts == 1) throw ProviderException("Transient Keystore binder error")
                key
            },
            resetKey = { resetCalled = true },
        )
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val plaintext = "recovered-without-reset".toByteArray(Charsets.UTF_8)

        val envelope = cipher.encrypt(plaintext, aad)

        assertEquals(2, attempts)
        assertFalse("Transient failure must not delete the Keystore key", resetCalled)
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
    }

    @Test
    fun encryptDoesNotDeleteKeyOnPersistentTransientKeystoreException() {
        var attempts = 0
        var resetCalled = false
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = {
                attempts++
                throw KeyStoreException("Keystore unavailable")
            },
            resetKey = { resetCalled = true },
        )

        assertThrows(KeyStoreException::class.java) {
            cipher.encrypt(
                "secret".toByteArray(Charsets.UTF_8),
                "com.fastmask.token.v1".toByteArray(Charsets.UTF_8),
            )
        }

        assertEquals(2, attempts)
        assertFalse("Persistent KeyStoreException must not delete the Keystore key", resetCalled)
    }

    @Test
    fun encryptResetsKeyOnlyAfterFreshKeyStillFailsCipherInitWithInvalidKeyException() {
        val brokenKey: SecretKey = SecretKeySpec(ByteArray(5) { 0x01 }, "AES")
        val freshGoodKey = generateTestKey()
        var activeKey: SecretKey = brokenKey
        var providerCalls = 0
        var resetCalls = 0
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = {
                providerCalls++
                activeKey
            },
            resetKey = {
                resetCalls++
                activeKey = freshGoodKey
            },
        )
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val plaintext = "recovered-after-permanent-invalidation".toByteArray(Charsets.UTF_8)

        val envelope = cipher.encrypt(plaintext, aad)

        assertEquals("Should try once, retry once without delete, then encrypt after reset", 3, providerCalls)
        assertEquals(1, resetCalls)
        assertNotEquals(0, envelope.size)
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
    }

    @Test
    fun encryptPropagatesInvalidKeyExceptionWithoutResetWhenNoResetCallback() {
        val brokenKey: SecretKey = SecretKeySpec(ByteArray(5) { 0x01 }, "AES")
        val cipher = AesGcmEnvelopeCipher(keyProvider = { brokenKey })

        assertThrows(InvalidKeyException::class.java) {
            cipher.encrypt(
                "secret".toByteArray(Charsets.UTF_8),
                "com.fastmask.token.v1".toByteArray(Charsets.UTF_8),
            )
        }
    }

    @Test
    fun decryptThrowsCorruptEnvelopeExceptionForMalformedHeader() {
        val key = generateTestKey()
        val cipher = AesGcmEnvelopeCipher(keyProvider = { key })

        assertThrows(CorruptEnvelopeException::class.java) {
            cipher.decrypt(ByteArray(32) { 0x42 }, "com.fastmask.token.v1".toByteArray(Charsets.UTF_8))
        }
    }

    @Test
    fun decryptThrowsAeadBadTagExceptionForWrongKey() {
        val encryptCipher = AesGcmEnvelopeCipher(keyProvider = { generateTestKey() })
        val decryptCipher = AesGcmEnvelopeCipher(keyProvider = { generateTestKey() })
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val envelope = encryptCipher.encrypt("secret".toByteArray(Charsets.UTF_8), aad)

        assertThrows(AEADBadTagException::class.java) {
            decryptCipher.decrypt(envelope, aad)
        }
    }

    @Test
    fun keystoreKeyManagerCreatesKeyOnlyWhenAliasIsAbsent() {
        val createdKey = generateTestKey()
        var createCount = 0
        var aliasPresent = false
        var storedKey: Key? = null
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = aliasPresent
                    override fun getKey(alias: String): Key? = storedKey
                    override fun deleteEntry(alias: String) {
                        aliasPresent = false
                        storedKey = null
                    }
                }
            },
            generateKey = {
                createCount++
                aliasPresent = true
                storedKey = createdKey
                createdKey
            },
        )

        assertSame(createdKey, manager.getOrCreateKey())
        assertSame(createdKey, manager.getOrCreateKey())
        assertEquals(1, createCount)
    }

    @Test
    fun keystoreKeyManagerPropagatesContainsAliasExceptionWithoutOverwritingKey() {
        var createCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean {
                        throw ProviderException("Transient OEM Keystore failure")
                    }
                    override fun getKey(alias: String): Key? = null
                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = {
                createCount++
                generateTestKey()
            },
        )

        assertThrows(ProviderException::class.java) {
            manager.getOrCreateKey()
        }
        assertEquals("Key must not be regenerated when containsAlias throws", 0, createCount)
    }

    @Test
    fun keystoreKeyManagerPropagatesGetKeyExceptionWithoutOverwritingKey() {
        var createCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = true
                    override fun getKey(alias: String): Key? {
                        throw UnrecoverableKeyException("Direct boot / transient Keystore error")
                    }
                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = {
                createCount++
                generateTestKey()
            },
        )

        assertThrows(UnrecoverableKeyException::class.java) {
            manager.getOrCreateKey()
        }
        assertEquals("Key must not be regenerated when getKey throws", 0, createCount)
    }

    @Test
    fun keystoreKeyManagerGetExistingKeyThrowsKeyMissingOnlyWhenAliasAbsent() {
        var createCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = false
                    override fun getKey(alias: String): Key? = null
                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = {
                createCount++
                generateTestKey()
            },
        )

        assertThrows(KeyMissingException::class.java) {
            manager.getExistingKey()
        }
        assertEquals(0, createCount)
    }

    @Test
    fun keystoreKeyManagerCachesSecretKeyAcrossGetOrCreateAndGetExisting() {
        val existingKey = generateTestKey()
        var openKeyStoreCount = 0
        var containsAliasCount = 0
        var getKeyCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                openKeyStoreCount++
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean {
                        containsAliasCount++
                        return true
                    }

                    override fun getKey(alias: String): Key? {
                        getKeyCount++
                        return existingKey
                    }

                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = { error("Should not generate when alias exists") },
        )

        repeat(5) {
            assertSame(existingKey, manager.getExistingKey())
            assertSame(existingKey, manager.getOrCreateKey())
        }

        assertEquals("openKeyStore must be called once", 1, openKeyStoreCount)
        assertEquals("containsAlias must be called once", 1, containsAliasCount)
        assertEquals("getKey must be called once", 1, getKeyCount)
    }

    @Test
    fun keystoreKeyManagerDeleteKeyClearsCachedHandle() {
        var aliasPresent = false
        var storedKey: SecretKey? = null
        var openKeyStoreCount = 0
        var generateCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                openKeyStoreCount++
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = aliasPresent
                    override fun getKey(alias: String): Key? = storedKey
                    override fun deleteEntry(alias: String) {
                        aliasPresent = false
                        storedKey = null
                    }
                }
            },
            generateKey = {
                generateCount++
                generateTestKey().also {
                    aliasPresent = true
                    storedKey = it
                }
            },
        )

        val firstKey = manager.getOrCreateKey()
        assertSame(firstKey, manager.getExistingKey())
        assertEquals(1, openKeyStoreCount)

        manager.deleteKey()
        assertEquals(2, openKeyStoreCount)

        assertThrows(KeyMissingException::class.java) {
            manager.getExistingKey()
        }
        assertEquals(3, openKeyStoreCount)

        val regeneratedKey = manager.getOrCreateKey()
        assertEquals(2, generateCount)
        assertNotEquals(firstKey, regeneratedKey)
        assertSame(regeneratedKey, manager.getExistingKey())
    }

    @Test
    fun keystoreKeyManagerInvalidateCachedKeyForcesKeyStoreReload() {
        val firstKey = generateTestKey()
        val refreshedKey = generateTestKey()
        var activeKey: SecretKey = firstKey
        var openKeyStoreCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                openKeyStoreCount++
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = true
                    override fun getKey(alias: String): Key? = activeKey
                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = { error("Should not generate") },
        )

        assertSame(firstKey, manager.getExistingKey())
        assertEquals(1, openKeyStoreCount)

        activeKey = refreshedKey
        // Still cached until invalidated.
        assertSame(firstKey, manager.getExistingKey())
        assertEquals(1, openKeyStoreCount)

        manager.invalidateCachedKey()
        assertSame(refreshedKey, manager.getExistingKey())
        assertEquals(2, openKeyStoreCount)
    }

    @Test
    fun decryptInvalidatesCachedKeyOnInvalidKeyException() {
        val validKey = generateTestKey()
        val staleInvalidKey: SecretKey = SecretKeySpec(ByteArray(5) { 0x01 }, "AES")
        var storedKey: SecretKey = staleInvalidKey
        var openKeyStoreCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                openKeyStoreCount++
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = true
                    override fun getKey(alias: String): Key? = storedKey
                    override fun deleteEntry(alias: String) = Unit
                }
            },
            generateKey = { error("Should not generate") },
        )
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = manager::getOrCreateKey,
            decryptKeyProvider = manager::getExistingKey,
            resetKey = manager::deleteKey,
            invalidateKey = manager::invalidateCachedKey,
        )
        val aad = "com.fastmask.masked_email_cache.v1".toByteArray(Charsets.UTF_8)
        val plaintext = "snapshot-payload".toByteArray(Charsets.UTF_8)
        val envelope = AesGcmEnvelopeCipher(keyProvider = { validKey }).encrypt(plaintext, aad)

        // Prime cache with the stale invalid key handle, then replace backing key with validKey.
        assertSame(staleInvalidKey, manager.getExistingKey())
        storedKey = validKey

        // Decrypt fails with InvalidKeyException and invalidates the cached key handle.
        assertThrows(InvalidKeyException::class.java) {
            cipher.decrypt(envelope, aad)
        }
        assertEquals(1, openKeyStoreCount)

        // Next decrypt reloads the valid key from KeyStore and succeeds.
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
        assertEquals(2, openKeyStoreCount)
    }

    @Test
    fun encryptInvalidatesCachedKeyAndRecoversOnRetryWithoutDeletingKey() {
        val staleInvalidKey: SecretKey = SecretKeySpec(ByteArray(5) { 0x01 }, "AES")
        val validKey = generateTestKey()
        var storedKey: SecretKey = staleInvalidKey
        var openKeyStoreCount = 0
        var deleteCount = 0
        val manager = KeystoreKeyManager(
            alias = "test-alias",
            openKeyStore = {
                openKeyStoreCount++
                object : KeyStoreBackend {
                    override fun containsAlias(alias: String): Boolean = true
                    override fun getKey(alias: String): Key? = storedKey
                    override fun deleteEntry(alias: String) {
                        deleteCount++
                    }
                }
            },
            generateKey = { error("Should not generate") },
        )
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = manager::getOrCreateKey,
            decryptKeyProvider = manager::getExistingKey,
            resetKey = manager::deleteKey,
            invalidateKey = manager::invalidateCachedKey,
        )

        // Prime cache with stale invalid key, then update backing store to validKey.
        assertSame(staleInvalidKey, manager.getOrCreateKey())
        storedKey = validKey

        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val plaintext = "recovered-on-retry".toByteArray(Charsets.UTF_8)
        val envelope = cipher.encrypt(plaintext, aad)

        assertEquals("Should reload key on retry without deleting alias", 0, deleteCount)
        assertEquals(2, openKeyStoreCount)
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
        // Decrypt reused the reloaded cached key without another openKeyStore call.
        assertEquals(2, openKeyStoreCount)
    }
}
