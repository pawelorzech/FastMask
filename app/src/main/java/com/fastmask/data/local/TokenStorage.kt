package com.fastmask.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenStorage
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val sharedPreferences: SharedPreferences by lazy {
            try {
                createEncryptedPrefs()
            } catch (e: Exception) {
                // The Tink keyset or the KeyStore master key can become unreadable
                // (OS update, keystore corruption, restored data without the key).
                // Without recovery the app would crash-loop on every launch.
                // Deleting the pref file (and retrying once) recovers the app at the
                // cost of a forced re-login — the token is re-obtainable by the user.
                context.deleteSharedPreferences(PREFS_FILE_NAME)
                createEncryptedPrefs()
            }
        }

        private fun createEncryptedPrefs(): SharedPreferences =
            EncryptedSharedPreferences.create(
                context,
                PREFS_FILE_NAME,
                appMasterKey(context),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )

        fun saveToken(token: String) {
            sharedPreferences.edit().putString(KEY_API_TOKEN, token).apply()
        }

        fun getToken(): String? =
            try {
                sharedPreferences.getString(KEY_API_TOKEN, null)
            } catch (e: Exception) {
                // A single-value decryption failure (SecurityException) or a KeyStore
                // that stays unavailable after the retry above.
                null
            }

        fun clearToken() {
            sharedPreferences.edit().remove(KEY_API_TOKEN).apply()
        }

        fun hasToken(): Boolean = getToken() != null

        companion object {
            private const val PREFS_FILE_NAME = "fastmask_secure_prefs"
            private const val KEY_API_TOKEN = "api_token"
        }
    }
