package com.fastmask.ui.list

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.adaptive.fastMaskFocusAndHover
import com.fastmask.ui.adaptive.onSecondaryClick
import com.fastmask.ui.components.expressive.MaskAvatarShapes
import com.fastmask.ui.components.expressive.maskAvatarShapeIndex
import com.fastmask.ui.components.expressive.segmentedShape
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.util.RelativeTimeBuckets
import java.io.File
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskRowPerformanceTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun mask(
        id: String,
        email: String,
        lastActivitySec: Long,
        state: EmailState = EmailState.ENABLED,
    ): MaskedEmail {
        val instant = Instant.ofEpochSecond(lastActivitySec)
        return MaskedEmail(
            id = id,
            email = email,
            state = state,
            forDomain = "example.com",
            description = null,
            createdBy = null,
            url = null,
            emailPrefix = null,
            createdAt = instant,
            lastMessageAt = instant,
        )
    }

    @Suppress("DEPRECATION")
    private class CountingResources(delegate: Resources) : Resources(
        delegate.assets,
        delegate.displayMetrics,
        delegate.configuration,
    ) {
        var copyLabelReads = 0

        override fun getString(id: Int): String {
            if (id == R.string.list_copy_action) copyLabelReads++
            return super.getString(id)
        }
    }

    @Test
    fun advancingNowSecBy60SecondsSkipsRowsWithUnchangedRelativeTimeBucket() {
        val baseNow = 1_750_000_000L
        val oldMask = mask("old", "old.mask@fastmail.com", lastActivitySec = baseNow - 5 * 3_600L)
        val recentMask = mask("recent", "recent.mask@fastmail.com", lastActivitySec = baseNow - 30L)

        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val oldResources = CountingResources(baseContext.resources)
        val recentResources = CountingResources(baseContext.resources)
        val oldContext = object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = oldResources
        }
        val recentContext = object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = recentResources
        }

        var nowSec by mutableLongStateOf(baseNow)

        composeRule.setContent {
            FastMaskTheme {
                Column {
                    val oldBucket = RelativeTimeBuckets.of(oldMask.lastActivityAt?.epochSecond, nowSec)
                    CompositionLocalProvider(
                        LocalContext provides oldContext,
                        LocalResources provides oldResources,
                    ) {
                        MaskRow(
                            email = oldMask,
                            index = 0,
                            count = 2,
                            timeBucket = oldBucket,
                            highlighted = false,
                            onOpen = {},
                            onCopy = { true },
                        )
                    }

                    val recentBucket = RelativeTimeBuckets.of(recentMask.lastActivityAt?.epochSecond, nowSec)
                    CompositionLocalProvider(
                        LocalContext provides recentContext,
                        LocalResources provides recentResources,
                    ) {
                        MaskRow(
                            email = recentMask,
                            index = 1,
                            count = 2,
                            timeBucket = recentBucket,
                            highlighted = false,
                            onOpen = {},
                            onCopy = { true },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val initialOldReads = oldResources.copyLabelReads
        val initialRecentReads = recentResources.copyLabelReads
        assertTrue("Expected initial composition of old row", initialOldReads > 0)
        assertTrue("Expected initial composition of recent row", initialRecentReads > 0)

        // Advance clock by 60 seconds: oldMask stays in HOURS(5), recentMask moves JUST_NOW -> MINUTES(1).
        nowSec = baseNow + 60L
        composeRule.waitForIdle()

        assertEquals(
            "Row with unchanged RelativeTimeBucket must skip recomposition on 60s tick",
            initialOldReads,
            oldResources.copyLabelReads,
        )
        assertTrue(
            "Row whose RelativeTimeBucket changed must recompose on 60s tick",
            recentResources.copyLabelReads > initialRecentReads,
        )
    }

    @Test
    fun closedContextMenuDoesNotEnterCompositionUntilExpanded() {
        val email = mask("1", "quiet.harbor942@fastmail.com", lastActivitySec = 1_750_000_000L)
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_750_000_000L,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = {},
                    onRequestArchive = {},
                )
            }
        }

        val copyEmailMenuItem = string(R.string.email_detail_copy_email)
        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        composeRule.onNodeWithText(copyEmailMenuItem).assertIsDisplayed().performClick()

        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()
    }

    @Test
    fun secondaryClickContextMenuDismissesAfterActionWithoutOverflowButton() {
        val email = mask("1", "quiet.harbor942@fastmail.com", lastActivitySec = 1_750_000_000L)
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_750_000_000L,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    modifier = Modifier.testTag("mask_row_secondary_only"),
                )
            }
        }

        val copyEmailMenuItem = string(R.string.email_detail_copy_email)
        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()

        composeRule.onNodeWithTag("mask_row_secondary_only").performMouseInput {
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        composeRule.onNodeWithText(copyEmailMenuItem).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()
    }

    @Test
    fun enteringSelectionModeResetsOpenContextMenuSoItDoesNotReopenOnExit() {
        val email = mask("1", "quiet.harbor942@fastmail.com", lastActivitySec = 1_750_000_000L)
        var selectionMode by mutableStateOf(false)
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_750_000_000L,
                    highlighted = false,
                    selectionMode = selectionMode,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = {},
                    onRequestArchive = {},
                )
            }
        }

        val copyEmailMenuItem = string(R.string.email_detail_copy_email)
        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        composeRule.onNodeWithText(copyEmailMenuItem).assertIsDisplayed()

        selectionMode = true
        composeRule.waitForIdle()
        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()

        selectionMode = false
        composeRule.waitForIdle()
        composeRule.onNodeWithText(copyEmailMenuItem).assertDoesNotExist()
    }

    @Test
    fun onSecondaryClickUsesLatestCallbackAfterRecomposition() {
        var version by mutableStateOf(1)
        val invokedVersions = mutableListOf<Int>()

        composeRule.setContent {
            val current = version
            Box(
                modifier = Modifier
                    .size(100.dp)
                    .onSecondaryClick { invokedVersions += current }
                    .testTag("secondary_target"),
            )
        }

        composeRule.onNodeWithTag("secondary_target").performMouseInput {
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        assertEquals(listOf(1), invokedVersions)

        version = 2
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("secondary_target").performMouseInput {
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        assertEquals(listOf(1, 2), invokedVersions)
    }

    @Test
    fun fastMaskFocusAndHoverHandlesHoverAndFocusInteractions() {
        val interactionSource = MutableInteractionSource()
        composeRule.setContent {
            FastMaskTheme {
                Box(
                    modifier = Modifier
                        .size(120.dp)
                        .fastMaskFocusAndHover(interactionSource, RoundedCornerShape(16.dp))
                        .focusable()
                        .testTag("hover_focus_box"),
                )
            }
        }
        composeRule.waitForIdle()

        val hoverEnter = HoverInteraction.Enter()
        val focus = FocusInteraction.Focus()
        runBlocking {
            interactionSource.emit(hoverEnter)
            interactionSource.emit(focus)
        }
        composeRule.waitForIdle()

        runBlocking {
            interactionSource.emit(HoverInteraction.Exit(hoverEnter))
            interactionSource.emit(FocusInteraction.Unfocus(focus))
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("hover_focus_box").assertIsDisplayed()
    }

    @Test
    fun maskAvatarAndSegmentedShapeReuseCachedInstances() {
        val idxA = maskAvatarShapeIndex("github.com", MaskAvatarShapes.size)
        val idxB = maskAvatarShapeIndex("github.com", MaskAvatarShapes.size)
        assertSame(MaskAvatarShapes[idxA], MaskAvatarShapes[idxB])

        assertSame(segmentedShape(0, 1), segmentedShape(0, 1))
        assertSame(segmentedShape(0, 5), segmentedShape(0, 10))
        assertSame(segmentedShape(1, 5), segmentedShape(3, 10))
        assertSame(segmentedShape(4, 5), segmentedShape(9, 10))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun maskAvatarShapeCachesOutlineBySizeWithoutMutatingPreviousOutline() {
        val shape = MaskAvatarShapes[0]
        val size40dp = Size(120f, 120f)
        val size64dp = Size(192f, 192f)

        val first = shape.createOutline(size40dp, LayoutDirection.Ltr, Density(3f)) as Outline.Generic
        val firstBoundsBefore = first.bounds
        assertTrue(
            "Expected non-empty bounds for 40dp outline",
            firstBoundsBefore.width > 0f && firstBoundsBefore.height > 0f,
        )

        val second = shape.createOutline(size40dp, LayoutDirection.Rtl, Density(2f))
        assertSame("Repeated createOutline with same Size should return cached Outline", first, second)

        val resized = shape.createOutline(size64dp, LayoutDirection.Ltr, Density(3f)) as Outline.Generic
        assertNotSame("Different Size should produce a distinct Outline instance", first, resized)
        assertTrue(
            "Resized outline bounds (${resized.bounds}) should exceed initial bounds ($firstBoundsBefore)",
            resized.bounds.width > firstBoundsBefore.width && resized.bounds.height > firstBoundsBefore.height,
        )
        assertEquals(
            "Previous outline bounds must remain unchanged after a cache miss",
            firstBoundsBefore,
            first.bounds,
        )
        assertEquals(
            "Previous outline path bounds must remain unchanged after a cache miss",
            firstBoundsBefore,
            first.path.getBounds(),
        )
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun singleLineMiddleTruncatedTextUsesNativeMiddleEllipsis() {
        val longLocal = "aleksandra_wisniewska_kowalczyk_newsletter_2026_listopad_wyprzed.k3fz"
        var capturedLayout: TextLayoutResult? = null
        composeRule.setContent {
            FastMaskTheme {
                Box(Modifier.width(140.dp)) {
                    MiddleTruncatedText(
                        text = longLocal,
                        maxLines = 1,
                        onTextLayout = { capturedLayout = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val layout = capturedLayout!!
        assertEquals(TextOverflow.MiddleEllipsis, layout.layoutInput.overflow)
        assertTrue("Expected single-line overflow to ellipsize", layout.isLineEllipsized(0))
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun multiLineMiddleTruncatedTextCutsOverflowingTextInMiddleWithoutBoxWithConstraints() {
        val longLocal = "aleksandra_wisniewska_kowalczyk_newsletter_2026_listopad_wyprzed_extra_long_suffix.k3fz"
        var capturedLayout: TextLayoutResult? = null
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                FastMaskTheme {
                    Box(Modifier.width(120.dp)) {
                        MiddleTruncatedText(
                            text = longLocal,
                            maxLines = 3,
                            display = ::joinedLocal,
                            onTextLayout = { capturedLayout = it },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val layout = capturedLayout!!
        val drawn = layout.layoutInput.text.text.filterNot { it == '\u2060' || it == '\u200B' }
        assertTrue("Expected multi-line middle ellipsis in '$drawn'", drawn.contains(MIDDLE_ELLIPSIS))
        assertTrue("Expected prefix preserved in '$drawn'", drawn.startsWith("alek"))
        assertTrue("Expected suffix preserved in '$drawn'", drawn.endsWith(".k3fz"))
        assertTrue("Expected <= 3 lines", layout.lineCount <= 3)
    }

    @Test
    fun sourceGuardsVerifyNoComposedOrBoxWithConstraintsInRefactoredFiles() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val appDir = if (File(cwd, "src/main/AndroidManifest.xml").isFile) cwd else File(cwd, "app")

        val adaptiveSource = File(appDir, "src/main/java/com/fastmask/ui/adaptive/AdaptiveModifiers.kt").readText()
        assertFalse(
            "AdaptiveModifiers.kt must not use Modifier.composed",
            adaptiveSource.contains("androidx.compose.ui.composed") || adaptiveSource.contains("= composed {"),
        )
        assertFalse(
            "onSecondaryClick must not key pointerInput on onRightClick",
            adaptiveSource.contains("pointerInput(onRightClick)"),
        )

        val middleTruncationSource = File(appDir, "src/main/java/com/fastmask/ui/list/MiddleTruncation.kt").readText()
        assertFalse(
            "MiddleTruncation.kt must not use BoxWithConstraints",
            middleTruncationSource.contains("BoxWithConstraints"),
        )
    }
}
