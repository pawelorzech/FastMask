package com.fastmask.data.session

import android.content.Context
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

/** The keys and stored values predate this class and must not change, or upgrades lose the demo state. */
@Singleton
class SessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    suspend fun isDemo(): Boolean = context.settingsDataStore.data.first()[APP_MODE] == DEMO

    val tutorialCompleted: Flow<Boolean> =
        context.settingsDataStore.data.map { it[TUTORIAL_COMPLETED] ?: false }

    val accountOnboarding: Flow<AccountOnboardingState> =
        context.settingsDataStore.data.map { prefs ->
            AccountOnboardingState(
                quickAccessPromptShown = prefs[QUICK_ACCESS_PROMPT_SHOWN] ?: false,
                tipIndex = (prefs[WORKFLOW_TIP_INDEX] ?: 0).coerceAtLeast(0),
                tipsDismissed = prefs[WORKFLOW_TIPS_DISMISSED] ?: false,
            )
        }

    suspend fun startDemo() = setMode(DEMO)

    suspend fun endDemo() = setMode(REAL)

    private suspend fun setMode(mode: String) {
        context.settingsDataStore.edit {
            it[APP_MODE] = mode
            it[TUTORIAL_COMPLETED] = false
        }
    }

    suspend fun completeTutorial() {
        context.settingsDataStore.edit { it[TUTORIAL_COMPLETED] = true }
    }

    suspend fun markQuickAccessPromptShown() {
        context.settingsDataStore.edit { it[QUICK_ACCESS_PROMPT_SHOWN] = true }
    }

    suspend fun setWorkflowTipIndex(index: Int) {
        context.settingsDataStore.edit { it[WORKFLOW_TIP_INDEX] = index.coerceAtLeast(0) }
    }

    suspend fun dismissWorkflowTips() {
        context.settingsDataStore.edit { it[WORKFLOW_TIPS_DISMISSED] = true }
    }

    suspend fun resetAccountOnboarding() {
        context.settingsDataStore.edit {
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
        const val DEMO = "DEMO"
        const val REAL = "REAL"
    }
}
