package com.fastmask.ui.auth

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fastmask.R
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LoginScreenGuideUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(id: Int): String = composeRule.activity.getString(id)

    private fun renderContent(
        uiState: LoginUiState = LoginUiState(),
        isModal: Boolean = false,
        settingsOpenFailed: Boolean = false,
        onOpenTokenSettings: () -> Unit = {},
    ) {
        composeRule.setContent {
            FastMaskTheme {
                LoginContent(
                    uiState = uiState,
                    showToken = false,
                    settingsOpenFailed = settingsOpenFailed,
                    onTokenChange = {},
                    onToggleShowToken = {},
                    onPaste = {},
                    onLogin = {},
                    onOpenTokenSettings = onOpenTokenSettings,
                    onEnterDemo = {},
                    onBack = {},
                    isModal = isModal,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun firstRunOpensGuideAndShowsPromotedTokenSettingsWithoutDuplication() {
        renderContent(isModal = false)

        composeRule.onNodeWithText(str(R.string.login_button)).assertIsNotEnabled()
        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings))
            .assertCountEquals(1)
            .onFirst()
            .assertIsDisplayed()
            .assertIsEnabled()

        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step2)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step3)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step4)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step5)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_try_demo)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun modalModeKeepsGuideCollapsedAndShowsPromotedTokenSettings() {
        renderContent(isModal = true)

        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings))
            .assertCountEquals(1)
            .onFirst()
            .assertIsDisplayed()
            .assertIsEnabled()

        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.login_instructions_step3)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.login_try_demo)).assertDoesNotExist()
    }

    @Test
    fun howToCardToggleSurvivesStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            FastMaskTheme {
                LoginContent(
                    uiState = LoginUiState(),
                    showToken = false,
                    settingsOpenFailed = false,
                    onTokenChange = {},
                    onToggleShowToken = {},
                    onPaste = {},
                    onLogin = {},
                    onOpenTokenSettings = {},
                    onEnterDemo = {},
                    onBack = {},
                    isModal = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).performScrollTo().assertIsDisplayed()

        // Collapse HowToCard and verify collapsed state survives restoration.
        composeRule.onNodeWithText(str(R.string.login_instructions_title)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()

        // Promoted button stays accessible even while HowToCard is collapsed.
        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun nonBlankTokenHidesPromotedButtonAndKeepsCardAction() {
        renderContent(uiState = LoginUiState(token = "fmu1-example"), isModal = false)

        composeRule.onNodeWithText(str(R.string.login_button)).assertIsEnabled()
        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings)).assertCountEquals(1)

        // Collapsing HowToCard removes the card's button, confirming the promoted button is hidden.
        composeRule.onNodeWithText(str(R.string.login_instructions_title)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).assertDoesNotExist()
    }

    @Test
    fun missingScopeHidesPromotedButtonToAvoidDuplication() {
        renderContent(
            uiState = LoginUiState(token = "", error = LoginError.MissingScope),
            isModal = true,
        )

        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings))
            .assertCountEquals(1)
            .onFirst()
            .assertIsDisplayed()
    }

    @Test
    fun tappingPromotedButtonLaunchesBrowsableTokenSettingsIntent() {
        val viewModel = LoginViewModel(FakeSessionRepository())
        composeRule.setContent {
            FastMaskTheme {
                LoginScreen(
                    onLoginSuccess = {},
                    onEnterDemo = {},
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).performScrollTo().performClick()
        composeRule.waitForIdle()

        val started = Shadows.shadowOf(composeRule.activity).nextStartedActivity
        assertNotNull("expected a browser intent to be started", started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(TOKEN_SETTINGS_URL, started.dataString)
        assertTrue(
            "intent must carry CATEGORY_BROWSABLE",
            started.hasCategory(Intent.CATEGORY_BROWSABLE),
        )
    }

    @Test
    fun browserLaunchFailureShowsPoliteLiveRegionOutsideCollapsedCard() {
        Shadows.shadowOf(composeRule.activity.application).checkActivities(true)
        val viewModel = LoginViewModel(FakeSessionRepository())
        composeRule.setContent {
            FastMaskTheme {
                LoginScreen(
                    onLoginSuccess = {},
                    onEnterDemo = {},
                    isModal = true,
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).performScrollTo().performClick()
        composeRule.waitForIdle()

        val politeLiveRegion = SemanticsMatcher.expectValue(
            SemanticsProperties.LiveRegion,
            LiveRegionMode.Polite,
        )
        composeRule.onAllNodes(
            hasText(str(R.string.login_open_browser_failed)) and politeLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertIsDisplayed()
    }
}
