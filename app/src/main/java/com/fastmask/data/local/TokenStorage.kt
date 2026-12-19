package com.fastmask.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenStorage internal constructor(
    private val filesDir: File,
    private val crypto: AesGcmCrypto,
    private val legacyStore: LegacyTokenStore,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        filesDir = context.filesDir,
        crypto = KeystoreAesGcm,
        legacyStore = LegacyEncryptedPrefsTokenStore(context),
    )

    private val lock = Any()
    private val tokenFile: File get() = File(filesDir, FILE_NAME)
    private val tempFile: File get() = File(filesDir, TEMP_FILE_NAME)

    fun saveToken(token: String) {
        synchronized(lock) {
            val encrypted = crypto.encrypt(token.toByteArray(Charsets.UTF_8), AAD)
            check(writeFileAtomically(tokenFile, tempFile, encrypted)) {
                "Failed to persist encrypted API token"
            }
            // Remove any leftover legacy prefs once the new store is committed.
            if (legacyStore.hasLegacyStore()) {
                runCatching { legacyStore.deleteLegacyStore() }
            }
        }
    }

    fun getToken(): String? = synchronized(lock) {
        val target = tokenFile
        if (target.exists()) {
            val token = runCatching {
                val plaintext = crypto.decrypt(target.readBytes(), AAD)
                String(plaintext, Charsets.UTF_8)
            }.getOrNull()
            if (token != null) {
                if (legacyStore.hasLegacyStore()) {
                    runCatching { legacyStore.deleteLegacyStore() }
                }
                return@synchronized token
            }
            // Corrupt file or unreadable Keystore entry (e.g. OS restore without
            // the key). Clear the corrupt store so the app routes to sign-in
            // cleanly instead of crash-looping.
            runCatching {
                target.delete()
                tempFile.delete()
                legacyStore.deleteLegacyStore()
            }
            return@synchronized null
        }

        if (!legacyStore.hasLegacyStore()) return@synchronized null

        val legacyToken = try {
            legacyStore.readToken()
        } catch (_: Exception) {
            runCatching { legacyStore.deleteLegacyStore() }
            return@synchronized null
        }

        if (legacyToken == null) {
            runCatching { legacyStore.deleteLegacyStore() }
            return@synchronized null
        }

        // Lazy Release 1 migration: write to the new versioned AES-GCM file,
        // verify it reads back intact, and delete the legacy prefs only after
        // verification succeeds.
        val migrated = runCatching {
            val plaintext = legacyToken.toByteArray(Charsets.UTF_8)
            val encrypted = crypto.encrypt(plaintext, AAD)
            if (!writeFileAtomically(target, tempFile, encrypted)) return@runCatching false
            val verified = crypto.decrypt(target.readBytes(), AAD)
            verified.contentEquals(plaintext)
        }.getOrDefault(false)

        if (migrated) {
            runCatching { legacyStore.deleteLegacyStore() }
        } else {
            runCatching {
                tempFile.delete()
                target.delete()
            }
        }

        legacyToken
    }

    fun clearToken() {
        synchronized(lock) {
            runCatching {
                tokenFile.delete()
                tempFile.delete()
            }
            runCatching { legacyStore.deleteLegacyStore() }
        }
    }

    fun hasToken(): Boolean {
        return getToken() != null
    }

    companion object {
        internal const val FILE_NAME = "api_token.v1.enc"
        internal const val TEMP_FILE_NAME = "api_token.v1.enc.tmp"
        private val AAD = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
    }
}
