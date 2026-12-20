@file:Suppress("DEPRECATION")

package com.fastmask.data.local

import android.content.Context
import androidx.security.crypto.EncryptedFile
import androidx.security.crypto.EncryptedSharedPreferences
import java.io.File

/**
 * Read-only migration bridge for Release 1.
 *
 * Reads tokens written by pre-migration builds (`EncryptedSharedPreferences`)
 * and removes the legacy prefs file once the token is migrated or cleared.
 * Scheduled for removal in Release 2 along with `androidx.security:security-crypto`.
 */
internal interface LegacyTokenStore {
    fun hasLegacyStore(): Boolean
    fun readToken(): String?
    fun deleteLegacyStore()
}

internal class LegacyEncryptedPrefsTokenStore(
    private val context: Context,
) : LegacyTokenStore {

    private val prefsFile: File
        get() = File(File(context.dataDir, "shared_prefs"), "$PREFS_FILE_NAME.xml")

    private val prefsBackupFile: File
        get() = File(File(context.dataDir, "shared_prefs"), "$PREFS_FILE_NAME.xml.bak")

    override fun hasLegacyStore(): Boolean = prefsFile.exists()

    override fun readToken(): String? {
        if (!prefsFile.exists()) return null
        val prefs = EncryptedSharedPreferences.create(
            context,
            PREFS_FILE_NAME,
            appMasterKey(context),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
        return prefs.getString(KEY_API_TOKEN, null)
    }

    override fun deleteLegacyStore() {
        runCatching { context.deleteSharedPreferences(PREFS_FILE_NAME) }
        runCatching { prefsFile.delete() }
        runCatching { prefsBackupFile.delete() }
    }

    companion object {
        internal const val PREFS_FILE_NAME = "fastmask_secure_prefs"
        internal const val KEY_API_TOKEN = "api_token"
    }
}

/**
 * Read-only migration bridge for Release 1.
 *
 * Reads offline mask snapshots written by pre-migration builds (`EncryptedFile`).
 * Scheduled for removal in Release 2 along with `androidx.security:security-crypto`.
 */
internal interface LegacyCacheReader {
    fun readBytes(file: File): ByteArray
}

internal class LegacyEncryptedFileCacheReader(
    private val context: Context,
) : LegacyCacheReader {

    override fun readBytes(file: File): ByteArray {
        return EncryptedFile.Builder(
            context,
            file,
            appMasterKey(context),
            EncryptedFile.FileEncryptionScheme.AES256_GCM_HKDF_4KB,
        ).build().openFileInput().use { it.readBytes() }
    }
}
