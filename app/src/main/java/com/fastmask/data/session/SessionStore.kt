package com.fastmask.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.model.AccountOnboardingState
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

    val accountOnboarding: Flow<AccountOnboardingState> =
        dataStore.data.map { prefs ->
            AccountOnboardingState(
                quickAccessPromptShown = prefs[QUICK_ACCESS_PROMPT_SHOWN] ?: false,
                tipIndex = (prefs[WORKFLOW_TIP_INDEX] ?: 0).coerceAtLeast(0),
                tipsDismissed = prefs[WORKFLOW_TIPS_DISMISSED] ?: false,
            )
        }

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

    suspend fun markQuickAccessPromptShown() {
        dataStore.edit { it[QUICK_ACCESS_PROMPT_SHOWN] = true }
    }

    suspend fun setWorkflowTipIndex(index: Int) {
        dataStore.edit { it[WORKFLOW_TIP_INDEX] = index.coerceAtLeast(0) }
    }

    suspend fun dismissWorkflowTips() {
        dataStore.edit { it[WORKFLOW_TIPS_DISMISSED] = true }
    }

    suspend fun resetAccountOnboarding() {
        dataStore.edit {
            it[QUICK_ACCESS_PROMPT_SHOWN] = false
            it[WORKFLOW_TIP_INDEX] = 0
            it[WORKFLOW_TIPS_DISMISSED] = false
        }
    }

    private companion object {
        val APP_MODE = stringPreferencesKey("app_mode")
        val TUTORIAL_COMPLETED = booleanPreferencesKey("tutorial_completed")
        val QUICK_ACCESS_PROMPT_SHOWN = booleanPreferencesKey("quick_access_prompt_shown")
        val WORKFLOW_TIP_INDEX = intPreferencesKey("workflow_tip_index")
        val WORKFLOW_TIPS_DISMISSED = booleanPreferencesKey("workflow_tips_dismissed")
        val ACCOUNT_OWNER = stringPreferencesKey("account_owner")
        val ACCOUNT_TOKEN_FINGERPRINT = stringPreferencesKey("account_token_fingerprint")
        const val DEMO = "DEMO"
        const val REAL = "REAL"
    }
}
