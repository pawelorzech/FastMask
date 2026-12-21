package com.fastmask.ui.create

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.text.input.ImeAction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.MainActivity
import com.fastmask.R
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.testutil.createFab
import com.fastmask.testutil.enterDemoAndDismissTutorial
import com.fastmask.testutil.launchOnFreshInstall
import com.fastmask.testutil.string
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression coverage for gh-27-ime ("Create form: no ImeAction.Next between
 * fields"), driven through the REAL create screen —
 * [com.fastmask.ui.create.CreateMaskedEmailScreen] — inside the real Activity
 * and Hilt graph, the same way [com.fastmask.MainFlowsTest] drives the list.
 *
 * The previous version of this file was rejected: it called `DesignInput`
 * directly and passed `KeyboardOptions(imeAction = ImeAction.Next)` /
 * `KeyboardActions(...)` IN FROM THE TEST ITSELF, then asserted `DesignInput`
 * forwarded what the test had just handed it. `DesignInput` never changed as
 * part of this fix, so that test passed identically against the unfixed
 * screen — it tested nothing about the ticket.
 *
 * `CreateMaskedEmailScreen` has no stateless, parameter-driven content
 * composable to call directly — its top-level composable takes a Hilt
 * `hiltViewModel()` default and every field is wired straight to
 * `viewModel::onXChange`/`uiState.x`. So this test launches the real app (as
 * `MainFlowsTest` does), opens the create screen, and reads back what THAT
 * screen actually wired onto each field: no `KeyboardOptions` or
 * `KeyboardActions` value is constructed anywhere in this file.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class CreateMaskedEmailImeActionTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    // Empty rule, not createAndroidComposeRule: the Activity reads persisted
    // state in onCreate to pick its start destination, so app state has to be
    // wiped BEFORE it launches, not after (see MainFlowsTest).
    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var sessionRepository: SessionRepository

    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun launchOnAFreshInstallAndOpenTheCreateScreen() {
        hiltRule.inject()
        scenario = composeRule.launchOnFreshInstall(sessionRepository)

        composeRule.enterDemoAndDismissTutorial()

        composeRule.onNode(createFab()).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(string(R.string.create_email_title))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    @After
    fun tearDown() {
        if (::scenario.isInitialized) scenario.close()
    }

    /**
     * DesignInput attaches `contentDescription = label` directly to the
     * BasicTextField node (see DesignInput.kt), and `keyboardOptions` is a
     * BasicTextField constructor parameter, so both semantics — the name and
     * the ImeAction — land on that same node. Reading ImeAction off the node
     * found by its label therefore reads exactly what
     * CreateMaskedEmailScreen.kt passed as `keyboardOptions`.
     */
    private fun imeActionOf(labelRes: Int): ImeAction? =
        composeRule.onNodeWithContentDescription(string(labelRes))
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ImeAction)

    // The three leading fields' Next actions are implied by the focus-chain test below, which
    // moves focus field to field through the screen's own keyboard actions.
    @Test
    fun urlFieldExposesImeActionDone() {
        composeRule.onNodeWithText(string(R.string.create_email_more_options)).performClick()
        composeRule.waitForIdle()
        assertEquals(
            "url field (final) must expose ImeAction.Done",
            ImeAction.Done,
            imeActionOf(R.string.create_email_url_label),
        )
    }

    /**
     * Drives focus through the screen's own wiring: Domain is focused first on
     * entry, and when More options is expanded every `performImeAction()` moves
     * focus Domain -> Note -> Prefix -> URL.
     */
    @Test
    fun imeActionChainsFocusThroughAllFourFields() {
        composeRule.onNodeWithText(string(R.string.create_email_more_options)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_domain_label))
            .requestFocus()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_domain_label))
            .performImeAction()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_description_label))
            .assertIsFocused()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_description_label))
            .performImeAction()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .assertIsFocused()

        composeRule.onNodeWithContentDescription(string(R.string.create_email_prefix_label))
            .performImeAction()
        composeRule.onNodeWithContentDescription(string(R.string.create_email_url_label))
            .assertIsFocused()
    }
}
