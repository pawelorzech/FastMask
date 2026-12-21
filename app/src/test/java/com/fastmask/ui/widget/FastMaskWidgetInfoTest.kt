package com.fastmask.ui.widget

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The widget is a home screen widget only; API 36+ additionally refuses the lock screen. */
class FastMaskWidgetInfoTest {

    private fun category(folder: String) = Regex("""android:widgetCategory="([^"]+)\"""")
        .find(File("src/main/res/$folder/fastmask_widget_info.xml").readText())
        ?.groupValues?.get(1)

    /** Everything but the category must match, or the two provider files have drifted. */
    private fun rest(folder: String) = File("src/main/res/$folder/fastmask_widget_info.xml").readText()
        .substringAfter("<appwidget-provider")
        .lines().filterNot { "android:widgetCategory" in it }

    @Test
    fun `provider declares home screen only and not keyguard where supported`() {
        assertEquals("home_screen", category("xml"))
        assertEquals("home_screen|not_keyguard", category("xml-v36"))
        assertEquals(rest("xml"), rest("xml-v36"))
    }
}
