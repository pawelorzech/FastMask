@file:Suppress("DEPRECATION")

package com.fastmask

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.data.local.KeystoreAesGcm
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.appMasterKey
import com.fastmask.domain.model.EmailState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * Instrumented upgrade/migration tests verifying that real pre-migration
 * `EncryptedSharedPreferences` tokens and `EncryptedFile` mask snapshots
 * migrate cleanly to Android Keystore AES-256-GCM, persist across fresh
 * instance restarts, remove legacy files, and recover from corruption.
 */
@RunWith(AndroidJUnit4::class)
class EncryptedStorageMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val cacheScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val legacyPrefsFile = File(File(context.dataDir, "shared_prefs"), "fastmask_secure_prefs.xml")
    private val newTokenFile = File(context.filesDir, "api_token.v1.enc")
    private val cacheFile = File(context.filesDir, "masked_emails_cache.bin")
    private val legacyStagingDir = File(context.filesDir, "cache_staging")

    private val takenAt = Instant.parse("2026-08-26T10:00:00Z")
    private val owner = "owner-upgrade-a"
    private val otherOwner = "owner-upgrade-b"

    private fun newCache(): MaskedEmailCache = MaskedEmailCache(context, cacheScope, Dispatchers.IO)

    @Before
    fun clean() {
        TokenStorage(context).clearToken()
        newCache().clear()
        legacyPrefsFile.delete()
        newTokenFile.delete()
        cacheFile.delete()
        legacyStagingDir.deleteRecursively()
    }

    private fun seedLegacyToken(token: String) {
        val prefs = EncryptedSharedPreferences.create(
            context,
            "fastmask_secure_prefs",
            appMasterKey(context),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        assertTrue(prefs.edit().putString("api_token", token).commit())
        assertTrue("Legacy prefs file should exist before migration", legacyPrefsFile.exists())
    }

    private fun seedLegacyCache(json: String) {
        EncryptedFile.Builder(
            context,
            cacheFile,
            appMasterKey(context),
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build().openFileOutput().use { it.write(json.toByteArray(Charsets.UTF_8)) }
        assertTrue("Legacy cache file should exist before migration", cacheFile.exists())
    }

    @Test
    fun legacyTokenMigratesToKeystoreAesGcmAndSurvivesRestart() {
        val secretToken = "fmu1-upgrade-secret-token"
        seedLegacyToken(secretToken)

        val storage = TokenStorage(context)
        assertTrue(storage.hasToken())
        assertEquals(secretToken, storage.getToken())

        assertFalse("Legacy prefs should be deleted after migration", legacyPrefsFile.exists())
        assertTrue("New encrypted token file should exist", newTokenFile.exists())
        val raw = newTokenFile.readBytes()
        assertTrue("New token file should use versioned envelope", KeystoreAesGcm.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf(secretToken))

        // Fresh instance simulates app restart after migration.
        val restarted = TokenStorage(context)
        assertEquals(secretToken, restarted.getToken())
    }

    @Test
    fun corruptTokenStoreRecoversCleanlyAndAllowsNewSignIn() {
        val storage = TokenStorage(context)
        storage.saveToken("fmu1-before-corruption")
        newTokenFile.writeBytes(ByteArray(64) { 0x3C })

        val restarted = TokenStorage(context)
        assertNull(restarted.getToken())
        assertFalse("Corrupt token file should be cleared", newTokenFile.exists())

        restarted.saveToken("fmu1-after-recovery")
        assertEquals("fmu1-after-recovery", TokenStorage(context).getToken())
    }

    @Test
    fun clearTokenRemovesBothNewAndLegacyFiles() {
        seedLegacyToken("fmu1-legacy")
        val storage = TokenStorage(context)
        storage.saveToken("fmu1-current")
        assertTrue(newTokenFile.exists())

        storage.clearToken()

        assertFalse(newTokenFile.exists())
        assertFalse(legacyPrefsFile.exists())
        assertNull(TokenStorage(context).getToken())
    }

    @Test
    fun legacyCacheMigratesToKeystoreAesGcmRemovesStagingAndSurvivesRestart() {
        val legacyJson =
            """{"cachedAtEpochMs":${takenAt.toEpochMilli()},"owner":"$owner","masks":[{"id":"m1","email":"m1@fastmail.com","state":"ENABLED","description":"upgraded mask"}]}"""
        seedLegacyCache(legacyJson)
        legacyStagingDir.mkdirs()
        File(legacyStagingDir, "masked_emails_cache.bin").writeBytes(ByteArray(16) { 0x5A })

        val cache = newCache()
        val restored = cache.read(owner)

        assertEquals(takenAt, restored?.cachedAt)
        assertEquals(listOf("m1"), restored?.masks?.map { it.id })
        assertEquals(listOf("m1@fastmail.com"), restored?.masks?.map { it.email })
        assertEquals(listOf(EmailState.ENABLED), restored?.masks?.map { it.state })
        assertFalse("Legacy cache_staging should be removed", legacyStagingDir.exists())

        val raw = cacheFile.readBytes()
        assertTrue("Migrated cache should use versioned envelope", KeystoreAesGcm.hasEnvelopeHeader(raw))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("m1@fastmail.com"))
        assertEquals(-1, raw.toString(Charsets.ISO_8859_1).indexOf("upgraded mask"))

        // Fresh instance simulates app restart after migration.
        val restarted = newCache()
        val afterRestart = restarted.read(owner)
        assertEquals(takenAt, afterRestart?.cachedAt)
        assertEquals(restored?.masks, afterRestart?.masks)
    }

    @Test
    fun legacyCacheWithMismatchedOwnerIsTreatedAsAbsentAndDeleted() {
        val legacyJson =
            """{"cachedAtEpochMs":${takenAt.toEpochMilli()},"owner":"$owner","masks":[{"id":"secret","email":"secret@fastmail.com","state":"ENABLED"}]}"""
        seedLegacyCache(legacyJson)

        val cache = newCache()

        assertNull(cache.read(otherOwner))
        assertFalse("Mismatched legacy cache file should be deleted", cacheFile.exists())
    }
}
