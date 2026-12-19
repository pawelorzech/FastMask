package com.fastmask.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Minimal account-scoped JMAP session routing metadata persisted across cold
 * starts so `JmapApi` can skip `GET /jmap/session` on launch and Quick Settings
 * Tile invocations.
 *
 * Strictly bound to [ownerHash] (`token.sha256Hex()`) and cleared on sign-out,
 * sign-in, and demo mode entry.
 */
data class PersistedJmapSession(
    val ownerHash: String,
    val apiUrl: String,
    val accountId: String,
)

interface JmapSessionStore {
    fun read(): PersistedJmapSession?
    fun write(session: PersistedJmapSession)
    fun clear()
}

internal object NoOpJmapSessionStore : JmapSessionStore {
    override fun read(): PersistedJmapSession? = null
    override fun write(session: PersistedJmapSession) = Unit
    override fun clear() = Unit
}

@Singleton
class EncryptedJmapSessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
) : JmapSessionStore {

    private val lock = Any()

    private val sharedPreferences: SharedPreferences by lazy {
        try {
            createEncryptedPrefs()
        } catch (_: Exception) {
            // Corrupt keyset or Keystore reset: drop derived cache and recreate.
            context.deleteSharedPreferences(PREFS_FILE_NAME)
            createEncryptedPrefs()
        }
    }

    private fun createEncryptedPrefs(): SharedPreferences {
        return EncryptedSharedPreferences.create(
            context,
            PREFS_FILE_NAME,
            appMasterKey(context),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun read(): PersistedJmapSession? = synchronized(lock) {
        runCatching {
            val ownerHash = sharedPreferences.getString(KEY_OWNER_HASH, null) ?: return@runCatching null
            val apiUrl = sharedPreferences.getString(KEY_API_URL, null) ?: return@runCatching null
            val accountId = sharedPreferences.getString(KEY_ACCOUNT_ID, null) ?: return@runCatching null
            PersistedJmapSession(
                ownerHash = ownerHash,
                apiUrl = apiUrl,
                accountId = accountId,
            )
        }.getOrNull()
    }

    override fun write(session: PersistedJmapSession) {
        synchronized(lock) {
            runCatching {
                sharedPreferences.edit()
                    .putString(KEY_OWNER_HASH, session.ownerHash)
                    .putString(KEY_API_URL, session.apiUrl)
                    .putString(KEY_ACCOUNT_ID, session.accountId)
                    .apply()
            }
        }
    }

    override fun clear() {
        synchronized(lock) {
            runCatching {
                sharedPreferences.edit()
                    .remove(KEY_OWNER_HASH)
                    .remove(KEY_API_URL)
                    .remove(KEY_ACCOUNT_ID)
                    .apply()
            }
        }
    }

    private companion object {
        const val PREFS_FILE_NAME = "fastmask_jmap_session_prefs"
        const val KEY_OWNER_HASH = "owner_hash"
        const val KEY_API_URL = "api_url"
        const val KEY_ACCOUNT_ID = "account_id"
    }
}
