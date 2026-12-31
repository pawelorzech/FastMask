package com.fastmask.data.session

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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

    fun accountOnboarding(owner: String?): Flow<AccountOnboardingState> =
        dataStore.data.map { prefs -> prefs.accountOnboardingFor(owner) }

    suspend fun readAccountOnboarding(owner: String?): AccountOnboardingState =
        accountOnboarding(owner).first()

    suspend fun startDemo() = setMode(DEMO, resetOnboarding = true)

    suspend fun endDemo() = setMode(REAL, resetOnboarding = true)

    /** [endDemo] and the owner of the just-saved token in a single write. */
    suspend fun completeSignIn(
        binding: AccountOwnerBinding,
        resetOnboarding: Boolean = false,
    ) = setMode(REAL, binding, resetOnboarding = resetOnboarding)

    private suspend fun setMode(
        mode: String,
        binding: AccountOwnerBinding? = null,
        resetOnboarding: Boolean = false,
    ) {
        dataStore.edit {
            it[APP_MODE] = mode
            it[TUTORIAL_COMPLETED] = false
            if (binding == null) it.removeBinding() else it.putBinding(binding)
            if (resetOnboarding) it.clearAccountOnboarding()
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

    suspend fun markQuickAccessPromptShown(owner: String) {
        editAccountOnboarding(owner) { it.copy(quickAccessPromptShown = true) }
    }

    suspend fun recordQuickAccessPromptForegroundImpression(owner: String) {
        editAccountOnboarding(owner) { current ->
            val nextImpressions = (current.quickAccessPromptImpressions + 1)
                .coerceAtMost(AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS)
            current.copy(
                quickAccessPromptImpressions = nextImpressions,
                quickAccessPromptShown = current.quickAccessPromptShown ||
                    nextImpressions >= AccountOnboardingState.MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS,
            )
        }
    }

    suspend fun setWorkflowTipIndex(owner: String, index: Int) {
        val clamped = index.coerceAtLeast(0)
        editAccountOnboarding(owner) { it.copy(tipIndex = clamped) }
    }

    suspend fun dismissWorkflowTips(owner: String) {
        editAccountOnboarding(owner) { it.copy(tipsDismissed = true) }
    }

    suspend fun dismissHygieneBanner(
        owner: String,
        flaggedCount: Int,
        dismissedAtMillis: Long,
    ) {
        val clampedCount = flaggedCount.coerceAtLeast(0)
        editAccountOnboarding(owner) {
            it.copy(
                hygieneBannerDismissedCount = clampedCount,
                hygieneBannerDismissedAtMillis = dismissedAtMillis,
            )
        }
    }

    suspend fun resetAccountOnboarding() {
        dataStore.edit { it.clearAccountOnboarding() }
    }

    private suspend fun editAccountOnboarding(
        owner: String,
        transform: (AccountOnboardingState) -> AccountOnboardingState,
    ) {
        if (owner.isBlank()) return
        dataStore.edit { prefs ->
            val updated = transform(prefs.accountOnboardingFor(owner))
            prefs[ONBOARDING_OWNER] = owner
            prefs[QUICK_ACCESS_PROMPT_SHOWN] = updated.quickAccessPromptShown
            prefs[QUICK_ACCESS_PROMPT_IMPRESSIONS] = updated.quickAccessPromptImpressions.coerceAtLeast(0)
            prefs[WORKFLOW_TIP_INDEX] = updated.tipIndex.coerceAtLeast(0)
            prefs[WORKFLOW_TIPS_DISMISSED] = updated.tipsDismissed
            val dismissedCount = updated.hygieneBannerDismissedCount
            val dismissedAt = updated.hygieneBannerDismissedAtMillis
            if (dismissedCount != null && dismissedAt != null) {
                prefs[HYGIENE_BANNER_DISMISSED_COUNT] = dismissedCount.coerceAtLeast(0)
                prefs[HYGIENE_BANNER_DISMISSED_AT_MILLIS] = dismissedAt
            } else {
                prefs.remove(HYGIENE_BANNER_DISMISSED_COUNT)
                prefs.remove(HYGIENE_BANNER_DISMISSED_AT_MILLIS)
            }
        }
    }

    private fun Preferences.accountOnboardingFor(owner: String?): AccountOnboardingState {
        if (owner.isNullOrBlank()) return AccountOnboardingState()
        // Records written before the owner was stored have none: they stay, so an update does not
        // show dismissed tips again. Every reset zeroes the flags and every write stamps the owner.
        val stored = this[ONBOARDING_OWNER]
        if (stored != null && stored != owner) return AccountOnboardingState()
        val storedDismissedCount = this[HYGIENE_BANNER_DISMISSED_COUNT]?.coerceAtLeast(0)
        val storedDismissedAt = this[HYGIENE_BANNER_DISMISSED_AT_MILLIS]
        val hasSnoozeSnapshot = storedDismissedCount != null && storedDismissedAt != null
        return AccountOnboardingState(
            quickAccessPromptShown = this[QUICK_ACCESS_PROMPT_SHOWN] ?: false,
            tipIndex = (this[WORKFLOW_TIP_INDEX] ?: 0).coerceAtLeast(0),
            tipsDismissed = this[WORKFLOW_TIPS_DISMISSED] ?: false,
            quickAccessPromptImpressions = (this[QUICK_ACCESS_PROMPT_IMPRESSIONS] ?: 0).coerceAtLeast(0),
            hygieneBannerDismissedCount = if (hasSnoozeSnapshot) storedDismissedCount else null,
            hygieneBannerDismissedAtMillis = if (hasSnoozeSnapshot) storedDismissedAt else null,
        )
    }

    private fun MutablePreferences.clearAccountOnboarding() {
        remove(ONBOARDING_OWNER)
        this[QUICK_ACCESS_PROMPT_SHOWN] = false
        this[QUICK_ACCESS_PROMPT_IMPRESSIONS] = 0
        this[WORKFLOW_TIP_INDEX] = 0
        this[WORKFLOW_TIPS_DISMISSED] = false
        remove(HYGIENE_BANNER_DISMISSED_COUNT)
        remove(HYGIENE_BANNER_DISMISSED_AT_MILLIS)
    }

    private companion object {
        val APP_MODE = stringPreferencesKey("app_mode")
        val TUTORIAL_COMPLETED = booleanPreferencesKey("tutorial_completed")
        val ACCOUNT_OWNER = stringPreferencesKey("account_owner")
        val ACCOUNT_TOKEN_FINGERPRINT = stringPreferencesKey("account_token_fingerprint")
        val ACCOUNT_PENDING_FINGERPRINT = stringPreferencesKey("account_pending_token_fingerprint")
        val ONBOARDING_OWNER = stringPreferencesKey("account_onboarding_owner")
        val QUICK_ACCESS_PROMPT_SHOWN = booleanPreferencesKey("quick_access_prompt_shown")
        val QUICK_ACCESS_PROMPT_IMPRESSIONS = intPreferencesKey("quick_access_prompt_impressions")
        val WORKFLOW_TIP_INDEX = intPreferencesKey("workflow_tip_index")
        val WORKFLOW_TIPS_DISMISSED = booleanPreferencesKey("workflow_tips_dismissed")
        val HYGIENE_BANNER_DISMISSED_COUNT = intPreferencesKey("hygiene_banner_dismissed_count")
        val HYGIENE_BANNER_DISMISSED_AT_MILLIS = longPreferencesKey("hygiene_banner_dismissed_at_millis")
        const val DEMO = "DEMO"
        const val REAL = "REAL"
    }
}
