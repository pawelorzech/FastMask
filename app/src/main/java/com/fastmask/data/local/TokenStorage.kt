package com.fastmask.data.local

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.crypto.AEADBadTagException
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

    private sealed interface CacheState {
        data object Unloaded : CacheState
        data object Absent : CacheState

        /** Not a data class: a generated toString() would contain the token. */
        class Present(val token: String) : CacheState
    }

    private val lock = Any()

    @Volatile
    private var cacheState: CacheState = CacheState.Unloaded

    private val tokenFile: File get() = File(filesDir, FILE_NAME)
    private val tempFile: File get() = File(filesDir, TEMP_FILE_NAME)

    fun saveToken(token: String) {
        synchronized(lock) {
            val encrypted = crypto.encrypt(token.toByteArray(Charsets.UTF_8), AAD)
            check(writeFileAtomically(tokenFile, tempFile, encrypted)) {
                "Failed to persist encrypted API token"
            }
            // The file is committed, so memory follows it before anything else can throw.
            cacheState = CacheState.Present(token)
            // Remove any leftover legacy prefs once the new store is committed.
            if (legacyStore.hasLegacyStore()) {
                runCatching { legacyStore.deleteLegacyStore() }
            }
        }
    }

    fun getToken(): String? {
        when (val cached = cacheState) {
            is CacheState.Present -> return cached.token
            CacheState.Absent -> return null
            CacheState.Unloaded -> Unit
        }
        return synchronized(lock) {
            when (val cached = cacheState) {
                is CacheState.Present -> return@synchronized cached.token
                CacheState.Absent -> return@synchronized null
                CacheState.Unloaded -> Unit
            }
            loadTokenLocked()
        }
    }

    private fun loadTokenLocked(): String? {
        val target = tokenFile
        if (target.exists()) {
            val result = runCatching {
                val plaintext = crypto.decrypt(target.readBytes(), AAD)
                String(plaintext, Charsets.UTF_8)
            }
            val token = result.getOrNull()
            if (token != null) {
                if (legacyStore.hasLegacyStore()) {
                    runCatching { legacyStore.deleteLegacyStore() }
                }
                cacheState = CacheState.Present(token)
                return token
            }
            val error = result.exceptionOrNull()
            if (error != null && isPermanentDecryptFailure(error)) {
                // Corrupt envelope, GCM tag mismatch, or missing/invalidated
                // Keystore entry (e.g. OS restore without the key). Clear the
                // unreadable store so the app routes to sign-in cleanly instead
                // of crash-looping.
                cacheState = CacheState.Absent
                runCatching {
                    target.delete()
                    tempFile.delete()
                    legacyStore.deleteLegacyStore()
                }
            }
            // Transient Keystore/provider/I/O failures leave cacheState Unloaded
            // and return null without deleting the token file so the next read can retry.
            return null
        }

        if (!legacyStore.hasLegacyStore()) {
            cacheState = CacheState.Absent
            return null
        }

        val legacyToken = try {
            legacyStore.readToken()
        } catch (_: Exception) {
            cacheState = CacheState.Absent
            runCatching { legacyStore.deleteLegacyStore() }
            return null
        }

        if (legacyToken == null) {
            cacheState = CacheState.Absent
            runCatching { legacyStore.deleteLegacyStore() }
            return null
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
            cacheState = CacheState.Present(legacyToken)
        } else {
            runCatching {
                tempFile.delete()
                target.delete()
            }
        }

        return legacyToken
    }

    fun clearToken() {
        synchronized(lock) {
            cacheState = CacheState.Absent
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

    private fun isPermanentDecryptFailure(error: Throwable): Boolean =
        error is CorruptEnvelopeException ||
            error is KeyMissingException ||
            error is AEADBadTagException ||
            error is KeyPermanentlyInvalidatedException

    companion object {
        internal const val FILE_NAME = "api_token.v1.enc"
        internal const val TEMP_FILE_NAME = "api_token.v1.enc.tmp"
        private val AAD = "com.fastmask.token.v1".toByteArray(Charsets.UTF_8)
    }
}
