package com.fastmask.ui.widget

import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FastMaskWidgetAccessibilityTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private suspend fun inflateWidget(
        size: DpSize,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): View {
        val widget = object : GlanceAppWidget() {
            override suspend fun provideGlance(context: Context, id: GlanceId) {
                provideContent {
                    FastMaskWidgetTheme {
                        content()
                    }
                }
            }
        }
        val remoteViews = widget.compose(context = context, size = size)
        val parent = FrameLayout(context)
        val inflated = remoteViews.apply(context, parent)
        val density = context.resources.displayMetrics.density
        val widthPx = (size.width.value * density).toInt()
        val heightPx = (size.height.value * density).toInt()
        inflated.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        inflated.layout(0, 0, widthPx, heightPx)
        return inflated
    }

    private fun collectClickableViews(view: View): List<View> {
        val result = mutableListOf<View>()
        if (view.hasOnClickListeners() || view.isClickable) {
            result += view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                result += collectClickableViews(view.getChildAt(i))
            }
        }
        return result
    }

    private fun hasNestedClickable(view: View, ancestorClickable: Boolean = false): Boolean {
        val currentClickable = view.hasOnClickListeners() || view.isClickable
        if (ancestorClickable && currentClickable) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (hasNestedClickable(view.getChildAt(i), ancestorClickable || currentClickable)) {
                    return true
                }
            }
        }
        return false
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

    private fun assertAllClickableTargetsAtLeast48dp(root: View) {
        val density = context.resources.displayMetrics.density
        val minPx = (48f * density).toInt()
        val clickables = collectClickableViews(root)
        assertTrue("Expected at least one clickable view", clickables.isNotEmpty())
        clickables.forEach { target ->
            assertTrue(
                "Clickable view ${target.javaClass.simpleName} width ${target.width}px < ${minPx}px (48dp)",
                target.width >= minPx,
            )
            assertTrue(
                "Clickable view ${target.javaClass.simpleName} height ${target.height}px < ${minPx}px (48dp)",
                target.height >= minPx,
            )
        }
    }

    @Test
    fun `compact widget exposes 48dp touch targets for app mark and primary pill`() = runTest {
        val root = inflateWidget(FastMaskWidget.COMPACT_SIZE) {
            CompactWidgetContent(FastMaskWidgetState.CreateOnly)
        }

        assertEquals(2, collectClickableViews(root).size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `expanded populated widget with error strip exposes 48dp targets for all interactive controls`() = runTest {
        val state = FastMaskWidgetState.Populated(
            masks = listOf(
                FastMaskWidgetMaskItem(
                    id = "1",
                    label = "Fastmail",
                    email = "fast@example.com",
                    isPinned = true,
                ),
            ),
            cachedAt = null,
            refreshStatus = WidgetRefreshStatus(
                isRefreshing = false,
                error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            ),
        )
        val root = inflateWidget(DpSize(320.dp, 260.dp)) {
            ExpandedWidgetContent(state)
        }

        // Header title + refresh + custom-create + New mask + error Retry + row open + row copy = 7 clickables
        assertEquals(7, collectClickableViews(root).size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `expanded empty state renders clickable 48dp New mask CTA without nested clickables`() = runTest {
        val root = inflateWidget(DpSize(320.dp, 220.dp)) {
            ExpandedWidgetContent(FastMaskWidgetState.Empty())
        }

        val newMaskLabel = context.getString(R.string.widget_new_mask)
        val newMaskClickables = collectClickableViews(root).filter { newMaskLabel in collectTexts(it) }
        // One in the header and one in the Empty card body
        assertEquals(2, newMaskClickables.size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `expanded create-only message state has no nested clickables and 48dp CTA`() = runTest {
        val root = inflateWidget(DpSize(320.dp, 220.dp)) {
            ExpandedWidgetContent(FastMaskWidgetState.CreateOnly)
        }

        val ctaLabel = context.getString(R.string.widget_show_addresses_action)
        val ctaClickables = collectClickableViews(root).filter { ctaLabel in collectTexts(it) }
        assertEquals(1, ctaClickables.size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `expanded status cards attach clickable only to the 48dp CTA button`() = runTest {
        val states = listOf(
            FastMaskWidgetState.Locked to R.string.app_lock_prompt_title,
            FastMaskWidgetState.SignedOut to R.string.widget_sign_in_action,
            FastMaskWidgetState.Demo to R.string.widget_sign_in_action,
        )

        states.forEach { (state, ctaRes) ->
            val root = inflateWidget(DpSize(320.dp, 220.dp)) {
                ExpandedWidgetContent(state)
            }

            val clickables = collectClickableViews(root)
            assertEquals("Expected single CTA clickable for $state", 1, clickables.size)
            assertEquals(listOf(context.getString(ctaRes)), collectTexts(clickables.single()))
            assertFalse("Unexpected nested clickable for $state", hasNestedClickable(root))
            assertAllClickableTargetsAtLeast48dp(root)
        }
    }
}
