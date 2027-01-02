package com.fastmask.ui.create

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class CreateDuplicateBannerUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun duplicateBannerShowsSingleMatchAndSupportsCopyOpenAndCreate() {
        val existing = mask(id = "m-1", state = EmailState.ENABLED, forDomain = "https://figma.com")
            .copy(email = "quiet.harbor@fastmail.com")
        var copiedEmail: String? = null
        var openedId: String? = null
        var createClicked = false

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(
                        forDomain = "figma.com",
                        duplicateMasks = listOf(existing),
                    ),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = { createClicked = true },
                    onReauthenticate = {},
                    onCopyExistingMask = { copiedEmail = it },
                    onOpenExistingMask = { openedId = it },
                )
            }
        }

        composeRule.onNodeWithTag("duplicate_domain_banner").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.create_duplicate_banner_title)).assertIsDisplayed()
        composeRule.onNodeWithText("quiet.harbor@fastmail.com").assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.create_email_copy_action)).performClick()
        assertEquals("quiet.harbor@fastmail.com", copiedEmail)

        composeRule.onNodeWithText(string(R.string.create_duplicate_open_action)).performClick()
        assertEquals("m-1", openedId)

        // Banner is non-blocking: the user can still create another mask for the same domain.
        composeRule.onNodeWithText(string(R.string.create_email_button))
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertTrue(createClicked)
    }

    @Test
    fun duplicateBannerShowsCountWhenMultipleMasksMatch() {
        val first = mask(id = "m-1", state = EmailState.ENABLED, forDomain = "https://figma.com")
            .copy(email = "first.mask@fastmail.com")
        val second = mask(id = "m-2", state = EmailState.DISABLED, forDomain = "https://www.figma.com")
            .copy(email = "second.mask@fastmail.com")

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(
                        forDomain = "figma.com",
                        duplicateMasks = listOf(first, second),
                    ),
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

        composeRule.onNodeWithText(string(R.string.create_duplicate_banner_title_multiple, 2))
            .assertIsDisplayed()
        composeRule.onNodeWithText("first.mask@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun duplicateBannerIsHiddenWhenNoMasksMatch() {
        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(forDomain = "unmatched.example"),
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

        composeRule.onNodeWithTag("duplicate_domain_banner").assertDoesNotExist()
    }

    @Test
    fun duplicateBannerIsHiddenAndLoadingIndicatorShownWhileCheckingDuplicates() {
        val stale = mask(id = "m-stale", state = EmailState.ENABLED, forDomain = "https://figma.com")
            .copy(email = "stale.mask@fastmail.com")

        composeRule.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(
                        forDomain = "figma.com",
                        duplicateMasks = listOf(stale),
                        isCheckingDuplicates = true,
                    ),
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

        composeRule.onNodeWithTag("create_duplicate_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("duplicate_domain_banner").assertDoesNotExist()
    }
}
