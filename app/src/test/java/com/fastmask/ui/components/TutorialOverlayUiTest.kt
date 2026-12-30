package com.fastmask.ui.components

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.adaptive.fastMaskKeyShortcuts
import com.fastmask.ui.list.TutorialTarget
import com.fastmask.ui.list.boundsOnScreen
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class TutorialOverlayUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun localizedSteps(): List<TutorialStep> =
        TutorialTarget.entries.map { target ->
            TutorialStep(
                title = string(target.titleRes),
                description = string(target.bodyRes),
                targetBounds = Rect(Offset(24f, 120f), Size(300f, 120f)),
            )
        }

    @Test
    fun rendersInsideModalDialogAndBackdropHasNoOnClickAction() {
        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = localizedSteps(),
                    visible = true,
                    onComplete = {},
                    onSkip = {},
                )
            }
        }

        composeRule.onNode(isDialog()).assertExists()

        // Only Skip and Next inside the dialog should expose OnClick; the dimmed backdrop must not.
        val clickableNodes = composeRule.onAllNodes(hasClickAction() and hasAnyAncestor(isDialog()))
            .fetchSemanticsNodes()
        assertEquals(
            "Only Skip and Next should be clickable inside the tutorial dialog, found=${clickableNodes.map { it.collectDescendantText() }}",
            2,
            clickableNodes.size,
        )
        val labels = clickableNodes.flatMap { it.collectDescendantText() }.toSet()
        assertTrue("Expected Skip button in clickable nodes: $labels", string(R.string.tutorial_skip) in labels)
        assertTrue("Expected Next button in clickable nodes: $labels", string(R.string.tutorial_next) in labels)
    }

    @Test
    fun everyStepTitleExposesHeadingSemanticsAndPreservesButtonRoles() {
        var completed = false
        val steps = localizedSteps()
        val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = steps,
                    visible = true,
                    onComplete = { completed = true },
                    onSkip = {},
                )
            }
        }

        steps.forEachIndexed { index, step ->
            composeRule.onNodeWithText(step.title, useUnmergedTree = true)
                .assertIsDisplayed()
                .assert(isHeading)
            composeRule.onNodeWithText(string(R.string.tutorial_skip))
                .assertIsDisplayed()
                .assert(isButton)
            val advanceLabel = if (index == steps.lastIndex) {
                string(R.string.tutorial_done)
            } else {
                string(R.string.tutorial_next)
            }
            composeRule.onNodeWithText(advanceLabel)
                .assertIsDisplayed()
                .assert(isButton)
                .performClick()
            composeRule.waitForIdle()
        }

        assertTrue("Expected onComplete to fire after final step", completed)
    }

    @Test
    fun stepContainerLiveRegionScopesToEnteringStepOnlyMidCrossfade() {
        val steps = localizedSteps().take(2)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = steps,
                    visible = true,
                    onComplete = {},
                    onSkip = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(steps[0].title).assertExists()
        composeRule.onNodeWithText(string(R.string.tutorial_next)).performClick()
        composeRule.mainClock.advanceTimeBy(150L)
        composeRule.waitForIdle()

        val incomingTitleNode = composeRule.onNodeWithText(steps[1].title, useUnmergedTree = true)
            .fetchSemanticsNode()
        val liveRegionNode = checkNotNull(incomingTitleNode.nearestAncestorLiveRegionNode()) {
            "Expected polite live region ancestor on entering step"
        }
        assertEquals(LiveRegionMode.Polite, liveRegionNode.config.getOrNull(SemanticsProperties.LiveRegion))

        val announced = liveRegionNode.collectDescendantText()
        assertTrue(announced.any { it.contains(steps[1].title) })
        assertTrue(announced.any { it.contains(steps[1].description) })
        assertFalse(announced.any { it.contains(steps[0].title) })
        assertFalse(announced.any { it.contains(steps[0].description) })

        composeRule.mainClock.autoAdvance = true
    }

    @Test
    @Config(qualifiers = "de-w360dp-h480dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun germanTutorialScrollsAndWrapsButtonsWithoutOverflowAt200PercentFontScaleOnCompactHeight() {
        RuntimeEnvironment.setFontScale(2f)
        var skipped = false
        var completed = false
        val steps = listOf(
            TutorialStep(
                title = string(R.string.tutorial_step_1_title),
                description = string(R.string.tutorial_step_1_body),
                targetBounds = Rect(Offset(16f, 80f), Size(320f, 160f)),
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = steps,
                    visible = true,
                    onComplete = { completed = true },
                    onSkip = { skipped = true },
                )
            }
        }
        composeRule.waitForIdle()

        val scrollNode = composeRule.onNode(hasScrollAction()).assertIsDisplayed()
        val scrollRange = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(
            "Expected German 108-char step 1 body to scroll at 200% font scale on 360dp x 480dp, maxValue=${scrollRange.maxValue()}",
            scrollRange.maxValue() > 0f,
        )
        scrollNode.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        val skipLabel = string(R.string.tutorial_skip)
        val doneLabel = string(R.string.tutorial_done)
        val skipNode = composeRule.onNodeWithText(skipLabel).assertIsDisplayed()
        val doneNode = composeRule.onNodeWithText(doneLabel).assertIsDisplayed()

        // Verify German labels wrap onto two rows and stay within their buttons without clipping at 200% font scale.
        val skipBounds = skipNode.fetchSemanticsNode().boundsInRoot
        val doneBounds = doneNode.fetchSemanticsNode().boundsInRoot
        listOf(skipLabel to skipBounds, doneLabel to doneBounds).forEach { (label, buttonBounds) ->
            val textNode = composeRule.onNode(hasText(label), useUnmergedTree = true).fetchSemanticsNode()
            val textBounds = textNode.boundsInRoot
            val layout = textLayoutOf(textNode)
            val details = "size=${layout.size}, lines=${layout.lineCount}, " +
                "overflowH=${layout.didOverflowHeight}, textBounds=$textBounds, buttonBounds=$buttonBounds"
            assertTrue(
                "$label text should stay within button horizontal bounds ($details)",
                textBounds.left >= buttonBounds.left - 1f && textBounds.right <= buttonBounds.right + 1f,
            )
            assertFalse("$label should not overflow height at 200% font scale ($details)", layout.didOverflowHeight)
            assertFalse("$label should not be ellipsized at 200% font scale ($details)", layout.isLineEllipsized(0))
        }

        assertTrue(
            "Expected Überspringen and Verstanden to wrap onto two rows at 200% font scale on 360dp width (skip=$skipBounds, done=$doneBounds)",
            doneBounds.top >= skipBounds.bottom - 1f,
        )

        skipNode.performClick()
        doneNode.performClick()
        assertTrue(skipped)
        assertTrue(completed)
    }

    @Test
    @Config(qualifiers = "pl-w640dp-h260dp-land")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun polishTutorialScrollsAndKeepsButtonsClickableAt200PercentFontScaleInCompactLandscape() {
        RuntimeEnvironment.setFontScale(2f)
        var skipped = false
        var completed = false
        val steps = listOf(
            TutorialStep(
                title = string(R.string.tutorial_step_1_title),
                description = string(R.string.tutorial_step_1_body),
                targetBounds = Rect(Offset(16f, 40f), Size(280f, 120f)),
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = steps,
                    visible = true,
                    onComplete = { completed = true },
                    onSkip = { skipped = true },
                )
            }
        }
        composeRule.waitForIdle()

        val scrollNode = composeRule.onNode(hasScrollAction()).assertIsDisplayed()
        val scrollRange = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(
            "Expected Polish step 1 body to scroll on compact landscape at 200% font scale, maxValue=${scrollRange.maxValue()}",
            scrollRange.maxValue() > 0f,
        )
        scrollNode.performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        val scrolledOffset = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Expected scroll offset to advance after swipeUp, value=$scrolledOffset", scrolledOffset > 0f)

        val skipLabel = string(R.string.tutorial_skip)
        val doneLabel = string(R.string.tutorial_done)
        composeRule.onNodeWithText(skipLabel).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(doneLabel).assertIsDisplayed().performClick()

        assertTrue(skipped)
        assertTrue(completed)
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp")
    fun twoPaneModalDialogIsolatesBackgroundPanesAndKeyboardShortcuts() {
        var newMaskCount = 0
        var searchCount = 0
        var workspaceEscapeCount = 0
        var tutorialSkipCount = 0
        var showTutorial by mutableStateOf(true)

        composeRule.setContent {
            FastMaskTheme {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .fastMaskKeyShortcuts(
                            onNewMask = { newMaskCount++ },
                            onSearch = { searchCount++ },
                            onEscape = {
                                workspaceEscapeCount++
                                true
                            },
                        )
                        .testTag("two_pane_workspace"),
                ) {
                    Box(modifier = Modifier.weight(1f).testTag("list_pane")) {
                        Button(onClick = {}) { Text("List pane action") }
                        TutorialOverlay(
                            steps = localizedSteps(),
                            visible = showTutorial,
                            onComplete = { showTutorial = false },
                            onSkip = {
                                tutorialSkipCount++
                                showTutorial = false
                            },
                            modifier = Modifier.testTag("tutorial_root"),
                        )
                    }
                    Box(modifier = Modifier.weight(1f).testTag("detail_pane")) {
                        Button(onClick = {}) { Text("Detail pane action") }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Tutorial is hosted in its own OS Dialog window; neither list_pane nor detail_pane live in the dialog.
        composeRule.onNode(isDialog()).assertExists()
        composeRule.onAllNodes(hasText("List pane action") and hasAnyAncestor(isDialog())).assertCountEquals(0)
        composeRule.onAllNodes(hasText("Detail pane action") and hasAnyAncestor(isDialog())).assertCountEquals(0)

        // Production modal root requests focus on launch; Escape and workspace shortcuts must be
        // exercised directly on that production focus target without adding an extra focusable().
        val dialogRoot = composeRule.onNodeWithTag("tutorial_root")
        dialogRoot.assertIsFocused()
        dialogRoot.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.N) } }
        dialogRoot.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
        dialogRoot.performKeyInput { pressKey(Key.Slash) }
        composeRule.waitForIdle()

        assertEquals(0, newMaskCount)
        assertEquals(0, searchCount)

        // Escape dismisses the tutorial cleanly without falling through to the background workspace.
        dialogRoot.performKeyInput { pressKey(Key.Escape) }
        composeRule.waitForIdle()

        assertEquals(1, tutorialSkipCount)
        assertEquals(0, workspaceEscapeCount)
        composeRule.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun stepIndexResetsOnHideThenShowCycle() {
        val steps = localizedSteps().take(2)
        var visible by mutableStateOf(true)

        composeRule.setContent {
            FastMaskTheme {
                TutorialOverlay(
                    steps = steps,
                    visible = visible,
                    onComplete = {},
                    onSkip = { visible = false },
                )
            }
        }

        composeRule.onNodeWithText(steps[0].title).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.tutorial_next)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(steps[1].title).assertIsDisplayed()

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()

        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(steps[0].title).assertIsDisplayed()
    }

    @Test
    fun toDialogLocalBoundsTranslatesScreenCoordinatesByDialogOrigin() {
        val screenBounds = Rect(left = 120f, top = 340f, right = 520f, bottom = 460f)
        val dialogOrigin = Offset(x = 20f, y = 100f)

        val local = toDialogLocalBounds(screenBounds, dialogOrigin)

        assertEquals(Rect(left = 100f, top = 240f, right = 500f, bottom = 360f), local)
        assertNull(toDialogLocalBounds(null, dialogOrigin))
        assertNull(toDialogLocalBounds(screenBounds, Offset.Unspecified))
    }

    @Test
    fun boundsOnScreenGuardsDetachedAndUnspecifiedLocalToScreenOffsets() {
        val detached = FakeLayoutCoordinates(
            isAttached = false,
            size = IntSize(200, 80),
            localToScreenFn = { it + Offset(10f, 20f) },
        )
        assertNull(detached.boundsOnScreen())

        val unspecifiedTopLeft = FakeLayoutCoordinates(
            isAttached = true,
            size = IntSize(200, 80),
            localToScreenFn = { relative ->
                if (relative == Offset.Zero) Offset.Unspecified else relative + Offset(10f, 20f)
            },
        )
        assertNull(unspecifiedTopLeft.boundsOnScreen())

        val unspecifiedBottomRight = FakeLayoutCoordinates(
            isAttached = true,
            size = IntSize(200, 80),
            localToScreenFn = { relative ->
                if (relative == Offset.Zero) Offset(10f, 20f) else Offset.Unspecified
            },
        )
        assertNull(unspecifiedBottomRight.boundsOnScreen())

        val valid = FakeLayoutCoordinates(
            isAttached = true,
            size = IntSize(200, 80),
            localToScreenFn = { relative -> Offset(50f, 120f) + relative },
        )
        assertEquals(Rect(left = 50f, top = 120f, right = 250f, bottom = 200f), valid.boundsOnScreen())
    }

    @Test
    fun screenToDialogSpotlightOffsetsAlignTargetBoundsAndTooltipPlacement() {
        var topTargetScreenBounds by mutableStateOf<Rect?>(null)
        var bottomTargetScreenBounds by mutableStateOf<Rect?>(null)
        var hostScreenOrigin by mutableStateOf(Offset.Zero)
        var dialogScreenOrigin by mutableStateOf(Offset.Zero)
        var dialogHeightPx by mutableStateOf(0f)

        val topStepTitle = string(R.string.tutorial_step_3_title)
        val bottomStepTitle = string(R.string.tutorial_step_5_title)

        composeRule.setContent {
            FastMaskTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("spotlight_host")
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                hostScreenOrigin = coords.positionOnScreen()
                            }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .offset(x = 24.dp, y = 48.dp)
                            .size(width = 200.dp, height = 56.dp)
                            .onGloballyPositioned { coords ->
                                topTargetScreenBounds = coords.boundsOnScreen()
                            },
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (-16).dp, y = (-24).dp)
                            .size(width = 96.dp, height = 56.dp)
                            .onGloballyPositioned { coords ->
                                bottomTargetScreenBounds = coords.boundsOnScreen()
                            },
                    )

                    val steps = listOf(
                        TutorialStep(
                            title = topStepTitle,
                            description = string(R.string.tutorial_step_3_body),
                            targetBounds = topTargetScreenBounds,
                        ),
                        TutorialStep(
                            title = bottomStepTitle,
                            description = string(R.string.tutorial_step_5_body),
                            targetBounds = bottomTargetScreenBounds,
                        ),
                    )
                    TutorialOverlay(
                        steps = steps,
                        visible = topTargetScreenBounds != null && bottomTargetScreenBounds != null,
                        onComplete = {},
                        onSkip = {},
                        modifier = Modifier
                            .testTag("tutorial_root")
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached) {
                                    dialogScreenOrigin = coords.positionOnScreen()
                                    dialogHeightPx = coords.size.height.toFloat()
                                }
                            },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val density = composeRule.density
        val recordedTop = checkNotNull(topTargetScreenBounds) { "Expected top target screen bounds" }
        val recordedBottom = checkNotNull(bottomTargetScreenBounds) { "Expected bottom target screen bounds" }
        assertTrue("Expected positive dialog height, got $dialogHeightPx", dialogHeightPx > 0f)

        val localTop = checkNotNull(toDialogLocalBounds(recordedTop, dialogScreenOrigin))
        val localBottom = checkNotNull(toDialogLocalBounds(recordedBottom, dialogScreenOrigin))
        val windowDelta = hostScreenOrigin - dialogScreenOrigin
        val hostSize = composeRule.onNodeWithTag("spotlight_host").fetchSemanticsNode().size

        with(density) {
            assertEquals(24.dp.toPx() + windowDelta.x, localTop.left, 1f)
            assertEquals(48.dp.toPx() + windowDelta.y, localTop.top, 1f)
            assertEquals(200.dp.toPx(), localTop.width, 1f)
            assertEquals(56.dp.toPx(), localTop.height, 1f)

            assertEquals(hostSize.width - 16.dp.toPx() - 96.dp.toPx() + windowDelta.x, localBottom.left, 1f)
            assertEquals(hostSize.height - 24.dp.toPx() - 56.dp.toPx() + windowDelta.y, localBottom.top, 1f)
            assertEquals(96.dp.toPx(), localBottom.width, 1f)
            assertEquals(56.dp.toPx(), localBottom.height, 1f)
        }

        // Step 1 targets an upper-half element -> tooltip sits in the bottom half.
        val topStepTitleBounds = composeRule.onNodeWithText(topStepTitle, useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected tooltip for upper target to sit in lower half of dialog (titleBounds=$topStepTitleBounds, h=$dialogHeightPx)",
            topStepTitleBounds.center.y > dialogHeightPx * 0.5f,
        )

        // Step 2 targets a compact lower-half element -> tooltip flips to the top half.
        composeRule.onNodeWithText(string(R.string.tutorial_next)).performClick()
        composeRule.waitForIdle()
        val bottomStepTitleBounds = composeRule.onNodeWithText(bottomStepTitle, useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Expected tooltip for lower target to flip to upper half of dialog (titleBounds=$bottomStepTitleBounds, h=$dialogHeightPx)",
            bottomStepTitleBounds.center.y < dialogHeightPx * 0.5f,
        )
    }

    private class FakeLayoutCoordinates(
        override val isAttached: Boolean,
        override val size: IntSize,
        private val localToScreenFn: (Offset) -> Offset,
    ) : LayoutCoordinates {
        override val providedAlignmentLines: Set<AlignmentLine> = emptySet()
        override val parentLayoutCoordinates: LayoutCoordinates? = null
        override val parentCoordinates: LayoutCoordinates? = null
        override fun get(alignmentLine: AlignmentLine): Int = AlignmentLine.Unspecified
        override fun windowToLocal(relativeToWindow: Offset): Offset = Offset.Zero
        override fun localToWindow(relativeToLocal: Offset): Offset = relativeToLocal
        override fun localToRoot(relativeToLocal: Offset): Offset = relativeToLocal
        override fun localToScreen(relativeToLocal: Offset): Offset = localToScreenFn(relativeToLocal)
        override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset): Offset = Offset.Zero
        override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean): Rect = Rect.Zero
    }

    private fun SemanticsNode.nearestAncestorLiveRegionNode(): SemanticsNode? {
        var node: SemanticsNode? = this
        while (node != null) {
            if (node.config.getOrNull(SemanticsProperties.LiveRegion) != null) return node
            node = node.parent
        }
        return null
    }

    private fun SemanticsNode.collectDescendantText(): List<String> {
        val texts = mutableListOf<String>()
        config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
        children.forEach { texts += it.collectDescendantText() }
        return texts
    }

    private fun textLayoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(results)
        return results.first()
    }
}
