package com.fastmask.ui.widget

import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.util.SizeF
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FastMaskWidgetSizeTest {

    @Test
    fun `missing or zero options fail open to expanded`() {
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(null))
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(Bundle()))

        val zeroWidth = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 60)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 60)
        }
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(zeroWidth))

        val zeroSizeInList = Bundle().apply {
            putParcelableArrayList(
                AppWidgetManager.OPTION_APPWIDGET_SIZES,
                arrayListOf(SizeF(110f, 48f), SizeF(0f, 48f)),
            )
        }
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(zeroSizeInList))
    }

    @Test
    fun `compact options classify as compact and expanded options classify as expanded`() {
        val compactLegacy = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 180)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 48)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 64)
        }
        assertEquals(WidgetSizeClass.COMPACT, classifyWidgetSize(compactLegacy))

        val expandedLegacy = Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 320)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 160)
        }
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(expandedLegacy))

        val compactSizes = Bundle().apply {
            putParcelableArrayList(
                AppWidgetManager.OPTION_APPWIDGET_SIZES,
                arrayListOf(SizeF(110f, 48f), SizeF(180f, 60f)),
            )
        }
        assertEquals(WidgetSizeClass.COMPACT, classifyWidgetSize(compactSizes))

        val mixedSizes = Bundle().apply {
            putParcelableArrayList(
                AppWidgetManager.OPTION_APPWIDGET_SIZES,
                arrayListOf(SizeF(180f, 60f), SizeF(250f, 140f)),
            )
        }
        assertEquals(WidgetSizeClass.EXPANDED, classifyWidgetSize(mixedSizes))
    }
}
