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
import androidx.datastore.preferences.core.edit
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.repository.WidgetPreviewStore
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class FastMaskWidgetPreviewTest {

    private class RecordingWidgetPreviewStore(
        var storedFingerprint: String? = null,
        var readError: Throwable? = null,
        var writeError: Throwable? = null,
    ) : WidgetPreviewStore {
        var reads = 0
        var writes = 0

        override suspend fun widgetPreviewFingerprint(): String? {
            reads++
            readError?.let { throw it }
            return storedFingerprint
        }

        override suspend fun setWidgetPreviewFingerprint(fingerprint: String) {
            writes++
            writeError?.let { throw it }
            storedFingerprint = fingerprint
        }
    }

    @Test
    @Config(sdk = [34])
    fun `preview registration skips setWidgetPreviews below API 35`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore()
        var called = false

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            setWidgetPreviews = {
                called = true
                true
            },
        )

        assertFalse(registered)
        assertFalse(called)
        assertEquals(0, store.reads)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35])
    fun `preview registration invokes setWidgetPreviews on API 35+`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore()
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(registered)
        assertEquals(1, calls)
        assertEquals(widgetPreviewFingerprint(48, "en-US"), store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35])
    fun `preview registration catches runtime failures safely`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore()
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                throw SecurityException("Launcher rejected preview registration")
            },
        )

        assertFalse(registered)
        assertEquals(1, calls)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `steady-state cold start skips setWidgetPreviews when version and locale match`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.settingsDataStore.edit { it.clear() }
        val store = SettingsDataStore(context)
        var calls = 0

        val firstStart = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )
        val secondStart = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(firstStart)
        assertFalse(secondStart)
        assertEquals(1, calls)
        assertEquals(widgetPreviewFingerprint(48, "en-US"), store.widgetPreviewFingerprint())
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `version code upgrade triggers one new registration and updates stored fingerprint`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            storedFingerprint = widgetPreviewFingerprint(48, "en-US"),
        )
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 49,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )
        val steadyAfterUpgrade = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 49,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(registered)
        assertFalse(steadyAfterUpgrade)
        assertEquals(1, calls)
        assertEquals(widgetPreviewFingerprint(49, "en-US"), store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `locale change triggers one new registration and updates stored fingerprint`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            storedFingerprint = widgetPreviewFingerprint(48, "en-US"),
        )
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "pl-PL,en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )
        val steadyAfterLocaleChange = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "pl-PL,en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(registered)
        assertFalse(steadyAfterLocaleChange)
        assertEquals(1, calls)
        assertEquals(widgetPreviewFingerprint(48, "pl-PL,en-US"), store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `failed or rejected registration does not save fingerprint and retries on next cold start`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore()
        var calls = 0

        val rejected = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                false
            },
        )
        assertFalse(rejected)
        assertEquals(1, calls)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)

        val thrown = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                throw IllegalStateException("Rate limited")
            },
        )
        assertFalse(thrown)
        assertEquals(2, calls)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)

        val retried = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )
        assertTrue(retried)
        assertEquals(3, calls)
        assertEquals(1, store.writes)
        assertEquals(widgetPreviewFingerprint(48, "en-US"), store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `cache read failure is treated as a miss and still registers and persists on success`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            readError = IOException("Transient DataStore read error"),
        )
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(registered)
        assertEquals(1, calls)
        assertEquals(1, store.reads)
        assertEquals(1, store.writes)
        assertEquals(widgetPreviewFingerprint(48, "en-US"), store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `cache read failure does not write fingerprint when registration fails or is rejected`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            readError = IOException("Transient DataStore read error"),
        )
        var calls = 0

        val rejected = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                false
            },
        )
        assertFalse(rejected)
        assertEquals(1, calls)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)

        val thrown = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                throw SecurityException("Launcher rejected preview registration")
            },
        )
        assertFalse(thrown)
        assertEquals(2, calls)
        assertEquals(0, store.writes)
        assertNull(store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `cache write failure after successful registration is isolated and returns true`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            writeError = IOException("Disk full"),
        )
        var calls = 0

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            localeTags = { "en-US" },
            setWidgetPreviews = {
                calls++
                true
            },
        )

        assertTrue(registered)
        assertEquals(1, calls)
        assertEquals(1, store.writes)
        assertNull(store.storedFingerprint)
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun `cancellation during cache read propagates without invoking registration`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore(
            readError = CancellationException("Startup cancelled"),
        )
        var calls = 0

        val thrown = runCatching {
            registerFastMaskWidgetPreviews(
                context = context,
                store = store,
                versionCode = 48,
                localeTags = { "en-US" },
                setWidgetPreviews = {
                    calls++
                    true
                },
            )
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(0, calls)
        assertEquals(0, store.writes)
    }

    @Test
    @Config(sdk = [35], qualifiers = "pl", application = Application::class)
    fun `default locale tags reflect active configuration locale`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = RecordingWidgetPreviewStore()

        val registered = registerFastMaskWidgetPreviews(
            context = context,
            store = store,
            versionCode = 48,
            setWidgetPreviews = { true },
        )

        assertTrue(registered)
        assertEquals(
            widgetPreviewFingerprint(48, currentWidgetPreviewLocaleTags(context)),
            store.storedFingerprint,
        )
        assertTrue(
            "Expected Polish locale tag in fingerprint, got: ${store.storedFingerprint}",
            store.storedFingerprint.orEmpty().startsWith("48|pl"),
        )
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
