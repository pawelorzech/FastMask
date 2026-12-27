package com.fastmask

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.fastmask.testutil.mask
import com.fastmask.ui.auth.LoginContent
import com.fastmask.ui.auth.LoginUiState
import com.fastmask.ui.components.TutorialOverlay
import com.fastmask.ui.components.TutorialStep
import com.fastmask.ui.create.CreateMaskedEmailContent
import com.fastmask.ui.create.CreateMaskedEmailUiState
import com.fastmask.ui.detail.MaskedEmailDetailContent
import com.fastmask.ui.detail.MaskedEmailDetailUiState
import com.fastmask.ui.list.CreateFab
import com.fastmask.ui.list.ListChromeActions
import com.fastmask.ui.list.ListRowActions
import com.fastmask.ui.list.MaskedEmailListContent
import com.fastmask.ui.list.MaskedEmailListUiState
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies every Compose `testTag` referenced by `BaselineProfileGenerator` is attached
 * to the expected destination or interactive control and triggers its expected action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class BaselineProfileJourneyTagsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun loginScreenExposesStableTagsAndDemoAction() {
        var demoClicks = 0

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
                    onEnterDemo = { demoClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("login_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("login_try_demo")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, demoClicks)
    }

    @Test
    fun tutorialOverlayExposesStableTagsAndSkipAction() {
        var skipClicks = 0

        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = listOf(
                        TutorialStep(
                            title = "Title",
                            description = "Description",
                            targetBounds = null,
                        ),
                    ),
                    visible = true,
                    onComplete = {},
                    onSkip = { skipClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("tutorial_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("tutorial_skip")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, skipClicks)
    }

    @Test
    fun emailListExposesStableTagsForListFabAndRows() {
        var createClicks = 0
        var openedId: String? = null
        val sample = mask("demo-1")

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(emails = listOf(sample)),
                    chromeActions = ListChromeActions(onNavigateToCreate = { createClicks++ }),
                    rowActions = ListRowActions(onOpen = { openedId = it.id }),
                )
            }
        }

        composeRule.onNodeWithTag("email_list_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("mask_list").assertIsDisplayed()
        composeRule.onNodeWithTag("create_mask_fab")
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag("mask_list_row_${sample.id}")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, createClicks)
        assertEquals(sample.id, openedId)
    }

    @Test
    fun collapsedCreateFabRetainsStableTestTag() {
        var createClicks = 0

        composeRule.setContent {
            FastMaskTheme {
                CreateFab(
                    extended = false,
                    onNewMask = { createClicks++ },
                )
            }
        }

        composeRule.onNodeWithTag("create_mask_fab")
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, createClicks)
    }

    @Test
    fun createScreenExposesStableDestinationTag() {
        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                )
            }
        }

        composeRule.onNodeWithTag("create_email_screen").assertIsDisplayed()
    }

    @Test
    fun detailScreenExposesStableDestinationTag() {
        val sample = mask("demo-detail")

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailContent(
                    uiState = MaskedEmailDetailUiState(email = sample),
                    snackbarHostState = remember { SnackbarHostState() },
                    banner = {},
                    onBack = {},
                    onRetry = {},
                    onDismissError = {},
                    onReauthenticate = {},
                    onDescriptionChange = {},
                    onForDomainChange = {},
                    onUrlChange = {},
                    onEnable = {},
                    onDisable = {},
                    onSaveChanges = {},
                    onCancelEdits = {},
                    onCopyEmail = { true },
                    onArchiveClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("email_detail_screen").assertIsDisplayed()
    }
}
