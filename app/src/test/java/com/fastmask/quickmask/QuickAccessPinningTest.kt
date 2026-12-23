package com.fastmask.quickmask

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.pm.ShortcutManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickAccessPinningTest {

    @Test
    fun `canRequestAddTile is true on API 33+ and false on API 26 to 32`() {
        assertFalse(QuickAccessPinning.canRequestAddTile(Build.VERSION_CODES.O))
        assertFalse(QuickAccessPinning.canRequestAddTile(Build.VERSION_CODES.S_V2))
        assertTrue(QuickAccessPinning.canRequestAddTile(Build.VERSION_CODES.TIRAMISU))
        assertTrue(QuickAccessPinning.canRequestAddTile(35))
    }

    @Test
    fun `buildQuickMaskShortcut targets QuickMaskActivity with ACTION_QUICK_MASK and static id`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val shortcut = QuickAccessPinning.buildQuickMaskShortcut(context)

        assertEquals(QuickAccessPinning.QUICK_MASK_SHORTCUT_ID, shortcut.id)
        assertEquals(ACTION_QUICK_MASK, shortcut.intent.action)
        assertEquals(
            ComponentName(context, QuickMaskActivity::class.java),
            shortcut.intent.component,
        )
    }

    @Test
    fun `QuickMaskActivity remains android exported false in AndroidManifest`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val activityBlock = Regex(
            """<activity\b[^>]*android:name="\.quickmask\.QuickMaskActivity"[^>]*/>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)?.value

        assertTrue("Expected QuickMaskActivity declaration in manifest", activityBlock != null)
        assertTrue(
            "QuickMaskActivity must remain android:exported=\"false\"",
            activityBlock!!.contains("""android:exported="false""""),
        )
    }

    @Test
    @Config(sdk = [32], application = Application::class)
    fun `requestAddQuickSettingsTile reports UNSUPPORTED below API 33`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var captured: TileAddResult? = null

        QuickAccessPinning.requestAddQuickSettingsTile(context) { captured = it }

        assertEquals(TileAddResult.UNSUPPORTED, captured)
    }

    @Test
    fun `requestPinQuickMaskShortcut pins when launcher supports pinning and reports UNSUPPORTED otherwise`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)
        val shadow = shadowOf(shortcutManager)

        shadow.setIsRequestPinShortcutSupported(false)
        assertFalse(QuickAccessPinning.isPinShortcutSupported(context))
        assertEquals(
            ShortcutPinResult.UNSUPPORTED,
            QuickAccessPinning.requestPinQuickMaskShortcut(context),
        )

        shadow.setIsRequestPinShortcutSupported(true)
        assertTrue(QuickAccessPinning.isPinShortcutSupported(context))
        assertEquals(
            ShortcutPinResult.REQUESTED,
            QuickAccessPinning.requestPinQuickMaskShortcut(context),
        )
        assertTrue(
            "Expected quick_mask shortcut to be requested for pinning",
            shortcutManager.pinnedShortcuts.any { it.id == QuickAccessPinning.QUICK_MASK_SHORTCUT_ID },
        )
    }

    @Test
    fun `requestPinWidget pins when launcher supports widget pinning and reports UNSUPPORTED otherwise`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val provider = ComponentName(context, "com.fastmask.ui.widget.FastMaskWidgetReceiver")
        val appWidgetManager = mockk<AppWidgetManager>()
        mockkStatic(AppWidgetManager::class)
        try {
            every { AppWidgetManager.getInstance(context) } returns appWidgetManager

            every { appWidgetManager.isRequestPinAppWidgetSupported } returns false
            assertFalse(QuickAccessPinning.isPinWidgetSupported(context))
            assertEquals(
                WidgetPinResult.UNSUPPORTED,
                QuickAccessPinning.requestPinWidget(context, provider),
            )

            every { appWidgetManager.isRequestPinAppWidgetSupported } returns true
            every { appWidgetManager.requestPinAppWidget(provider, null, null) } returns true
            assertTrue(QuickAccessPinning.isPinWidgetSupported(context))
            assertEquals(
                WidgetPinResult.REQUESTED,
                QuickAccessPinning.requestPinWidget(context, provider),
            )
            verify(exactly = 1) { appWidgetManager.requestPinAppWidget(provider, null, null) }

            every { appWidgetManager.requestPinAppWidget(provider, null, null) } returns false
            assertEquals(
                WidgetPinResult.UNSUPPORTED,
                QuickAccessPinning.requestPinWidget(context, provider),
            )
        } finally {
            unmockkStatic(AppWidgetManager::class)
        }
    }

    @Test
    fun `FastMaskWidgetReceiver is registered with APPWIDGET_UPDATE in AndroidManifest`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val receiverBlock = Regex(
            """<receiver\b[^>]*android:name="\.ui\.widget\.FastMaskWidgetReceiver"[^>]*>.*?</receiver>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)?.value

        assertTrue("Expected FastMaskWidgetReceiver declaration in manifest", receiverBlock != null)
        assertTrue(
            "FastMaskWidgetReceiver must handle APPWIDGET_UPDATE",
            receiverBlock!!.contains("android.appwidget.action.APPWIDGET_UPDATE"),
        )
        assertTrue(
            "FastMaskWidgetReceiver must declare fastmask_widget_info metadata",
            receiverBlock.contains("@xml/fastmask_widget_info"),
        )
    }

    @Test
    fun `buildCustomMaskShortcut targets QuickMaskActivity with ACTION_CUSTOM_MASK and static id`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val shortcut = QuickAccessPinning.buildCustomMaskShortcut(context)

        assertEquals(QuickAccessPinning.CUSTOM_MASK_SHORTCUT_ID, shortcut.id)
        assertEquals(ACTION_CUSTOM_MASK, shortcut.intent.action)
        assertEquals(
            ComponentName(context, QuickMaskActivity::class.java),
            shortcut.intent.component,
        )
    }

    @Test
    @Config(sdk = [32], application = Application::class)
    fun `requestAddCustomMaskTile reports UNSUPPORTED below API 33`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        var captured: TileAddResult? = null

        QuickAccessPinning.requestAddCustomMaskTile(context) { captured = it }

        assertEquals(TileAddResult.UNSUPPORTED, captured)
    }

    @Test
    fun `requestPinCustomMaskShortcut pins when launcher supports pinning and reports UNSUPPORTED otherwise`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val shortcutManager = context.getSystemService(ShortcutManager::class.java)
        val shadow = shadowOf(shortcutManager)

        shadow.setIsRequestPinShortcutSupported(false)
        assertEquals(
            ShortcutPinResult.UNSUPPORTED,
            QuickAccessPinning.requestPinCustomMaskShortcut(context),
        )

        shadow.setIsRequestPinShortcutSupported(true)
        assertEquals(
            ShortcutPinResult.REQUESTED,
            QuickAccessPinning.requestPinCustomMaskShortcut(context),
        )
        assertTrue(
            "Expected custom_mask shortcut to be requested for pinning",
            shortcutManager.pinnedShortcuts.any { it.id == QuickAccessPinning.CUSTOM_MASK_SHORTCUT_ID },
        )
    }

    @Test
    fun `CustomMaskTileService is registered with BIND_QUICK_SETTINGS_TILE and WidgetOpenMaskActivity stays unexported`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val tileBlock = Regex(
            """<service\b[^>]*android:name="\.quickmask\.CustomMaskTileService"[^>]*>.*?</service>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)?.value

        assertTrue("Expected CustomMaskTileService declaration in manifest", tileBlock != null)
        assertTrue(
            "CustomMaskTileService must require BIND_QUICK_SETTINGS_TILE",
            tileBlock!!.contains("android.permission.BIND_QUICK_SETTINGS_TILE"),
        )
        assertTrue(
            "CustomMaskTileService must handle QS_TILE",
            tileBlock.contains("android.service.quicksettings.action.QS_TILE"),
        )

        val widgetHopBlock = Regex(
            """<activity\b[^>]*android:name="\.ui\.widget\.WidgetOpenMaskActivity"[^>]*/>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)?.value
        assertTrue("Expected WidgetOpenMaskActivity declaration in manifest", widgetHopBlock != null)
        assertTrue(
            "WidgetOpenMaskActivity must remain android:exported=\"false\"",
            widgetHopBlock!!.contains("""android:exported="false""""),
        )
    }

    @Test
    fun `shortcuts xml exposes both quick_mask and custom_mask shortcuts targeting QuickMaskActivity`() {
        val shortcutsXml = File("src/main/res/xml/shortcuts.xml").readText()
        assertTrue(shortcutsXml.contains("""android:shortcutId="quick_mask""""))
        assertTrue(shortcutsXml.contains("""android:action="$ACTION_QUICK_MASK""""))
        assertTrue(shortcutsXml.contains("""android:shortcutId="custom_mask""""))
        assertTrue(shortcutsXml.contains("""android:action="$ACTION_CUSTOM_MASK""""))
    }
}
