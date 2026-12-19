package com.fastmask.data.local

import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.time.Instant
import javax.crypto.KeyGenerator

class MaskedEmailCacheUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val takenAt = Instant.parse("2026-07-24T09:00:00Z")
    private val ownerA = "owner-a"
    private val ownerB = "owner-b"

    private fun testCrypto(): AesGcmCrypto {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return AesGcmEnvelopeCipher(keyProvider = { key })
    }

    private fun mask(id: String, state: EmailState = EmailState.ENABLED) = MaskedEmail(
        id = id,
        email = "$id@fastmail.com",
        state = state,
        forDomain = "example.com",
        description = "note for $id",
        createdBy = "test",
        url = "https://example.com",
        emailPrefix = id,
        createdAt = Instant.parse("2026-07-01T08:00:00Z"),
        lastMessageAt = Instant.parse("2026-07-20T08:00:00Z"),
    )

    private val failingLegacyReader = object : LegacyCacheReader {
        override fun readBytes(file: File): ByteArray {
            throw GeneralSecurityException("Not a legacy encrypted file")
        }
    }

    @Test
    fun writeThenReadRoundTripsAndPersistsAcrossRestartWithoutStagingDir() = runBlocking {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val cache = MaskedEmailCache(dir, crypto, failingLegacyReader)
        val masks = listOf(mask("one"), mask("two", EmailState.DISABLED))

        cache.refresh(ownerA, takenAt) { Result.success(masks) }

        assertFalse(
            "cache_staging workaround must not be created",
            File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).exists(),
        )
        val file = File(dir, MaskedEmailCache.FILE_NAME)
        assertTrue(file.exists())
        val raw = file.readBytes()
        assertTrue(crypto.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("one@fastmail.com"))

        // Fresh instance simulates process restart.
        val restarted = MaskedEmailCache(dir, crypto, failingLegacyReader)
        val restored = restarted.read(ownerA)
        assertEquals(takenAt, restored?.cachedAt)
        assertEquals(masks, restored?.masks)
    }

    @Test
    fun lazyMigrationOfLegacySnapshotWithMatchingOwnerRewritesFileAndCleansStaging() {
        val dir = tempFolder.newFolder("files")
        val crypto = testCrypto()
        val masks = listOf(mask("legacy-one"))
        val legacyJson = MaskedEmailSnapshotCodec.encode(
            MaskedEmailSnapshotCodec.payload(masks, ownerA, takenAt),
        ).toByteArray(Charsets.UTF_8)

        val cacheFile = File(dir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_TINK_CIPHERTEXT".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).apply {
            mkdirs()
            resolve(MaskedEmailCache.FILE_NAME).writeBytes(byteArrayOf(1, 2, 3))
        }

        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson
        }

        val cache = MaskedEmailCache(dir, crypto, legacyReader)
        val migrated = cache.read(ownerA)

        assertEquals(takenAt, migrated?.cachedAt)
        assertEquals(masks, migrated?.masks)
        assertTrue(crypto.hasEnvelopeHeader(cacheFile.readBytes()))
        assertFalse("Legacy cache_staging dir should be removed after migration", stagingDir.exists())

        // Fresh instance with a failing legacy reader must read back the migrated new-format file.
        val restarted = MaskedEmailCache(dir, crypto, failingLegacyReader)
        assertEquals(masks, restarted.read(ownerA)?.masks)
    }

    @Test
    fun legacySnapshotWithoutOwnerIsTreatedAsAbsentAndDeleted() {
        val dir = tempFolder.newFolder("files")
        val legacyJson = """{"cachedAtEpochMs":${takenAt.toEpochMilli()},"masks":[{"id":"old","email":"old@fastmail.com","state":"ENABLED"}]}"""
        val cacheFile = File(dir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_NO_OWNER".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson.toByteArray(Charsets.UTF_8)
        }

        val cache = MaskedEmailCache(dir, testCrypto(), legacyReader)

        assertNull(cache.read(ownerA))
        assertFalse("Legacy ownerless file should be deleted", cacheFile.exists())
        assertFalse("Legacy cache_staging should be deleted", stagingDir.exists())
    }

    @Test
    fun legacySnapshotWithMismatchedOwnerIsTreatedAsAbsentAndDeleted() {
        val dir = tempFolder.newFolder("files")
        val legacyJson = MaskedEmailSnapshotCodec.encode(
            MaskedEmailSnapshotCodec.payload(listOf(mask("secret-a")), ownerA, takenAt),
        ).toByteArray(Charsets.UTF_8)
        val cacheFile = File(dir, MaskedEmailCache.FILE_NAME).apply {
            writeBytes("LEGACY_OWNER_A".toByteArray(Charsets.UTF_8))
        }
        val stagingDir = File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
        val legacyReader = object : LegacyCacheReader {
            override fun readBytes(file: File): ByteArray = legacyJson
        }

        val cache = MaskedEmailCache(dir, testCrypto(), legacyReader)

        assertNull(cache.read(ownerB))
        assertFalse("Legacy mismatched-owner file should be deleted", cacheFile.exists())
        assertFalse(stagingDir.exists())
    }

    @Test
    fun corruptCacheReadsAsNull() = runBlocking {
        val dir = tempFolder.newFolder("files")
        val cache = MaskedEmailCache(dir, testCrypto(), failingLegacyReader)
        cache.refresh(ownerA, takenAt) { Result.success(listOf(mask("one"))) }

        File(dir, MaskedEmailCache.FILE_NAME).writeBytes(ByteArray(64) { 0x7A })

        assertNull(cache.read(ownerA))
    }

    @Test
    fun strandedTempFileDoesNotAffectLiveSnapshot() = runBlocking {
        val dir = tempFolder.newFolder("files")
        val cache = MaskedEmailCache(dir, testCrypto(), failingLegacyReader)
        cache.refresh(ownerA, takenAt) { Result.success(listOf(mask("good"))) }

        File(dir, MaskedEmailCache.TEMP_FILE_NAME).writeBytes(ByteArray(32) { 0x5A })
        File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }
            .resolve(MaskedEmailCache.FILE_NAME).writeBytes(ByteArray(32) { 0x5A })

        assertEquals(listOf("good"), cache.read(ownerA)?.masks?.map { it.id })
    }

    @Test
    fun clearRemovesAllArtifactsAndSuppressesInFlightWrite() = runBlocking {
        val dir = tempFolder.newFolder("files")
        val cache = MaskedEmailCache(dir, testCrypto(), failingLegacyReader)
        cache.refresh(ownerA, takenAt) { Result.success(listOf(mask("initial"))) }
        val tempFile = File(dir, MaskedEmailCache.TEMP_FILE_NAME).apply { writeBytes(byteArrayOf(1)) }
        val stagingDir = File(dir, MaskedEmailCache.LEGACY_STAGING_DIR).apply { mkdirs() }

        val result = cache.refresh(ownerA, takenAt) {
            cache.clear()
            Result.success(listOf(mask("after-logout")))
        }

        assertEquals(listOf("after-logout"), result.getOrThrow().map { it.id })
        assertNull(cache.read(ownerA))
        assertFalse(File(dir, MaskedEmailCache.FILE_NAME).exists())
        assertFalse(tempFile.exists())
        assertFalse(stagingDir.exists())
    }

    @Test
    fun failedFetchLeavesSnapshotAlone() = runBlocking {
        val dir = tempFolder.newFolder("files")
        val cache = MaskedEmailCache(dir, testCrypto(), failingLegacyReader)
        cache.refresh(ownerA, takenAt) { Result.success(listOf(mask("good"))) }

        val result = cache.refresh(ownerA, takenAt) { Result.failure(IOException("offline")) }

        assertTrue(result.isFailure)
        assertEquals(listOf("good"), cache.read(ownerA)?.masks?.map { it.id })
    }
}
