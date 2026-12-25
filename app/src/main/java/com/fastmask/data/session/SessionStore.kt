package com.fastmask.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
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
    /** Set only while a same-account token rotation is being committed. */
    val pendingTokenFingerprint: String? = null,
) {
    fun covers(fingerprint: String): Boolean =
        fingerprint == tokenFingerprint || fingerprint == pendingTokenFingerprint
}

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
        return AccountOwnerBinding(owner, tokenFingerprint, prefs[ACCOUNT_PENDING_FINGERPRINT])
    }

    suspend fun setAccountBinding(binding: AccountOwnerBinding?) {
        dataStore.edit { prefs ->
            if (binding == null || binding.owner.isBlank() || binding.tokenFingerprint.isBlank()) {
                prefs.removeBinding()
            } else {
                prefs.putBinding(binding)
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

    /** [endDemo] and the owner of the just-saved token in a single write. */
    suspend fun completeSignIn(binding: AccountOwnerBinding) = setMode(REAL, binding)

    private suspend fun setMode(mode: String, binding: AccountOwnerBinding? = null) {
        dataStore.edit {
            it[APP_MODE] = mode
            it[TUTORIAL_COMPLETED] = false
            if (binding == null) it.removeBinding() else it.putBinding(binding)
        }
    }

    private fun MutablePreferences.putBinding(binding: AccountOwnerBinding) {
        this[ACCOUNT_OWNER] = binding.owner
        this[ACCOUNT_TOKEN_FINGERPRINT] = binding.tokenFingerprint
        val pending = binding.pendingTokenFingerprint
        if (pending == null) remove(ACCOUNT_PENDING_FINGERPRINT) else this[ACCOUNT_PENDING_FINGERPRINT] = pending
    }

    private fun MutablePreferences.removeBinding() {
        remove(ACCOUNT_OWNER)
        remove(ACCOUNT_TOKEN_FINGERPRINT)
        remove(ACCOUNT_PENDING_FINGERPRINT)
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
        val ACCOUNT_OWNER = stringPreferencesKey("account_owner")
        val ACCOUNT_TOKEN_FINGERPRINT = stringPreferencesKey("account_token_fingerprint")
        val ACCOUNT_PENDING_FINGERPRINT = stringPreferencesKey("account_pending_token_fingerprint")
        val QUICK_ACCESS_PROMPT_SHOWN = booleanPreferencesKey("quick_access_prompt_shown")
        val WORKFLOW_TIP_INDEX = intPreferencesKey("workflow_tip_index")
        val WORKFLOW_TIPS_DISMISSED = booleanPreferencesKey("workflow_tips_dismissed")
        const val DEMO = "DEMO"
        const val REAL = "REAL"
    }
}
