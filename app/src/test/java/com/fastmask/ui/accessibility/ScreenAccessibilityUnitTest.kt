package com.fastmask.ui.accessibility

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.MaskSort
import com.fastmask.testutil.mask
import com.fastmask.ui.auth.LoginContent
import com.fastmask.ui.auth.LoginUiState
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.components.PresentationMode
import com.fastmask.ui.create.CreateMaskedEmailContent
import com.fastmask.ui.create.CreateMaskedEmailUiState
import com.fastmask.ui.detail.PinButton
import com.fastmask.ui.list.BulkActionBar
import com.fastmask.ui.list.MaskedEmailListContent
import com.fastmask.ui.list.MaskedEmailListUiState
import com.fastmask.ui.list.SortMasksSheetContent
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
class ScreenAccessibilityUnitTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private val isHeadingNode = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val isPoliteLiveRegion =
        SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)

    private fun hasRole(role: Role): SemanticsMatcher =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test
    fun createMoreOptionsToggleAnnouncesCollapsedAndExpandedState() {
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

        val toggle = composeRule.onNodeWithTag("more_options_toggle")
        toggle.performScrollTo()
            .assert(hasStateDescription(string(R.string.state_collapsed)))
            .performClick()
        toggle.assert(hasStateDescription(string(R.string.state_expanded)))
    }

    @Test
    fun loginHowToCardAnnouncesCollapsedAndExpandedState() {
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
                    onBack = {},
                    initiallyExpanded = false,
                )
            }
        }

        val header = composeRule.onNodeWithText(string(R.string.login_instructions_title))
        header.performScrollTo()
            .assert(hasStateDescription(string(R.string.state_collapsed)))
            .performClick()
        header.assert(hasStateDescription(string(R.string.state_expanded)))
    }

    @Test
    fun sortMasksSheetTitleIsAHeading() {
        composeRule.setContent {
            FastMaskTheme {
                SortMasksSheetContent(
                    sort = MaskSort.DEFAULT,
                    onSelectField = {},
                    onSelectDirection = {},
                )
            }
        }

        composeRule.onAllNodes(isHeadingNode and hasText(string(R.string.list_sort_title)))
            .onFirst().assertExists()
    }

    @Test
    fun pinButtonAnnouncesPolitelyAndKeepsStableButtonNode() {
        composeRule.setContent {
            FastMaskTheme {
                var pinned by remember { mutableStateOf(false) }
                PinButton(
                    pinned = pinned,
                    enabled = true,
                    onClick = { pinned = !pinned },
                )
            }
        }

        val pinLabel = string(R.string.action_pin)
        val unpinLabel = string(R.string.action_unpin)

        composeRule.onAllNodes(hasText(pinLabel) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
        val initialButtonId = composeRule.onNodeWithText(pinLabel).fetchSemanticsNode().id

        composeRule.onNodeWithText(pinLabel).performClick()

        composeRule.onAllNodes(hasText(unpinLabel) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
        val updatedButtonId = composeRule.onNodeWithText(unpinLabel).fetchSemanticsNode().id
        assertEquals(initialButtonId, updatedButtonId)
    }

    @Test
    fun bulkActionBarAnnouncesBusyAndOfflineHintPolitely() {
        composeRule.setContent {
            FastMaskTheme {
                BulkActionBar(
                    hasSelection = true,
                    canPin = true,
                    canUnpin = false,
                    canEnable = true,
                    canDisable = true,
                    canArchive = true,
                    isUpdating = true,
                    isOffline = true,
                    onPin = {},
                    onUnpin = {},
                    onEnable = {},
                    onDisable = {},
                    onArchive = {},
                )
            }
        }

        composeRule.onAllNodes(
            hasContentDescription(string(R.string.state_working)) and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
        composeRule.onAllNodes(
            hasTestTag("bulk_offline_hint") and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    fun maskRowSelectionModeExposesCheckboxRoleAndToggleableStateWithoutDuplicates() {
        val checkedPinnedMask = mask("m1")
        val uncheckedMask = mask("m2")
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListContent(
                    uiState = MaskedEmailListUiState(
                        emails = listOf(checkedPinnedMask, uncheckedMask),
                        isSelectionMode = true,
                        selectedIds = setOf("m1"),
                        pinnedIds = setOf("m1"),
                    ),
                )
            }
        }

        val pinnedActiveText = "${string(R.string.filter_pinned)}, ${string(R.string.state_enabled)}"
        val activeText = string(R.string.state_enabled)

        composeRule.onNodeWithText(checkedPinnedMask.email)
            .assert(hasRole(Role.Checkbox) and isOn() and hasText(pinnedActiveText))
        composeRule.onNodeWithText(uncheckedMask.email)
            .assert(hasRole(Role.Checkbox) and isOff() and hasText(activeText))
        composeRule.onAllNodes(hasRole(Role.Checkbox), useUnmergedTree = true)
            .assertCountEquals(2)
    }

    @Test
    fun presentationDialogExposesAccessibleTouchTargetsSliderStateMergedPhoneticRowsAndPoliteQrPayload() {
        val email = mask("m1", email = "b4@fm.co", forDomain = "example.com")

        composeRule.setContent {
            FastMaskTheme {
                MaskPresentationDialog(
                    email = email,
                    onCopyEmail = { true },
                    onDismiss = {},
                )
            }
        }

        // Close button meets 48dp minimum touch target.
        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val closeTouch = composeRule.onNodeWithContentDescription(string(R.string.action_close))
            .fetchSemanticsNode().touchBoundsInRoot
        assertTrue("Close touch width >= 48dp (was ${closeTouch.width / density}dp)", closeTouch.width >= minTouchPx - 1f)
        assertTrue("Close touch height >= 48dp (was ${closeTouch.height / density}dp)", closeTouch.height >= minTouchPx - 1f)

        // Text-size slider announces its label and current sp state; decorative "A" glyphs are hidden.
        composeRule.onNodeWithTag("presentation_font_size_slider")
            .assert(
                hasContentDescription(string(R.string.presentation_text_size)) and
                    hasStateDescription(string(R.string.presentation_text_size_sp, 48)),
            )
        composeRule.onAllNodes(hasText("A")).assertCountEquals(0)

        // Phonetic rows merge character and NATO word into a single merged TalkBack node.
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performClick()
        composeRule.onNode(hasText("b") and hasText("Bravo")).assertExists()
        composeRule.onNode(hasText("4") and hasText("Four")).assertExists()
        composeRule.onNode(hasText("@") and hasText("At")).assertExists()

        // QR payload announces politely for both bare address and mailto: URI, and toggle row >= 48dp.
        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performClick()
        composeRule.onNodeWithTag("presentation_qr_payload")
            .assert(isPoliteLiveRegion and hasText("b4@fm.co"))
        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle))
            .assertHeightIsAtLeast(48.dp)
            .assert(hasRole(Role.Switch) and isOff())
            .performClick()
        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle))
            .assert(hasRole(Role.Switch) and isOn())
        composeRule.onNodeWithTag("presentation_qr_payload")
            .assert(isPoliteLiveRegion and hasText("mailto:b4@fm.co"))
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun presentationDialogCompactLandscapeKeeps48dpTouchTargets() {
        val email = mask("m1", email = "b.4@fm.co", forDomain = "example.com")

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
