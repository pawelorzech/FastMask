package com.fastmask.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.data.local.settingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persisted association between a stable hashed Fastmail account identifier
 * (`account:<sha256(accountId)>`) and the exact SHA-256 fingerprint of the API token
 * currently stored in [com.fastmask.data.local.TokenStorage].
 */
data class AccountOwnerBinding(
    val owner: String,
    val tokenFingerprint: String,
)

/** The keys and stored values predate this class and must not change, or upgrades lose the demo state. */
@Singleton
class SessionStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.settingsDataStore)

    suspend fun isDemo(): Boolean = dataStore.data.first()[APP_MODE] == DEMO

    suspend fun accountBinding(): AccountOwnerBinding? {
        val prefs = dataStore.data.first()
        val owner = prefs[ACCOUNT_OWNER]?.takeIf { it.isNotBlank() } ?: return null
        val tokenFingerprint = prefs[ACCOUNT_TOKEN_FINGERPRINT]?.takeIf { it.isNotBlank() } ?: return null
        return AccountOwnerBinding(owner = owner, tokenFingerprint = tokenFingerprint)
    }

    suspend fun setAccountBinding(binding: AccountOwnerBinding?) {
        dataStore.edit { prefs ->
            if (binding == null || binding.owner.isBlank() || binding.tokenFingerprint.isBlank()) {
                prefs.remove(ACCOUNT_OWNER)
                prefs.remove(ACCOUNT_TOKEN_FINGERPRINT)
            } else {
                prefs[ACCOUNT_OWNER] = binding.owner
                prefs[ACCOUNT_TOKEN_FINGERPRINT] = binding.tokenFingerprint
            }
        }
    }

    val tutorialCompleted: Flow<Boolean> =
        dataStore.data.map { it[TUTORIAL_COMPLETED] ?: false }

    suspend fun startDemo() = setMode(DEMO)

    suspend fun endDemo() = setMode(REAL)

    private suspend fun setMode(mode: String) {
        dataStore.edit {
            it[APP_MODE] = mode
            it[TUTORIAL_COMPLETED] = false
            it.remove(ACCOUNT_OWNER)
            it.remove(ACCOUNT_TOKEN_FINGERPRINT)
        }
    }

    suspend fun completeTutorial() {
        dataStore.edit { it[TUTORIAL_COMPLETED] = true }
    }

    private companion object {
        val APP_MODE = stringPreferencesKey("app_mode")
        val TUTORIAL_COMPLETED = booleanPreferencesKey("tutorial_completed")
        val ACCOUNT_OWNER = stringPreferencesKey("account_owner")
        val ACCOUNT_TOKEN_FINGERPRINT = stringPreferencesKey("account_token_fingerprint")
        const val DEMO = "DEMO"
        const val REAL = "REAL"
    }
}
