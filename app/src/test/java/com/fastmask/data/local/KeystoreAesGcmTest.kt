package com.fastmask.data.local

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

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
    fun encryptRetriesOnceAfterResettingBrokenKey() {
        var resetCalled = false
        var activeKey: SecretKey? = null
        val cipher = AesGcmEnvelopeCipher(
            keyProvider = {
                activeKey ?: throw GeneralSecurityException("Keystore entry corrupted")
            },
            resetKey = {
                resetCalled = true
                activeKey = generateTestKey()
            },
        )
        val aad = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
        val plaintext = "recovered".toByteArray(Charsets.UTF_8)

        val envelope = cipher.encrypt(plaintext, aad)

        assertTrue(resetCalled)
        assertNotEquals(0, envelope.size)
        assertArrayEquals(plaintext, cipher.decrypt(envelope, aad))
    }
}
