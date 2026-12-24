package com.fastmask.ui.widget

import android.app.Application
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class FastMaskWidgetPreviewTest {

    @Test
    @Config(sdk = [34])
    fun `preview registration skips setWidgetPreviews below API 35`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var called = false

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            setWidgetPreviews = { called = true },
        )

        assertFalse(registered)
        assertFalse(called)
    }

    @Test
    @Config(sdk = [35])
    fun `preview registration invokes setWidgetPreviews on API 35+`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            setWidgetPreviews = { calls++ },
        )

        assertTrue(registered)
        assertEquals(1, calls)
    }

    @Test
    @Config(sdk = [35])
    fun `preview registration catches runtime failures safely`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            setWidgetPreviews = {
                calls++
                throw SecurityException("Launcher rejected preview registration")
            },
        )

        assertFalse(registered)
        assertEquals(1, calls)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `providePreview enters provideContent without accessing Hilt or repositories`() = runTest {
        // Plain Application has no Hilt entry point; reading widgetEntryPoint(context) would throw
        // a Hilt entry-point error before reaching Glance's provideContent.
        val context = ApplicationProvider.getApplicationContext<Context>()

        val error = runCatching {
            FastMaskWidget().providePreview(
                context = context,
                widgetCategory = AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
            )
        }.exceptionOrNull()

        assertTrue(
            "Expected Glance ContentReceiver error (proving provideContent was reached without Hilt), got: $error",
            error is IllegalStateException && error.message.orEmpty().contains("ContentReceiver"),
        )
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `Glance preview content composes synthetic quick-create pill with no masked addresses`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val previewWidget = object : GlanceAppWidget() {
            override suspend fun provideGlance(context: Context, id: GlanceId) {
                provideContent {
                    FastMaskWidgetPreviewContent()
                }
            }
        }

        val remoteViews = previewWidget.compose(context = context, size = FastMaskWidget.COMPACT_SIZE)
        val inflated = remoteViews.apply(context, FrameLayout(context))
        val allTexts = collectTexts(inflated)

        assertEquals(listOf(context.getString(R.string.widget_new_mask)), allTexts)
        assertTrue(allTexts.none { "@" in it })
    }

    @Test
    @Config(sdk = [34])
    fun `static preview layout inflates synthetic quick-create pill with no masked addresses`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = LayoutInflater.from(context).inflate(R.layout.widget_preview, null)
        val label = root.findViewById<TextView>(R.id.widget_preview_action_label)

        assertNotNull(label)
        assertEquals(context.getString(R.string.widget_new_mask), label.text.toString())

        val allTexts = collectTexts(root)
        assertEquals(listOf(context.getString(R.string.widget_new_mask)), allTexts)
        assertTrue(allTexts.none { "@" in it })
    }

    @Test
    @Config(sdk = [30])
    fun `static previewImage fallback drawable loads with valid dimensions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val drawable = ContextCompat.getDrawable(context, R.drawable.widget_preview_image)

        assertNotNull(drawable)
        assertTrue(drawable!!.intrinsicWidth > 0)
        assertTrue(drawable.intrinsicHeight > 0)
    }

    private fun collectTexts(view: View): List<String> {
        val texts = mutableListOf<String>()
        if (view is TextView && view.text.isNotEmpty()) {
            texts += view.text.toString()
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                texts += collectTexts(view.getChildAt(i))
            }
        }
        return texts
    }
}
