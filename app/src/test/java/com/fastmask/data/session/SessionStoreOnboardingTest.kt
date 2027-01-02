package com.fastmask.data.session

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.model.AccountOnboardingState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(OWNER_A))
        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(null))
    }

    @Test
    fun persistsOnboardingFlagsAcrossReopenedStoreAndResetsCleanly() = runTest {
        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        store.markQuickAccessPromptShown(OWNER_A)

        val reopened = SessionStore(context)
        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = true,
                quickAccessPromptImpressions = 1,
            ),
            reopened.accountOnboarding(OWNER_A).first(),
        )

        reopened.resetAccountOnboarding()
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_A))
    }

    @Test
    fun ignoresLegacyWorkflowTipKeysOnReadAndRemovesThemOnReset() = runTest {
        val legacyTipIndexKey = intPreferencesKey("workflow_tip_index")
        val legacyTipsDismissedKey = booleanPreferencesKey("workflow_tips_dismissed")
        val binding = AccountOwnerBinding(OWNER_A, "fp-a")

        store.completeSignIn(binding, resetOnboarding = false)
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("account_onboarding_owner")] = OWNER_A
            prefs[booleanPreferencesKey("quick_access_prompt_shown")] = true
            prefs[intPreferencesKey("quick_access_prompt_impressions")] = 1
            prefs[legacyTipIndexKey] = 4
            prefs[legacyTipsDismissedKey] = true
        }

        val reopened = SessionStore(context)
        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = true,
                quickAccessPromptImpressions = 1,
            ),
            reopened.readAccountOnboarding(OWNER_A),
        )
        assertEquals(binding, reopened.accountBinding())

        reopened.resetAccountOnboarding()
        val afterReset = context.settingsDataStore.data.first()
        assertNull(afterReset[legacyTipIndexKey])
        assertNull(afterReset[legacyTipsDismissedKey])
        assertEquals(AccountOnboardingState(), reopened.readAccountOnboarding(OWNER_A))
        assertEquals(binding, reopened.accountBinding())
    }

    @Test
    fun failsClosedForMismatchedOrNullOwnerAndKeepsUnownedRecords() = runTest {
        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        store.markQuickAccessPromptShown(OWNER_A)

        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(OWNER_B))
        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(null))
        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(""))

        // Records from before account_onboarding_owner survive the update for the signed-in account.
        context.settingsDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey("account_onboarding_owner"))
            prefs[booleanPreferencesKey("quick_access_prompt_shown")] = true
            prefs[intPreferencesKey("quick_access_prompt_impressions")] = 1
            prefs[intPreferencesKey("workflow_tip_index")] = 2
            prefs[booleanPreferencesKey("workflow_tips_dismissed")] = true
        }
        assertEquals(
            AccountOnboardingState(quickAccessPromptShown = true, quickAccessPromptImpressions = 1),
            store.readAccountOnboarding(OWNER_A),
        )
        assertEquals(AccountOnboardingState(), store.readAccountOnboarding(null))
    }

    @Test
    fun subsequentWriteForDifferentOwnerDoesNotMergeStaleFields() = runTest {
        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        store.markQuickAccessPromptShown(OWNER_A)

        // Writing a single field for Owner B must start from clean defaults and overwrite A's flags.
        store.markQuickAccessPromptShown(OWNER_B)

        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = true,
                quickAccessPromptImpressions = 0,
            ),
            SessionStore(context).readAccountOnboarding(OWNER_B),
        )
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_A))
    }

    @Test
    fun modeTransitionsAndCompleteSignInResetOnboardingAtomicallyWhenRequested() = runTest {
        val bindingA = AccountOwnerBinding(OWNER_A, "fp-a")
        val bindingB = AccountOwnerBinding(OWNER_B, "fp-b")
        val expectedA = AccountOnboardingState(
            quickAccessPromptShown = true,
            quickAccessPromptImpressions = 1,
        )

        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        store.markQuickAccessPromptShown(OWNER_A)

        // Same-account completeSignIn (resetOnboarding = false) preserves onboarding.
        store.completeSignIn(bindingA, resetOnboarding = false)
        assertEquals(expectedA, SessionStore(context).readAccountOnboarding(OWNER_A))

        // Cross-account completeSignIn (resetOnboarding = true) clears onboarding atomically.
        store.completeSignIn(bindingB, resetOnboarding = true)
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_A))
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_B))

        // startDemo and endDemo also clear onboarding atomically.
        store.markQuickAccessPromptShown(OWNER_B)
        store.startDemo()
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_B))

        store.markQuickAccessPromptShown(OWNER_B)
        store.endDemo()
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_B))
    }

    @Test
    fun foregroundImpressionsPersistReachThresholdAtTwoAndResetOnAccountChanges() = runTest {
        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = false,
                quickAccessPromptImpressions = 1,
            ),
            SessionStore(context).readAccountOnboarding(OWNER_A),
        )

        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        assertEquals(
            AccountOnboardingState(
                quickAccessPromptShown = true,
                quickAccessPromptImpressions = 2,
            ),
            SessionStore(context).readAccountOnboarding(OWNER_A),
        )

        // Additional calls stay clamped at the threshold.
        store.recordQuickAccessPromptForegroundImpression(OWNER_A)
        assertEquals(2, SessionStore(context).readAccountOnboarding(OWNER_A).quickAccessPromptImpressions)

        // Cross-account sign-in clears both quickAccessPromptShown and quickAccessPromptImpressions.
        store.completeSignIn(AccountOwnerBinding(OWNER_B, "fp-b"), resetOnboarding = true)
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_A))
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_B))

        // Negative stored values clamp to zero.
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("account_onboarding_owner")] = OWNER_B
            prefs[intPreferencesKey("quick_access_prompt_impressions")] = -3
        }
        assertEquals(0, store.readAccountOnboarding(OWNER_B).quickAccessPromptImpressions)
    }

    @Test
    fun hygieneBannerSnoozePersistsPerOwnerAndResetsOnAccountOrDemoTransitions() = runTest {
        val dismissedAt = 1_770_000_000_000L
        store.dismissHygieneBanner(OWNER_A, flaggedCount = 4, dismissedAtMillis = dismissedAt)

        val reopened = SessionStore(context)
        assertEquals(
            AccountOnboardingState(
                hygieneBannerDismissedCount = 4,
                hygieneBannerDismissedAtMillis = dismissedAt,
            ),
            reopened.readAccountOnboarding(OWNER_A),
        )
        assertEquals(AccountOnboardingState(), reopened.readAccountOnboarding(OWNER_B))

        // Same-account completeSignIn preserves snooze snapshot.
        reopened.completeSignIn(AccountOwnerBinding(OWNER_A, "fp-a"), resetOnboarding = false)
        assertEquals(4, SessionStore(context).readAccountOnboarding(OWNER_A).hygieneBannerDismissedCount)
        assertEquals(dismissedAt, SessionStore(context).readAccountOnboarding(OWNER_A).hygieneBannerDismissedAtMillis)

        // Cross-account switch clears snooze snapshot.
        reopened.completeSignIn(AccountOwnerBinding(OWNER_B, "fp-b"), resetOnboarding = true)
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_A))
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding(OWNER_B))

        // Demo snooze persists under demo owner and clears on startDemo / endDemo.
        reopened.dismissHygieneBanner("demo", flaggedCount = 2, dismissedAtMillis = dismissedAt + 1000L)
        assertEquals(2, SessionStore(context).readAccountOnboarding("demo").hygieneBannerDismissedCount)
        reopened.startDemo()
        assertEquals(AccountOnboardingState(), SessionStore(context).readAccountOnboarding("demo"))
    }

    private companion object {
        const val OWNER_A = "account:owner-a"
        const val OWNER_B = "account:owner-b"
    }
}
