package com.fastmask.ui.components.expressive

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import androidx.window.testing.layout.FoldingFeature
import androidx.window.testing.layout.WindowLayoutInfoPublisherRule
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.adaptive.currentFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ExpressiveModalBottomSheetUiTest {

    private val publisherRule = WindowLayoutInfoPublisherRule()
    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testRule: TestRule = RuleChain.outerRule(publisherRule).around(composeRule)

    @Test
    fun programmaticHideKeepsSheetMountedDuringAnimationThenCallsOnHidden() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = { dismissCalls++ },
                    onHidden = { hiddenCalls++ },
                ) {
                    Text(
                        text = "Sheet body",
                        modifier = Modifier.testTag("sheet_body"),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { visible = false }
            composeRule.mainClock.advanceTimeByFrame()

            // Still mounted mid-hide animation; onHidden has not fired yet.
            composeRule.onNodeWithTag("sheet_body").assertExists()
            assertEquals(0, hiddenCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
            assertEquals(0, dismissCalls)
            assertEquals(1, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun requestDismissAnimatesHideBeforeInvokingOnDismissAndGuardsDoubleTap() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = {
                        dismissCalls++
                        visible = false
                    },
                    onHidden = { hiddenCalls++ },
                ) {
                    val dismissSheet = requestDismiss
                    Column {
                        Text("Sheet body", modifier = Modifier.testTag("sheet_body"))
                        Button(
                            onClick = dismissSheet,
                            modifier = Modifier.testTag("sheet_close"),
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_close").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide: dismiss callback has not fired yet; second tap is ignored.
            assertEquals(0, dismissCalls)
            assertEquals(0, hiddenCalls)
            composeRule.onNodeWithTag("sheet_close").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
            assertEquals(1, dismissCalls)
            assertEquals(1, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun midExitReopenCancelsHideAndKeepsSheetOpenWithoutCallingOnHidden() {
        var visible by mutableStateOf(true)
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = { visible = false },
                    onHidden = { hiddenCalls++ },
                ) {
                    Text("Reopenable sheet", modifier = Modifier.testTag("sheet_body"))
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { visible = false }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()

            // Reopen mid-hide.
            composeRule.runOnIdle { visible = true }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()
            assertEquals(0, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun busyGuardBlocksRequestDismissAndAllowsProgrammaticCloseAfterClearing() {
        var visible by mutableStateOf(true)
        var busy by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    dismissEnabled = !busy,
                    onDismissRequest = {
                        dismissCalls++
                        visible = false
                    },
                    onHidden = { hiddenCalls++ },
                ) {
                    val dismissSheet = requestDismiss
                    Column {
                        Text("Busy sheet", modifier = Modifier.testTag("sheet_body"))
                        Button(
                            onClick = dismissSheet,
                            modifier = Modifier.testTag("sheet_close"),
                        ) {
                            Text("Cancel")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // While busy, requestDismiss is blocked.
        composeRule.onNodeWithTag("sheet_close").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()
        assertEquals(0, dismissCalls)
        assertEquals(0, hiddenCalls)

        // Clearing busy and closing programmatically hides cleanly.
        composeRule.runOnIdle {
            busy = false
            visible = false
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
        assertEquals(0, dismissCalls)
        assertEquals(1, hiddenCalls)
    }

    @Test
    fun reducedMotionSettlesImmediatelyAndSupportsReopen() {
        var visible by mutableStateOf(true)
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    ExpressiveModalBottomSheet(
                        visible = visible,
                        onDismissRequest = { visible = false },
                        onHidden = { hiddenCalls++ },
                    ) {
                        Text("Reduced motion sheet", modifier = Modifier.testTag("sheet_body"))
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
        assertEquals(1, hiddenCalls)

        // Reopen cleanly after reduced-motion settlement.
        composeRule.runOnIdle { visible = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()
        assertEquals(1, hiddenCalls)
    }

    @Test
    fun nullableDataOverloadRetainsLastNonNullSnapshotDuringExit() {
        var payload by mutableStateOf<String?>("old@fastmail.com")
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    data = payload,
                    onDismissRequest = { payload = null },
                    onHidden = { hiddenCalls++ },
                ) { address ->
                    Text(text = address)
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("old@fastmail.com").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { payload = null }
            composeRule.mainClock.advanceTimeByFrame()

            // Last non-null content stays rendered while sliding out.
            composeRule.onNodeWithText("old@fastmail.com").assertExists()
            assertEquals(0, hiddenCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText("old@fastmail.com").assertDoesNotExist()
            assertEquals(1, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun outgoingControlsDisableAndIgnoreTapsDuringHideAndRestoreOnReopen() {
        var visible by mutableStateOf(true)
        var actionCalls = 0
        var dismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = {
                        dismissCalls++
                        visible = false
                    },
                ) {
                    val sheetScope = this
                    val dismissSheet = requestDismiss
                    val active = isActive
                    Column {
                        Button(
                            onClick = dismissSheet,
                            enabled = active,
                            modifier = Modifier.testTag("sheet_cancel"),
                        ) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { if (sheetScope.isActive) actionCalls++ },
                            enabled = active,
                            modifier = Modifier.testTag("sheet_action"),
                        ) {
                            Text("Confirm")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_action").assertIsEnabled()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_cancel").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide after Cancel: controls are disabled and stale clicks do not fire.
            composeRule.onNodeWithTag("sheet_action").assertIsNotEnabled()
            composeRule.onNodeWithTag("sheet_action").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals(0, actionCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()
            assertEquals(0, actionCalls)
            assertEquals(1, dismissCalls)

            // Reopen and verify programmatic hide -> mid-exit reopen restores active ownership.
            composeRule.runOnIdle { visible = true }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("sheet_action").assertIsEnabled()

            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle { visible = false }
            composeRule.mainClock.advanceTimeByFrame()

            // Even on the first frame before the dialog subcomposition settles, live isActive blocks clicks.
            composeRule.onNodeWithTag("sheet_action").performClick()
            assertEquals(0, actionCalls)

            // Next frame: dialog subcomposition has updated and the control is also semantically disabled.
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.onNodeWithTag("sheet_action").assertIsNotEnabled()
            composeRule.onNodeWithTag("sheet_action").performClick()
            assertEquals(0, actionCalls)

            composeRule.runOnIdle { visible = true }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_action").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            assertEquals(1, actionCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun requestDismissAndRunFiresOnceAfterHideCompletesAndGuardsDoubleTap() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0
        val events = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = {
                        dismissCalls++
                        events += "dismiss"
                        visible = false
                    },
                    onHidden = {
                        hiddenCalls++
                        events += "hidden"
                    },
                ) {
                    val sheetScope = this
                    Column {
                        Text("Action sheet", modifier = Modifier.testTag("sheet_body"))
                        Button(
                            onClick = {
                                sheetScope.requestDismissAndRun {
                                    events += "post_dismiss_action"
                                }
                            },
                            modifier = Modifier.testTag("sheet_handoff"),
                        ) {
                            Text("Handoff")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_handoff").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide: sheet is still mounted, post-dismiss action has not run yet, and second tap is ignored.
            composeRule.onNodeWithTag("sheet_body").assertExists()
            assertEquals(emptyList<String>(), events)
            composeRule.onNodeWithTag("sheet_handoff").performClick()
            composeRule.mainClock.advanceTimeByFrame()
            assertEquals(emptyList<String>(), events)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
            assertEquals(1, dismissCalls)
            assertEquals(1, hiddenCalls)
            assertEquals(listOf("dismiss", "hidden", "post_dismiss_action"), events)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun requestDismissAndRunDoesNotFireIfSheetReopensMidExit() {
        var visible by mutableStateOf(true)
        var hiddenCalls = 0
        var postDismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = { visible = false },
                    onHidden = { hiddenCalls++ },
                ) {
                    val sheetScope = this
                    Column {
                        Text("Reopenable action sheet", modifier = Modifier.testTag("sheet_body"))
                        Button(
                            onClick = { sheetScope.requestDismissAndRun { postDismissCalls++ } },
                            modifier = Modifier.testTag("sheet_handoff"),
                        ) {
                            Text("Handoff")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_handoff").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Simulate parent toggling visible false -> true mid-exit to reopen the sheet.
            composeRule.runOnIdle { visible = false }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.runOnIdle { visible = true }

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()
            assertEquals(0, hiddenCalls)
            assertEquals(0, postDismissCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun requestDismissAndRunDoesNotFireWhenClosedViaBackPress() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0
        var postDismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                ExpressiveModalBottomSheet(
                    visible = visible,
                    onDismissRequest = {
                        dismissCalls++
                        visible = false
                    },
                    onHidden = { hiddenCalls++ },
                ) {
                    val sheetScope = this
                    Column {
                        Text("Back-dismissable sheet", modifier = Modifier.testTag("sheet_body"))
                        Button(
                            onClick = { sheetScope.requestDismissAndRun { postDismissCalls++ } },
                            modifier = Modifier.testTag("sheet_handoff"),
                        ) {
                            Text("Handoff")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_handoff").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Back press mid-exit dismisses immediately and clears the queued post-dismiss callback.
            val sheetDialog = ShadowDialog.getLatestDialog()
            assertNotNull(sheetDialog)
            composeRule.runOnIdle { sheetDialog.onBackPressed() }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
            assertEquals(1, dismissCalls)
            assertEquals(1, hiddenCalls)
            assertEquals(0, postDismissCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun requestDismissAndRunDoesNotFireWhenSheetLeavesCompositionMidExit() {
        var mountedHost by mutableStateOf(true)
        var visible by mutableStateOf(true)
        var postDismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                if (mountedHost) {
                    ExpressiveModalBottomSheet(
                        visible = visible,
                        onDismissRequest = { visible = false },
                    ) {
                        val sheetScope = this
                        Column {
                            Text("Disposable sheet", modifier = Modifier.testTag("sheet_body"))
                            Button(
                                onClick = { sheetScope.requestDismissAndRun { postDismissCalls++ } },
                                modifier = Modifier.testTag("sheet_handoff"),
                            ) {
                                Text("Handoff")
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sheet_body").assertIsDisplayed()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithTag("sheet_handoff").performClick()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.runOnIdle { mountedHost = false }
            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
            assertEquals(0, postDismissCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h800dp")
    fun bookPostureVerticalHingeLtrPlacesSheetInRightPaneAndSupportsDismiss() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0
        var observedSeparatingVertical = false

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    observedSeparatingVertical =
                        currentFastMaskAdaptiveInfo().posture.hasSeparatingVerticalHinge
                    ExpressiveModalBottomSheet(
                        visible = visible,
                        onDismissRequest = {
                            dismissCalls++
                            visible = false
                        },
                        onHidden = { hiddenCalls++ },
                    ) {
                        val dismissSheet = requestDismiss
                        Column(modifier = Modifier.fillMaxWidth().testTag("hinge_sheet_content")) {
                            Text("Book posture sheet", modifier = Modifier.testTag("sheet_body"))
                            Button(
                                onClick = dismissSheet,
                                modifier = Modifier.testTag("sheet_close"),
                            ) {
                                Text("Close")
                            }
                        }
                    }
                }
            }
        }

        val bookFeature = FoldingFeature(
            activity = composeRule.activity,
            size = 24,
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.VERTICAL,
        )
        publisherRule.overrideWindowLayoutInfo(WindowLayoutInfo(listOf(bookFeature)))
        composeRule.waitForIdle()

        assertTrue(observedSeparatingVertical)
        val hingeBounds = bookFeature.bounds
        val contentBounds = composeRule.onNodeWithTag("hinge_sheet_content")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Sheet in LTR book posture must stay strictly right of vertical hinge ($hingeBounds): $contentBounds",
            contentBounds.left >= hingeBounds.right && contentBounds.width > 0f,
        )

        composeRule.onNodeWithTag("sheet_close").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
        assertEquals(1, dismissCalls)
        assertEquals(1, hiddenCalls)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w840dp-h800dp")
    fun bookPostureVerticalHingeRtlPlacesSheetInLeftPaneAndSupportsBackDismiss() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0
        var observedSeparatingVertical = false

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ProvideFastMaskAdaptiveInfo {
                        observedSeparatingVertical =
                            currentFastMaskAdaptiveInfo().posture.hasSeparatingVerticalHinge
                        ExpressiveModalBottomSheet(
                            visible = visible,
                            onDismissRequest = {
                                dismissCalls++
                                visible = false
                            },
                            onHidden = { hiddenCalls++ },
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().testTag("hinge_sheet_content")) {
                                Text("RTL book posture sheet", modifier = Modifier.testTag("sheet_body"))
                            }
                        }
                    }
                }
            }
        }

        val bookFeature = FoldingFeature(
            activity = composeRule.activity,
            size = 24,
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.VERTICAL,
        )
        publisherRule.overrideWindowLayoutInfo(WindowLayoutInfo(listOf(bookFeature)))
        composeRule.waitForIdle()

        assertTrue(observedSeparatingVertical)
        val hingeBounds = bookFeature.bounds
        val contentBounds = composeRule.onNodeWithTag("hinge_sheet_content")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Sheet in RTL book posture must stay strictly left of vertical hinge ($hingeBounds): $contentBounds",
            contentBounds.right <= hingeBounds.left && contentBounds.left >= 0f && contentBounds.width > 0f,
        )

        val sheetDialog = ShadowDialog.getLatestDialog()
        assertNotNull(sheetDialog)
        composeRule.runOnIdle { sheetDialog.onBackPressed() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
        assertEquals(1, dismissCalls)
        assertEquals(1, hiddenCalls)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w390dp-h800dp")
    fun narrowBookPostureVerticalHingePlacesSheetInRightPaneWithoutCrossingHinge() {
        var visible by mutableStateOf(true)
        var dismissCalls = 0
        var hiddenCalls = 0
        var observedSeparatingVertical = false

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    observedSeparatingVertical =
                        currentFastMaskAdaptiveInfo().posture.hasSeparatingVerticalHinge
                    ExpressiveModalBottomSheet(
                        visible = visible,
                        onDismissRequest = {
                            dismissCalls++
                            visible = false
                        },
                        onHidden = { hiddenCalls++ },
                    ) {
                        val dismissSheet = requestDismiss
                        Column(modifier = Modifier.fillMaxWidth().testTag("hinge_sheet_content")) {
                            Text("Narrow book sheet", modifier = Modifier.testTag("sheet_body"))
                            Button(
                                onClick = dismissSheet,
                                modifier = Modifier.testTag("sheet_close"),
                            ) {
                                Text("Close")
                            }
                        }
                    }
                }
            }
        }

        val narrowBookFeature = FoldingFeature(
            activity = composeRule.activity,
            size = 10,
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.VERTICAL,
        )
        publisherRule.overrideWindowLayoutInfo(WindowLayoutInfo(listOf(narrowBookFeature)))
        composeRule.waitForIdle()

        assertTrue(observedSeparatingVertical)
        val hingeBounds = narrowBookFeature.bounds
        val contentBounds = composeRule.onNodeWithTag("hinge_sheet_content")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Sheet in narrow book posture must stay strictly right of vertical hinge ($hingeBounds): $contentBounds",
            contentBounds.left >= hingeBounds.right && contentBounds.width > 0f,
        )

        composeRule.onNodeWithTag("sheet_close").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("sheet_body").assertDoesNotExist()
        assertEquals(1, dismissCalls)
        assertEquals(1, hiddenCalls)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w480dp-h800dp")
    fun multipleVerticalHingesInNarrowWindowPlacesSheetInWidestMiddlePane() {
        var visible by mutableStateOf(true)
        var observedSeparatingVertical = false

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    observedSeparatingVertical =
                        currentFastMaskAdaptiveInfo().posture.hasSeparatingVerticalHinge
                    ExpressiveModalBottomSheet(
                        visible = visible,
                        onDismissRequest = { visible = false },
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().testTag("hinge_sheet_content")) {
                            Text("Multi-hinge sheet", modifier = Modifier.testTag("sheet_body"))
                        }
                    }
                }
            }
        }

        val density = composeRule.activity.resources.displayMetrics.density
        val leftHinge = FoldingFeature(
            activity = composeRule.activity,
            center = (155f * density).toInt(),
            size = (10f * density).toInt(),
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.VERTICAL,
        )
        val rightHinge = FoldingFeature(
            activity = composeRule.activity,
            center = (335f * density).toInt(),
            size = (10f * density).toInt(),
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.VERTICAL,
        )
        publisherRule.overrideWindowLayoutInfo(WindowLayoutInfo(listOf(leftHinge, rightHinge)))
        composeRule.waitForIdle()

        assertTrue(observedSeparatingVertical)
        val contentBounds = composeRule.onNodeWithTag("hinge_sheet_content")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Sheet with multiple vertical hinges must stay inside widest middle pane (${leftHinge.bounds}, ${rightHinge.bounds}): $contentBounds",
            contentBounds.left >= leftHinge.bounds.right &&
                contentBounds.right <= rightHinge.bounds.left &&
                contentBounds.width > 0f,
        )
    }
}
