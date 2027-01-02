package com.fastmask.ui.accessibility

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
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
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.hygiene.MaskHygieneAnalyzer
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.testutil.mask
import com.fastmask.ui.auth.LoginContent
import com.fastmask.ui.auth.LoginUiState
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.components.PresentationMode
import com.fastmask.ui.create.CreateMaskedEmailContent
import com.fastmask.ui.create.CreateMaskedEmailUiState
import com.fastmask.ui.detail.MaskedEmailDetailContent
import com.fastmask.ui.detail.MaskedEmailDetailUiState
import com.fastmask.ui.detail.RotateMaskSheetContent
import com.fastmask.ui.detail.RotateMaskUiState
import com.fastmask.ui.list.BulkActionBar
import com.fastmask.ui.list.MaskHygieneSheetContent
import com.fastmask.ui.list.MaskedEmailListContent
import com.fastmask.ui.list.MaskedEmailListUiState
import com.fastmask.ui.list.SortMasksSheetContent
import com.fastmask.ui.pro.ProContent
import com.fastmask.ui.pro.ProUiState
import com.fastmask.ui.pro.ProductState
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
        val email = mask("m1", state = EmailState.ENABLED)
        composeRule.setContent {
            FastMaskTheme {
                var pinned by remember { mutableStateOf(false) }
                MaskedEmailDetailContent(
                    uiState = MaskedEmailDetailUiState(
                        email = email,
                        isPinned = pinned,
                    ),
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
                    onTogglePin = { pinned = !pinned },
                )
            }
        }

        val pinLabel = string(R.string.action_pin)
        val unpinLabel = string(R.string.action_unpin)
        val pinnedStateLabel = string(R.string.filter_pinned)

        val initialButton = composeRule.onNode(hasContentDescription(pinLabel) and isPoliteLiveRegion)
        initialButton.assertExists()
        val initialButtonId = initialButton.fetchSemanticsNode().id

        composeRule.onNodeWithContentDescription(pinLabel).performClick()

        val updatedButton = composeRule.onNode(
            hasContentDescription(unpinLabel) and
                isPoliteLiveRegion and
                hasStateDescription(pinnedStateLabel),
        )
        updatedButton.assertExists()
        val updatedButtonId = updatedButton.fetchSemanticsNode().id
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

    @Test
    fun watchCaptionsMeetMinimumTouchTargetHeightAndButtonRole() {
        val email = mask("m1", state = EmailState.ENABLED)
        var uiState by mutableStateOf(
            MaskedEmailDetailUiState(
                email = email,
                isWatched = true,
                canPostWatchAlerts = false,
            ),
        )
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailContent(
                    uiState = uiState,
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

        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density

        val pausedCaption = composeRule.onNodeWithText(string(R.string.watch_detail_notifications_paused_caption))
        pausedCaption.performScrollTo()
            .assert(hasRole(Role.Button))
        val pausedTouch = pausedCaption.fetchSemanticsNode().touchBoundsInRoot
        assertTrue(
            "Paused watch caption touch height >= 48dp (was ${pausedTouch.height / density}dp)",
            pausedTouch.height >= minTouchPx - 1f,
        )

        composeRule.runOnIdle {
            uiState = uiState.copy(canPostWatchAlerts = true)
        }
        composeRule.waitForIdle()

        val cadenceText = string(
            R.string.watch_detail_cadence_caption,
            string(R.string.watch_interval_15m_short),
        )
        val cadenceCaption = composeRule.onNodeWithText(cadenceText)
        cadenceCaption.performScrollTo()
            .assert(hasRole(Role.Button))
        val cadenceTouch = cadenceCaption.fetchSemanticsNode().touchBoundsInRoot
        assertTrue(
            "Cadence watch caption touch height >= 48dp (was ${cadenceTouch.height / density}dp)",
            cadenceTouch.height >= minTouchPx - 1f,
        )

        composeRule.runOnIdle {
            uiState = uiState.copy(isDemo = true, isWatched = false)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_watch))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithText(string(R.string.watch_detail_demo_caption))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun hygieneMaskRowExposesSingleCheckboxRoleAndDistinctDuplicateDomainLabels() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val dup1 = mask(
            id = "dup1",
            email = "shop1@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "https://shop.com",
            createdAt = now.minusSeconds(5 * 86_400L),
        )
        val dup2 = mask(
            id = "dup2",
            email = "shop2@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "http://shop.com",
            createdAt = now.minusSeconds(6 * 86_400L),
        )
        val report = MaskHygieneAnalyzer.analyze(listOf(dup1, dup2), now)

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = false,
                    isOffline = false,
                    selectedBucket = MaskHygieneBucket.DUPLICATE_DOMAINS,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_checkbox_dup1").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_checkbox_dup1")
            .assert(hasRole(Role.Checkbox) and isOn())
        composeRule.onNodeWithTag("hygiene_checkbox_dup2")
            .assert(hasRole(Role.Checkbox) and isOff())
        composeRule.onAllNodes(
            hasRole(Role.Checkbox) and hasAnyAncestor(hasTestTag("hygiene_mask_list")),
            useUnmergedTree = true,
        ).assertCountEquals(2)

        val row1 = composeRule.onNodeWithTag("hygiene_row_dup1")
            .assert(hasRole(Role.Button) and hasContentDescription("shop1@fastmail.com", substring = true))
            .fetchSemanticsNode()
        val row2 = composeRule.onNodeWithTag("hygiene_row_dup2")
            .assert(hasRole(Role.Button) and hasContentDescription("shop2@fastmail.com", substring = true))
            .fetchSemanticsNode()

        val label1 = row1.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        val label2 = row2.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        assertNotEquals("Duplicate domain rows must expose distinct accessible labels", label1, label2)
    }

    @Test
    fun hygieneSheetAnnouncesSelectionCountBusyProgressAndOfflineHintPolitely() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val pending = mask(
            id = "p1",
            email = "pending@fastmail.com",
            state = EmailState.PENDING,
            forDomain = "example.com",
            createdAt = now.minusSeconds(10 * 86_400L),
        )
        val report = MaskHygieneAnalyzer.analyze(listOf(pending), now)
        var isUpdating by mutableStateOf(false)

        composeRule.setContent {
            FastMaskTheme {
                MaskHygieneSheetContent(
                    report = report,
                    isBulkUpdating = isUpdating,
                    isOffline = true,
                    selectedBucket = MaskHygieneBucket.PENDING,
                    onOpenMask = {},
                    onBulkDisable = {},
                    onBulkArchive = {},
                    onClose = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.runOnIdle { isUpdating = true }
        composeRule.waitForIdle()

        val selectionCountText = ApplicationProvider.getApplicationContext<Context>().resources
            .getQuantityString(R.plurals.list_selection_count, 1, 1)
        composeRule.onAllNodes(hasText(selectionCountText) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
        composeRule.onAllNodes(
            hasTestTag("hygiene_bulk_progress") and
                hasContentDescription(string(R.string.state_working)) and
                isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
        composeRule.onAllNodes(
            hasTestTag("hygiene_offline_hint") and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun hygieneBulkFooterLabelsDoNotOverflowAt200PercentFontScaleOn360dpViewport() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val pending = mask(
            id = "p1",
            email = "pending@fastmail.com",
            state = EmailState.PENDING,
            forDomain = "example.com",
            createdAt = now.minusSeconds(10 * 86_400L),
            lastMessageAt = null,
        )
        val report = MaskHygieneAnalyzer.analyze(listOf(pending), now)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    MaskHygieneSheetContent(
                        report = report,
                        isBulkUpdating = false,
                        isOffline = false,
                        selectedBucket = MaskHygieneBucket.PENDING,
                        onOpenMask = {},
                        onBulkDisable = {},
                        onBulkArchive = {},
                        onBulkDelete = {},
                        onClose = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hygiene_checkbox_p1").performClick()
        composeRule.waitForIdle()

        val footerBounds = composeRule.onNodeWithTag("hygiene_bulk_bar")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot

        val expectedActions = listOf(
            "hygiene_bulk_disable" to string(R.string.list_bulk_disable),
            "hygiene_bulk_archive" to string(R.string.email_detail_delete_confirm),
            "hygiene_bulk_delete" to string(R.string.list_bulk_delete),
        )
        expectedActions.forEach { (tag, label) ->
            val actionBounds = composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue(
                "$tag should stay within footer horizontal bounds ($actionBounds vs $footerBounds)",
                actionBounds.left >= footerBounds.left - 1f && actionBounds.right <= footerBounds.right + 1f,
            )
            val textNode = composeRule.onNode(
                hasText(label) and hasAnyAncestor(hasTestTag(tag)),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            val layout = textLayoutOf(textNode)
            val details = "size=${layout.size}, lines=${layout.lineCount}, " +
                "overflowW=${layout.didOverflowWidth}, overflowH=${layout.didOverflowHeight}, " +
                "actionBounds=$actionBounds, footerBounds=$footerBounds"
            assertFalse("$label should not visually overflow at 200% font scale ($details)", layout.hasVisualOverflow)
            assertFalse("$label should not overflow width at 200% font scale ($details)", layout.didOverflowWidth)
            assertFalse("$label should not overflow height at 200% font scale ($details)", layout.didOverflowHeight)
        }
    }

    @Test
    fun detailLoadingStateAnnouncesWorkingPolitely() {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailContent(
                    uiState = MaskedEmailDetailUiState(
                        isLoading = true,
                        email = null,
                    ),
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

        composeRule.onAllNodes(
            hasContentDescription(string(R.string.state_working)) and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    fun proLoadingStateAnnouncesWorkingPolitely() {
        composeRule.setContent {
            FastMaskTheme {
                ProContent(
                    state = ProUiState(productState = ProductState.LOADING),
                    snackbarHostState = remember { SnackbarHostState() },
                    celebrate = false,
                    onClose = {},
                    onBuy = {},
                    onRetry = {},
                    onRestore = {},
                    onOpenLink = {},
                )
            }
        }

        composeRule.onAllNodes(
            hasContentDescription(string(R.string.state_working)) and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    fun rotateMaskSheetTitleIsAHeading() {
        composeRule.setContent {
            FastMaskTheme {
                RotateMaskSheetContent(
                    email = mask("m1", email = "rotate@fastmail.com", forDomain = "example.com"),
                    rotationState = RotateMaskUiState(isOpen = true),
                    onSelectMode = {},
                    onConfirm = {},
                    onDismiss = {},
                    onDismissError = {},
                    onReauthenticate = {},
                )
            }
        }

        composeRule.onAllNodes(
            isHeadingNode and hasText(string(R.string.email_detail_rotate_title)),
        ).onFirst().assertExists()

        val cancelBounds = composeRule.onNode(
            hasText(string(R.string.action_cancel)) and hasRole(Role.Button),
        ).performScrollTo().assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        val confirmBounds = composeRule.onNode(
            hasText(string(R.string.email_detail_rotate_confirm)) and hasRole(Role.Button),
        ).assertHeightIsAtLeast(48.dp).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Action buttons should stay side-by-side at default font scale " +
                "(cancel=$cancelBounds, confirm=$confirmBounds)",
            confirmBounds.left >= cancelBounds.right - 1f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun rotateMaskSheetActionButtonsStackWithoutOverflowAt200PercentFontScaleOn360dpViewport() {
        var dismissClicks = 0
        var confirmClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    RotateMaskSheetContent(
                        email = mask("m1", email = "rotate@fastmail.com", forDomain = "example.com"),
                        rotationState = RotateMaskUiState(isOpen = true),
                        onSelectMode = {},
                        onConfirm = { confirmClicks++ },
                        onDismiss = { dismissClicks++ },
                        onDismissError = {},
                        onReauthenticate = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val cancelLabel = string(R.string.action_cancel)
        val confirmLabel = string(R.string.email_detail_rotate_confirm)

        val cancelMatcher = hasText(cancelLabel) and hasRole(Role.Button)
        val confirmMatcher = hasText(confirmLabel) and hasRole(Role.Button)

        val confirmNode = composeRule.onNode(confirmMatcher).performScrollTo()
        confirmNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val cancelNode = composeRule.onNode(cancelMatcher)
        cancelNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val cancelBounds = cancelNode.fetchSemanticsNode().boundsInRoot
        val confirmBounds = confirmNode.fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Action buttons should stack vertically at 200% font scale " +
                "(cancel=$cancelBounds, confirm=$confirmBounds)",
            confirmBounds.top >= cancelBounds.bottom - 1f,
        )

        listOf(
            cancelLabel to cancelBounds,
            confirmLabel to confirmBounds,
        ).forEach { (label, buttonBounds) ->
            val textNode = composeRule.onNode(
                hasText(label) and hasAnyAncestor(hasRole(Role.Button)),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            val textBounds = textNode.boundsInRoot
            val layout = textLayoutOf(textNode)
            val details = "size=${layout.size}, paragraphW=${layout.multiParagraph.width}, " +
                "lines=${layout.lineCount}, overflowH=${layout.didOverflowHeight}, " +
                "textBounds=$textBounds, buttonBounds=$buttonBounds"
            assertTrue(
                "$label text should stay within button horizontal bounds ($details)",
                textBounds.left >= buttonBounds.left - 1f && textBounds.right <= buttonBounds.right + 1f,
            )
            assertTrue(
                "$label paragraph width should fit within button width ($details)",
                layout.multiParagraph.width <= buttonBounds.width,
            )
            assertFalse("$label should not overflow height at 200% font scale ($details)", layout.didOverflowHeight)
            assertFalse("$label should not be ellipsized at 200% font scale ($details)", layout.isLineEllipsized(0))
            assertEquals("$label should fit cleanly on one line when stacked ($details)", 1, layout.lineCount)
        }

        composeRule.onNode(cancelMatcher).performScrollTo().performClick()
        composeRule.onNode(confirmMatcher).performScrollTo().performClick()
        assertEquals(1, dismissClicks)
        assertEquals(1, confirmClicks)
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun watchAndRotateActionsStackWithoutClippingAt200PercentFontScaleOnNarrowGermanPane() {
        assertWatchAndRotateNarrowGermanRendering(fontScale = 2f)
    }

    @Test
    @Config(qualifiers = "de-w320dp-h640dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun watchAndRotateActionsStackWithoutClippingOnNarrow320dpGermanPaneAtDefaultFontScale() {
        assertWatchAndRotateNarrowGermanRendering(fontScale = 1f)
    }

    private fun assertWatchAndRotateNarrowGermanRendering(fontScale: Float) {
        var watchClicks = 0
        var rotateClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                FastMaskTheme {
                    MaskedEmailDetailContent(
                        uiState = MaskedEmailDetailUiState(
                            isLoading = false,
                            email = mask(
                                id = "m1",
                                email = "narrow@fastmail.com",
                                forDomain = "example.com",
                                state = EmailState.ENABLED,
                            ),
                            editedForDomain = "example.com",
                            isWatched = true,
                        ),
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
                        onToggleWatch = { watchClicks++ },
                        onRotateClick = { rotateClicks++ },
                        onSaveChanges = {},
                        onCancelEdits = {},
                        onCopyEmail = { true },
                        onArchiveClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val watchLabel = string(R.string.action_stop_watching)
        val rotateLabel = string(R.string.action_rotate_mask)
        val watchMatcher = hasText(watchLabel) and hasRole(Role.Button)
        val rotateMatcher = hasText(rotateLabel) and hasRole(Role.Button)

        val watchNode = composeRule.onNode(watchMatcher).performScrollTo()
        watchNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val rotateNode = composeRule.onNode(rotateMatcher).performScrollTo()
        rotateNode.assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val watchSemantics = watchNode.fetchSemanticsNode()
        val rotateSemantics = rotateNode.fetchSemanticsNode()
        val watchBounds = watchSemantics.boundsInRoot
        val rotateBounds = rotateSemantics.boundsInRoot

        assertTrue(
            "Watch touch target should be >= 48dp (${watchSemantics.touchBoundsInRoot})",
            watchSemantics.touchBoundsInRoot.height >= minTouchPx - 1f &&
                watchSemantics.touchBoundsInRoot.width >= minTouchPx - 1f,
        )
        assertTrue(
            "Rotate touch target should be >= 48dp (${rotateSemantics.touchBoundsInRoot})",
            rotateSemantics.touchBoundsInRoot.height >= minTouchPx - 1f &&
                rotateSemantics.touchBoundsInRoot.width >= minTouchPx - 1f,
        )
        assertTrue(
            "Watch and Rotate should stack vertically on narrow German pane at ${fontScale}x " +
                "(watch=$watchBounds, rotate=$rotateBounds)",
            rotateBounds.top >= watchBounds.bottom - 1f,
        )
        assertTrue(
            "Stacked Watch and Rotate buttons should share full width " +
                "(watch=$watchBounds, rotate=$rotateBounds)",
            kotlin.math.abs(watchBounds.width - rotateBounds.width) < 2f,
        )

        listOf(
            watchLabel to watchBounds,
            rotateLabel to rotateBounds,
        ).forEach { (label, buttonBounds) ->
            val textNode = composeRule.onNode(
                hasText(label) and hasAnyAncestor(hasRole(Role.Button)),
                useUnmergedTree = true,
            ).fetchSemanticsNode()
            val textBounds = textNode.boundsInRoot
            val layout = textLayoutOf(textNode)
            val maxLineWidth = (0 until layout.lineCount)
                .maxOf { line -> layout.getLineRight(line) - layout.getLineLeft(line) }
            val anyEllipsized = (0 until layout.lineCount).any { line -> layout.isLineEllipsized(line) }
            val details = "fontScale=$fontScale, size=${layout.size}, lines=${layout.lineCount}, " +
                "maxLineW=$maxLineWidth, overflowH=${layout.didOverflowHeight}, " +
                "visualOverflow=${layout.hasVisualOverflow}, ellipsized=$anyEllipsized, " +
                "textBounds=$textBounds, buttonBounds=$buttonBounds"
            assertTrue(
                "$label text should stay within button horizontal bounds ($details)",
                textBounds.left >= buttonBounds.left - 1f && textBounds.right <= buttonBounds.right + 1f,
            )
            assertTrue(
                "$label rendered line width should fit within text layout width ($details)",
                maxLineWidth <= layout.size.width + 0.5f,
            )
            assertTrue(
                "$label rendered line width should fit within button width ($details)",
                maxLineWidth <= buttonBounds.width,
            )
            assertFalse("$label should not overflow height ($details)", layout.didOverflowHeight)
            assertFalse("$label should not be ellipsized ($details)", anyEllipsized)
        }

        composeRule.onNode(watchMatcher).performScrollTo().performClick()
        composeRule.onNode(rotateMatcher).performScrollTo().performClick()
        assertEquals(1, watchClicks)
        assertEquals(1, rotateClicks)
    }

    private fun textLayoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(results)
        return results.first()
    }
}
