package com.fastmask.data.session

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.model.AccountOnboardingState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SessionStoreOnboardingTest {

    private lateinit var context: Context
    private lateinit var store: SessionStore

    @Before
    fun setUp() = runTest {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        store = SessionStore(context)
    }

    @Test
    fun defaultsToFreshOnboardingState() = runTest {
        assertEquals(AccountOnboardingState(), store.accountOnboarding.first())
    }

    @Test
    fun persistsOnboardingFlagsAcrossReopenedStoreAndResetsCleanly() = runTest {
        store.markQuickAccessPromptShown()
        store.setWorkflowTipIndex(3)
        store.dismissWorkflowTips()

        val reopened = SessionStore(context)
        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = true,
                tipIndex = 3,
                tipsDismissed = true,
            ),
            reopened.accountOnboarding.first(),
        )

        reopened.resetAccountOnboarding()
        assertEquals(AccountOnboardingState(), SessionStore(context).accountOnboarding.first())
    }

    @Test
    fun clampsNegativeStoredTipIndexToZero() = runTest {
        context.settingsDataStore.edit { prefs ->
            prefs[intPreferencesKey("workflow_tip_index")] = -5
        }

        assertEquals(0, store.accountOnboarding.first().tipIndex)
    }
}
