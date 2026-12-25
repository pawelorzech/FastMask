package com.fastmask.ui.widget

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The widget is a home screen widget only; API 36+ additionally refuses the lock screen. */
class FastMaskWidgetInfoTest {

    private fun attribute(folder: String, name: String) = Regex("""android:$name="([^"]+)\"""")
        .find(File("src/main/res/$folder/fastmask_widget_info.xml").readText())
        ?.groupValues?.get(1)

    /** Everything but the category must match, or the two provider files have drifted. */
    private fun rest(folder: String) = File("src/main/res/$folder/fastmask_widget_info.xml").readText()
        .substringAfter("<appwidget-provider")
        .lines().filterNot { "android:widgetCategory" in it }

    @Test
    fun `provider declares home screen only and not keyguard where supported`() {
        assertEquals("home_screen", attribute("xml", "widgetCategory"))
        assertEquals("home_screen|not_keyguard", attribute("xml-v36", "widgetCategory"))
        assertEquals(rest("xml"), rest("xml-v36"))
    }

    @Test
    fun `both providers declare matching previewLayout and previewImage fallbacks`() {
        assertEquals("@layout/widget_preview", attribute("xml", "previewLayout"))
        assertEquals("@layout/widget_preview", attribute("xml-v36", "previewLayout"))
        assertEquals("@drawable/widget_preview_image", attribute("xml", "previewImage"))
        assertEquals("@drawable/widget_preview_image", attribute("xml-v36", "previewImage"))
    }

    @Test
    fun `both providers declare 48dp minimum heights and keep 2x1 target cells`() {
        assertEquals("48dp", attribute("xml", "minHeight"))
        assertEquals("48dp", attribute("xml-v36", "minHeight"))
        assertEquals("48dp", attribute("xml", "minResizeHeight"))
        assertEquals("48dp", attribute("xml-v36", "minResizeHeight"))
        assertEquals("1", attribute("xml", "targetCellHeight"))
        assertEquals("1", attribute("xml-v36", "targetCellHeight"))
        assertEquals("2", attribute("xml", "targetCellWidth"))
        assertEquals("2", attribute("xml-v36", "targetCellWidth"))
    }
}
