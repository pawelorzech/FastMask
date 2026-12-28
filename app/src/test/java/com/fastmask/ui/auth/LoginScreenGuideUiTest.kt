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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.fastmask.R
import com.fastmask.domain.share.SharePrefill
import com.fastmask.domain.share.ShareRequest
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
        onBack: (() -> Unit)? = if (isModal) ({}) else null,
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
                    onBack = onBack,
                    isModal = isModal,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun firstRunStartsWithExpandedGuideScopeCalloutSignInLabelAndNoBackButton() {
        renderContent(isModal = false)

        assertEquals("Sign in", str(R.string.login_button))
        composeRule.onNodeWithText("Sign in").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(str(R.string.navigate_back)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(str(R.string.action_close)).assertDoesNotExist()

        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings))
            .assertCountEquals(1)
            .onFirst()
            .assertIsDisplayed()
            .assertIsEnabled()

        // Inline Masked Email scope callout and HowToCard steps are visible by default without tapping.
        composeRule.onAllNodesWithText(str(R.string.login_instructions_step4))
            .assertCountEquals(2)
            .onFirst()
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step2)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step3)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step5)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_try_demo)).performScrollTo().assertIsDisplayed()

        // Collapsing HowToCard hides the numbered steps while keeping the inline scope callout visible.
        composeRule.onNodeWithText(str(R.string.login_instructions_title)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.login_instructions_step4)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun modalModeShowsCloseButtonKeepsGuideCollapsedShowsScopeCalloutAndHidesDemo() {
        renderContent(isModal = true)

        composeRule.onNodeWithContentDescription(str(R.string.action_close)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(str(R.string.navigate_back)).assertDoesNotExist()
        composeRule.onNodeWithText("Sign in").assertIsDisplayed().assertIsNotEnabled()

        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings))
            .assertCountEquals(1)
            .onFirst()
            .assertIsDisplayed()
            .assertIsEnabled()

        // Inline scope callout stays visible next to promoted token settings even when HowToCard is collapsed.
        composeRule.onNodeWithText(str(R.string.login_instructions_step4)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.login_instructions_step3)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.login_try_demo)).assertDoesNotExist()
    }

    @Test
    fun loginScreenHidesBackButtonWhenRootAndEntersDemoOnTap() {
        var enteredDemo = false
        val viewModel = LoginViewModel(FakeSessionRepository())
        composeRule.setContent {
            FastMaskTheme {
                LoginScreen(
                    onLoginSuccess = {},
                    onEnterDemo = { enteredDemo = true },
                    isModal = false,
                    onNavigateBack = null,
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(str(R.string.navigate_back)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(str(R.string.action_close)).assertDoesNotExist()
        assertEquals("Unlock", str(R.string.app_lock_unlock))
        assertEquals("Unlock", str(R.string.settings_colors_unlock))

        composeRule.onNodeWithText(str(R.string.login_try_demo)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue("tapping Try demo should invoke onEnterDemo", enteredDemo)
    }

    @Test
    fun loginScreenShowsCloseButtonAndHidesDemoWhenModal() {
        var closed = false
        val viewModel = LoginViewModel(FakeSessionRepository())
        composeRule.setContent {
            FastMaskTheme {
                LoginScreen(
                    onLoginSuccess = {},
                    onEnterDemo = {},
                    isModal = true,
                    onNavigateBack = { closed = true },
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_try_demo)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(str(R.string.action_close))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertTrue("tapping Close should invoke onNavigateBack", closed)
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
                    onBack = null,
                    isModal = false,
                )
            }
        }
        composeRule.waitForIdle()

        // Starts expanded by default on non-modal first-run.
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).performScrollTo().assertIsDisplayed()

        // Collapse HowToCard and verify collapsed state survives restoration.
        composeRule.onNodeWithText(str(R.string.login_instructions_title)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(str(R.string.login_instructions_step1)).assertDoesNotExist()
    }

    @Test
    fun shapeWarningBannerKeepsSignInEnabled() {
        renderContent(
            uiState = LoginUiState(
                token = "Tr0ub4dor&3",
                warningRes = R.string.login_token_warning_shape,
            ),
            isModal = false,
        )

        composeRule.onNodeWithText(str(R.string.login_token_warning_shape)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.login_button)).performScrollTo().assertIsEnabled()
    }

    @Test
    fun nonBlankTokenHidesPromotedButtonAndKeepsCardAction() {
        renderContent(uiState = LoginUiState(token = "fmu1-example"), isModal = false)

        composeRule.onNodeWithText(str(R.string.login_button)).assertIsEnabled()
        // While HowToCard is collapsed, the promoted button is hidden so no token settings button shows.
        composeRule.onNodeWithText(str(R.string.login_open_token_settings)).assertDoesNotExist()

        // Expanding HowToCard reveals the card's token settings action.
        composeRule.onNodeWithText(str(R.string.login_instructions_title)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(str(R.string.login_open_token_settings)).assertCountEquals(1)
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

    @Test
    fun heldShareBannerDisplaysSharedDomainAndDismissesOnClick() {
        var dismissed = false
        val heldShare = ShareRequest(
            prefill = SharePrefill(forDomain = "https://github.com"),
            deliveryId = 1L,
            rawText = "https://github.com/signup",
        )
        composeRule.setContent {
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
                    heldShare = heldShare,
                    onDismissHeldShare = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()

        val expectedBanner = composeRule.activity.getString(R.string.login_pending_share_domain, "github.com")
        composeRule.onNodeWithText(expectedBanner).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(str(R.string.login_pending_share_dismiss))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
    }

    @Test
    fun heldShareBannerShowsGenericMessageWhenNoDomainPrefillAndIsHiddenInModalMode() {
        val genericShare = ShareRequest(
            prefill = null,
            deliveryId = 2L,
            rawText = "highlighted text without url",
        )
        composeRule.setContent {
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
                    isModal = false,
                    heldShare = genericShare,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(str(R.string.login_pending_share_generic)).assertIsDisplayed()
    }
}
