package com.fastmask.ui.components

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskPresentationDialogUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    @Config(qualifiers = "w411dp-h891dp")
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

    @Test
    @Config(qualifiers = "w411dp-h891dp")
    fun topBarSubtitleExposesHeadingSemantics() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }

        composeRule.onNodeWithText("bluebottlecoffee.com")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun default100PercentFontScaleKeepsAllThreeModeTabsOnSingleRow() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        val tabBounds = listOf(
            string(R.string.presentation_mode_large),
            string(R.string.presentation_mode_phonetic),
            string(R.string.presentation_mode_qr),
        ).map { label ->
            composeRule.onNodeWithText(label)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .fetchSemanticsNode().boundsInRoot
        }

        val firstTop = tabBounds.first().top
        tabBounds.forEach { bounds ->
            assertEquals("All 3 tabs should stay on a single row at 100% scale", firstTop, bounds.top, 2f)
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun modeTabsReflowWithoutClippingAt200PercentFontScaleOn320dpEnglish() {
        assertModeTabsReflowCleanlyAt200PercentFontScale()
    }

    @Test
    @Config(qualifiers = "uk-w360dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun modeTabsReflowWithoutClippingAt200PercentFontScaleOn360dpUkrainian() {
        assertModeTabsReflowCleanlyAt200PercentFontScale()
    }

    @Test
    @Config(qualifiers = "uk-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun modeTabsReflowWithoutClippingAt200PercentFontScaleOn320dpUkrainian() {
        assertModeTabsReflowCleanlyAt200PercentFontScale()
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun modeTabsReflowWithoutClippingAt200PercentFontScaleOn320dpGerman() {
        assertModeTabsReflowCleanlyAt200PercentFontScale()
    }

    @Test
    @Config(qualifiers = "w360dp-h411dp")
    fun portraitSplitScreenUsesSingleVerticalScrollContainerAcrossAllThreeModes() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
            }
        }
        composeRule.waitForIdle()

        assertSingleVerticalScrollAcrossAllThreeModes()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun portrait200PercentFontScaleUsesSingleVerticalScrollContainerAcrossAllThreeModes() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")
        RuntimeEnvironment.setFontScale(2f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()

        assertSingleVerticalScrollAcrossAllThreeModes()
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun qrMailtoToggleKeepsSwitchInsideBoundsAt200PercentFontScaleInGerman() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")
        RuntimeEnvironment.setFontScale(2f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    MaskPresentationDialog(
                        email = email,
                        onCopyEmail = { true },
                        onDismiss = {},
                        initialMode = PresentationMode.QR,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val label = string(R.string.presentation_qr_mailto_toggle)
        assertEquals("mailto: einschließen", label)

        val rowNode = composeRule.onNodeWithTag("presentation_qr_mailto_row")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .fetchSemanticsNode()
        val rowBounds = rowNode.boundsInRoot

        val switchBounds = composeRule.onNodeWithTag("presentation_qr_mailto_switch", useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Switch should stay inside toggle Surface horizontal bounds ($switchBounds vs $rowBounds)",
            switchBounds.left >= rowBounds.left - 1f && switchBounds.right <= rowBounds.right + 1f,
        )
        assertTrue(
            "Switch should stay inside toggle Surface vertical bounds ($switchBounds vs $rowBounds)",
            switchBounds.top >= rowBounds.top - 1f && switchBounds.bottom <= rowBounds.bottom + 1f,
        )

        val textNode = composeRule.onNode(
            hasText(label) and hasAnyAncestor(hasTestTag("presentation_qr_mailto_row")),
            useUnmergedTree = true,
        ).fetchSemanticsNode()
        val textBounds = textNode.boundsInRoot
        assertTrue(
            "Label text should not overlap Switch ($textBounds vs $switchBounds)",
            textBounds.right <= switchBounds.left + 1f,
        )
        val layout = textLayoutOf(textNode)
        val details = "size=${layout.size}, paragraphW=${layout.multiParagraph.width}, " +
            "lines=${layout.lineCount}, overflowH=${layout.didOverflowHeight}, " +
            "textBounds=$textBounds, switchBounds=$switchBounds, rowBounds=$rowBounds"
        assertTrue(
            "German mailto label paragraph width should fit within its text bounds ($details)",
            layout.multiParagraph.width <= textBounds.width + 1f,
        )
        assertFalse("German mailto label should not overflow height ($details)", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("German mailto label line $line should not be ellipsized ($details)", layout.isLineEllipsized(line))
        }

        composeRule.onNodeWithTag("presentation_qr_mailto_row").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("presentation_qr_payload")
            .performScrollTo()
            .assert(hasText("mailto:coffee.48@fastmail.com"))
    }

    private fun assertModeTabsReflowCleanlyAt200PercentFontScale() {
        val email = mask("m1", email = "coffee.48@fastmail.com", forDomain = "bluebottlecoffee.com")
        val isTabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        RuntimeEnvironment.setFontScale(2f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    MaskPresentationDialog(email = email, onCopyEmail = { true }, onDismiss = {})
                }
            }
        }
        composeRule.waitForIdle()

        val switcherBounds = composeRule.onNodeWithTag("presentation_mode_switcher")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot

        val tabLabels = listOf(
            string(R.string.presentation_mode_large),
            string(R.string.presentation_mode_phonetic),
            string(R.string.presentation_mode_qr),
        )

        val tabTops = mutableListOf<Float>()
        tabLabels.forEach { label ->
            val tabInteraction = composeRule.onNodeWithText(label)
                .performScrollTo()
                .assertIsDisplayed()
                .assert(isTabRole)
                .assertHeightIsAtLeast(48.dp)
            val tabBounds = tabInteraction.fetchSemanticsNode().boundsInRoot
            tabTops += tabBounds.top
            assertTrue(
                "Tab '$label' should stay inside switcher horizontal bounds ($tabBounds vs $switcherBounds)",
                tabBounds.left >= switcherBounds.left - 1f && tabBounds.right <= switcherBounds.right + 1f,
            )
            assertTrue(
                "Tab '$label' should stay inside switcher vertical bounds ($tabBounds vs $switcherBounds)",
                tabBounds.top >= switcherBounds.top - 1f && tabBounds.bottom <= switcherBounds.bottom + 1f,
            )

            val textNode = composeRule.onNode(
                hasText(label) and hasAnyAncestor(hasTestTag("presentation_mode_switcher")),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            val textBounds = textNode.boundsInRoot
            val layout = textLayoutOf(textNode)
            val lineWidth = layout.getLineRight(0) - layout.getLineLeft(0)
            val details = "size=${layout.size}, lineW=$lineWidth, " +
                "lines=${layout.lineCount}, overflowH=${layout.didOverflowHeight}, " +
                "textBounds=$textBounds, tabBounds=$tabBounds, switcherBounds=$switcherBounds"
            assertEquals("Tab '$label' should not wrap mid-word ($details)", 1, layout.lineCount)
            assertTrue(
                "Tab '$label' text bounds should stay within tab bounds ($details)",
                textBounds.left >= tabBounds.left - 1f && textBounds.right <= tabBounds.right + 1f,
            )
            assertTrue(
                "Tab '$label' rendered line width should fit within text bounds ($details)",
                lineWidth <= textBounds.width + 1f,
            )
            assertFalse("Tab '$label' should not overflow height ($details)", layout.didOverflowHeight)
            assertFalse("Tab '$label' should not be ellipsized ($details)", layout.isLineEllipsized(0))
        }

        // At 200% font scale on narrow viewports, tabs should wrap onto multiple rows.
        assertTrue(
            "Tabs should reflow onto multiple rows at 200% font scale (tops=$tabTops)",
            tabTops.max() > tabTops.min() + 10f,
        )

        // Verify all tabs remain clickable and switch modes cleanly.
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("presentation_phonetic_list").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("presentation_qr_card").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("presentation_large_local").performScrollTo().assertIsDisplayed()
    }

    private fun assertSingleVerticalScrollAcrossAllThreeModes() {
        val verticalScrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

        // LARGE mode: single outer verticalScroll container, slider visible, Copy reachable.
        assertEquals(1, composeRule.onAllNodes(verticalScrollMatcher).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("presentation_font_size_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_copy_email)).performScrollTo().assertIsDisplayed()

        // PHONETIC mode: single outer verticalScroll container (no nested LazyColumn), Copy reachable.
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

    private fun textLayoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(results)
        return results.first()
    }
}
