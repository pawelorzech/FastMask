package com.fastmask.ui.components

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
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
@Config(sdk = [35])
class MaskPresentationDialogUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun switchesBetweenLargePhoneticAndQrModesAndTogglesMailto() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")
        var copiedAddress: String? = null
        var dismissed = false

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(
                    email = email,
                    onCopyEmail = { addr ->
                        copiedAddress = addr
                        true
                    },
                    onDismiss = { dismissed = true },
                )
            }
        }

        // Default Large mode shows local part, domain, text size slider, and copy CTA.
        composeRule.onNodeWithText("bluebottlecoffee.com").assertIsDisplayed()
        composeRule.onNodeWithTag("presentation_large_local").assertIsDisplayed()
        composeRule.onNodeWithText("@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithTag("presentation_font_size_slider").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.presentation_text_size_sp, 48)).assertIsDisplayed()

        // Switch to Phonetic mode: slider hides and NATO words appear.
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performClick()
        composeRule.onNodeWithTag("presentation_font_size_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("presentation_phonetic_list").assertIsDisplayed()
        composeRule.onNodeWithText("Charlie").assertIsDisplayed()
        composeRule.onNodeWithText("Oscar").assertIsDisplayed()

        // Switch to QR mode and toggle mailto:.
        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performClick()
        composeRule.onNodeWithTag("presentation_qr_canvas").assertIsDisplayed()
        composeRule.onNodeWithText("coffee.48@fastmail.com").assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle)).performClick()
        composeRule.onNodeWithText("mailto:coffee.48@fastmail.com").assertIsDisplayed()

        // Copy button copies the email address.
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email)).performClick()
        assertEquals("coffee.48@fastmail.com", copiedAddress)

        // Close button dismisses the dialog.
        composeRule.onNodeWithContentDescription(string(R.string.action_close)).performClick()
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun phoneLandscapeStillShowsTheAddressAndReachesTheCopyButton() {
        val email = mask("m1", email = "coffee.48@fastmail.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }

        composeRule.onNodeWithTag("presentation_large_local").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun rendersLong64CharLocalPartCleanly() {
        val longLocal = "a".repeat(64)
        val email = mask("m-long", email = "$longLocal@fastmail.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(
                    email = email,
                    onCopyEmail = { true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("presentation_large_local").assertIsDisplayed()
        composeRule.onNodeWithText("@fastmail.com").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun shortLandscapeUsesSingleVerticalScrollContainerAcrossAllThreeModes() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")
        val verticalScrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        // LARGE mode: single outer verticalScroll container, slider visible, Copy reachable.
        assertEquals(1, composeRule.onAllNodes(verticalScrollMatcher).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("presentation_font_size_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email)).performScrollTo().assertIsDisplayed()

        // PHONETIC mode: single outer verticalScroll container (no nested LazyColumn), slider hidden, Copy reachable.
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodes(verticalScrollMatcher).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("presentation_font_size_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("presentation_phonetic_list").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email)).performScrollTo().assertIsDisplayed()

        // QR mode: single outer verticalScroll container (no nested verticalScroll), QR card + mailto + Copy reachable.
        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodes(verticalScrollMatcher).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("presentation_qr_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email)).performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun portraitControlsMeetMinimumTouchTargetsAndSemantics() {
        val email = mask("m1", email = "x8@fm.io", forDomain = "bluebottlecoffee.com")
        val isPoliteLiveRegion =
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }

        // Close button meets 48dp x 48dp minimum touch target.
        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val closeTouch = composeRule.onNodeWithContentDescription(string(R.string.action_close))
            .fetchSemanticsNode().touchBoundsInRoot
        assertTrue("Close touch width >= 48dp (was ${closeTouch.width / density}dp)", closeTouch.width >= minTouchPx - 1f)
        assertTrue("Close touch height >= 48dp (was ${closeTouch.height / density}dp)", closeTouch.height >= minTouchPx - 1f)

        // Text-size slider exposes formatted sp stateDescription and hides decorative "A" labels.
        composeRule.onNodeWithTag("presentation_font_size_slider")
            .assert(hasStateDescription(string(R.string.presentation_text_size_sp, 48)))
        composeRule.onAllNodes(hasText("A")).assertCountEquals(0)

        // Phonetic rows merge character badge and NATO word into a single semantics node.
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performClick()
        composeRule.onNode(hasText("x") and hasText("X-ray")).assertIsDisplayed()
        composeRule.onNode(hasText("8") and hasText("Eight")).assertIsDisplayed()
        composeRule.onNode(hasText("@") and hasText("At")).assertIsDisplayed()

        // QR mode: payload has polite live region before & after toggling, mailto row >= 48dp tall.
        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performClick()
        composeRule.onNodeWithTag("presentation_qr_payload")
            .assert(isPoliteLiveRegion and hasText("x8@fm.io"))
        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithTag("presentation_qr_payload")
            .assert(isPoliteLiveRegion and hasText("mailto:x8@fm.io"))
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun compactLandscapeCloseAndMailtoRowMeetMinimumTouchTargets() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(
                    email = email,
                    onCopyEmail = { true },
                    onDismiss = {},
                    initialMode = PresentationMode.QR,
                )
            }
        }

        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val closeTouch = composeRule.onNodeWithContentDescription(string(R.string.action_close))
            .fetchSemanticsNode().touchBoundsInRoot
        assertTrue("Close touch width >= 48dp (was ${closeTouch.width / density}dp)", closeTouch.width >= minTouchPx - 1f)
        assertTrue("Close touch height >= 48dp (was ${closeTouch.height / density}dp)", closeTouch.height >= minTouchPx - 1f)

        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle))
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }
}
