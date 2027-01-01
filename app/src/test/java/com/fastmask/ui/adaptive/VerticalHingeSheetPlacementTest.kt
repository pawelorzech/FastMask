package com.fastmask.ui.adaptive

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalHingeSheetPlacementTest {

    private val density1x = Density(density = 1f)
    private val density2x = Density(density = 2f)

    @Test
    fun noHingesReturnsDefaultCenteredPlacement() {
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 840,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = emptyList(),
        )

        assertEquals(640.dp, placement.sheetMaxWidth)
        assertEquals(0.dp, placement.horizontalOffset)
    }

    @Test
    fun zeroOrNegativeWindowWidthReturnsDefaultCenteredPlacement() {
        val hinge = Rect(408f, 0f, 432f, 800f)

        val zeroPlacement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 0,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(hinge),
        )
        val negativePlacement = computeVerticalHingeSheetPlacement(
            windowWidthPx = -100,
            density = density1x,
            layoutDirection = LayoutDirection.Rtl,
            separatingVerticalHinges = listOf(hinge),
        )

        assertEquals(VerticalHingeSheetPlacement(640.dp, 0.dp), zeroPlacement)
        assertEquals(VerticalHingeSheetPlacement(640.dp, 0.dp), negativePlacement)
    }

    @Test
    fun equalSplitLtrChoosesRightPaneClearOfHinge() {
        // 840dp window, 24dp centered vertical hinge [408dp, 432dp].
        // Right pane: [432 + 12, 840 - 16] = [444dp, 824dp] -> width 380dp, center 634dp.
        // Centered sheet of width 380dp starts at [230dp, 610dp]; offset = 634 - 420 = +214dp.
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 840,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(Rect(408f, 0f, 432f, 800f)),
        )

        assertEquals(380.dp, placement.sheetMaxWidth)
        assertEquals(214.dp, placement.horizontalOffset)

        val centeredLeft = (840f - placement.sheetMaxWidth.value) / 2f
        val placedLeft = centeredLeft + placement.horizontalOffset.value
        val placedRight = placedLeft + placement.sheetMaxWidth.value
        assertEquals(444f, placedLeft, 0.01f)
        assertEquals(824f, placedRight, 0.01f)
    }

    @Test
    fun equalSplitRtlChoosesLeftPaneClearOfHinge() {
        // 840dp window, 24dp centered vertical hinge [408dp, 432dp].
        // Left pane: [16dp, 408 - 12] = [16dp, 396dp] -> width 380dp, center 206dp.
        // Physical offset = 206 - 420 = -214dp (left of center).
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 840,
            density = density1x,
            layoutDirection = LayoutDirection.Rtl,
            separatingVerticalHinges = listOf(Rect(408f, 0f, 432f, 800f)),
        )

        assertEquals(380.dp, placement.sheetMaxWidth)
        assertEquals((-214).dp, placement.horizontalOffset)

        val centeredLeft = (840f - placement.sheetMaxWidth.value) / 2f
        val placedLeft = centeredLeft + placement.horizontalOffset.value
        val placedRight = placedLeft + placement.sheetMaxWidth.value
        assertEquals(16f, placedLeft, 0.01f)
        assertEquals(396f, placedRight, 0.01f)
    }

    @Test
    fun asymmetricHingeAlwaysChoosesWiderPaneRegardlessOfLayoutDirection() {
        // 900dp window, hinge [560dp, 584dp]:
        // Left pane: [16dp, 548dp] (width 532dp, center 282dp)
        // Right pane: [596dp, 884dp] (width 288dp, center 740dp)
        val hinge = Rect(560f, 0f, 584f, 800f)

        val ltr = computeVerticalHingeSheetPlacement(
            windowWidthPx = 900,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(hinge),
        )
        val rtl = computeVerticalHingeSheetPlacement(
            windowWidthPx = 900,
            density = density1x,
            layoutDirection = LayoutDirection.Rtl,
            separatingVerticalHinges = listOf(hinge),
        )

        assertEquals(532.dp, ltr.sheetMaxWidth)
        assertEquals((-168).dp, ltr.horizontalOffset)
        assertEquals(ltr, rtl)
    }

    @Test
    fun zeroWidthFlexibleCreaseSplitsPanesWithClearance() {
        // 2x density: 1680px = 840dp, 0px crease at x = 840px (420dp).
        // Right pane in LTR: [420 + 12, 840 - 16] = [432dp, 824dp] -> width 392dp, center 628dp.
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 1680,
            density = density2x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(Rect(840f, 0f, 840f, 1600f)),
        )

        assertEquals(392.dp, placement.sheetMaxWidth)
        assertEquals(208.dp, placement.horizontalOffset)
    }

    @Test
    fun narrowPanesFallBackToCenteredPlacement() {
        // 420dp window with hinge [200dp, 220dp]:
        // Left pane: [16dp, 188dp] (172dp < 200dp)
        // Right pane: [232dp, 404dp] (172dp < 200dp)
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 420,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(Rect(200f, 0f, 220f, 800f)),
        )

        assertEquals(640.dp, placement.sheetMaxWidth)
        assertEquals(0.dp, placement.horizontalOffset)
    }

    @Test
    fun widePaneCapsSheetMaxWidthAtDefaultAndCentersInsidePane() {
        // 1600dp window, hinge [790dp, 810dp]:
        // Right pane: [822dp, 1584dp] (width 762dp > 640dp, center 1203dp).
        // Sheet width capped at 640dp, offset = 1203 - 800 = +403dp.
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 1600,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(Rect(790f, 0f, 810f, 1000f)),
        )

        assertEquals(640.dp, placement.sheetMaxWidth)
        assertEquals(403.dp, placement.horizontalOffset)

        val centeredLeft = (1600f - placement.sheetMaxWidth.value) / 2f
        val placedLeft = centeredLeft + placement.horizontalOffset.value
        val placedRight = placedLeft + placement.sheetMaxWidth.value
        assertTrue(placedLeft >= 822f)
        assertTrue(placedRight <= 1584f)
    }

    @Test
    fun multipleVerticalHingesSelectsWidestHingeFreePane() {
        // 1200dp window, hinges at [280dp, 300dp] and [880dp, 900dp]:
        // Left: [16, 268] (252dp), Middle: [312, 868] (556dp), Right: [912, 1184] (272dp).
        val placement = computeVerticalHingeSheetPlacement(
            windowWidthPx = 1200,
            density = density1x,
            layoutDirection = LayoutDirection.Ltr,
            separatingVerticalHinges = listOf(
                Rect(880f, 0f, 900f, 800f),
                Rect(280f, 0f, 300f, 800f),
            ),
        )

        assertEquals(556.dp, placement.sheetMaxWidth)
        assertEquals((-10).dp, placement.horizontalOffset)
    }
}
