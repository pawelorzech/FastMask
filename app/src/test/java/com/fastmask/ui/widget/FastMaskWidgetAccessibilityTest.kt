package com.fastmask.ui.widget

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import java.util.Locale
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
        targetContext: Context = context,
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
        val remoteViews = widget.compose(context = targetContext, size = size)
        val parent = FrameLayout(targetContext)
        val inflated = remoteViews.apply(targetContext, parent)
        val density = targetContext.resources.displayMetrics.density
        val widthPx = (size.width.value * density).toInt()
        val heightPx = (size.height.value * density).toInt()
        inflated.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        inflated.layout(0, 0, widthPx, heightPx)
        return inflated
    }

    private fun configuredContext(locale: Locale, fontScale: Float): Context {
        val config = Configuration(context.resources.configuration).apply {
            setLocale(locale)
            this.fontScale = fontScale
        }
        return context.createConfigurationContext(config)
    }

    private fun boundsInRoot(view: View, root: View): Rect {
        var left = view.left
        var top = view.top
        var parent = view.parent
        while (parent is View && parent !== root) {
            left += parent.left
            top += parent.top
            parent = parent.parent
        }
        return Rect(left, top, left + view.width, top + view.height)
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

    private fun assertAllClickableTargetsAtLeast48dp(root: View, targetContext: Context = context) {
        val density = targetContext.resources.displayMetrics.density
        val minPx = (48f * density).toInt()
        val clickables = collectClickableViews(root)
        assertTrue("Expected at least one clickable view", clickables.isNotEmpty())
        clickables.forEach { target ->
            val bounds = boundsInRoot(target, root)
            assertTrue(
                "Clickable view ${target.javaClass.simpleName} width ${target.width}px < ${minPx}px (48dp)",
                target.width >= minPx,
            )
            assertTrue(
                "Clickable view ${target.javaClass.simpleName} height ${target.height}px < ${minPx}px (48dp)",
                target.height >= minPx,
            )
            assertTrue(
                "Clickable view ${target.javaClass.simpleName} bounds $bounds clipped outside root (0,0,${root.width},${root.height})",
                bounds.left >= 0 && bounds.top >= 0 && bounds.right <= root.width && bounds.bottom <= root.height,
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

    @Test
    fun `expanded populated widget at 140dp without error fits one unclipped row with 48dp targets`() = runTest {
        val state = FastMaskWidgetState.Populated(
            masks = listOf(
                FastMaskWidgetMaskItem(id = "1", label = "Fastmail", email = "fast@example.com"),
                FastMaskWidgetMaskItem(id = "2", label = "GitHub", email = "dev@example.com"),
            ),
            cachedAt = null,
        )
        val root = inflateWidget(FastMaskWidget.EXPANDED_SIZE) {
            FastMaskWidgetContent(state)
        }

        val texts = collectTexts(root)
        assertTrue("Expected first row to render at 140dp without error", "Fastmail" in texts)
        assertFalse("Expected second row to be omitted at 140dp", "GitHub" in texts)
        // Header (title + refresh + custom + icon-only New mask) + 1 row (open + copy) = 6 clickables
        assertEquals(6, collectClickableViews(root).size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `expanded populated widget at 140dp with error omits rows so all 48dp targets stay reachable`() = runTest {
        val state = FastMaskWidgetState.Populated(
            masks = listOf(
                FastMaskWidgetMaskItem(id = "1", label = "Fastmail", email = "fast@example.com"),
            ),
            cachedAt = null,
            refreshStatus = WidgetRefreshStatus(
                isRefreshing = false,
                error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            ),
        )
        val root = inflateWidget(FastMaskWidget.EXPANDED_SIZE) {
            FastMaskWidgetContent(state)
        }

        val texts = collectTexts(root)
        assertTrue("Expected inline error retry action", context.getString(R.string.error_retry) in texts)
        assertFalse("Expected mask rows to be omitted at 140dp with error banner", "Fastmail" in texts)
        // Header (4) + error strip Retry (1) = 5 clickables, zero clipped rows
        assertEquals(5, collectClickableViews(root).size)
        assertFalse(hasNestedClickable(root))
        assertAllClickableTargetsAtLeast48dp(root)
    }

    @Test
    fun `widget uses exact host bounds and adapts row count across resizes`() = runTest {
        assertEquals(SizeMode.Exact, FastMaskWidget().sizeMode)

        val state = FastMaskWidgetState.Populated(
            masks = listOf(
                FastMaskWidgetMaskItem(id = "1", label = "One", email = "one@example.com"),
                FastMaskWidgetMaskItem(id = "2", label = "Two", email = "two@example.com"),
                FastMaskWidgetMaskItem(id = "3", label = "Three", email = "three@example.com"),
            ),
            cachedAt = null,
            refreshStatus = WidgetRefreshStatus(
                isRefreshing = false,
                error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            ),
        )

        // Compact 2x1 -> quick-create pill (2 clickables)
        val compactRoot = inflateWidget(FastMaskWidget.COMPACT_SIZE) {
            FastMaskWidgetContent(state)
        }
        assertEquals(2, collectClickableViews(compactRoot).size)
        assertAllClickableTargetsAtLeast48dp(compactRoot)

        // Resized to 250x140 (minimum expanded with error) -> 0 rows, 5 clickables
        val minExpandedRoot = inflateWidget(DpSize(250.dp, 140.dp)) {
            FastMaskWidgetContent(state)
        }
        assertFalse("One" in collectTexts(minExpandedRoot))
        assertEquals(5, collectClickableViews(minExpandedRoot).size)
        assertAllClickableTargetsAtLeast48dp(minExpandedRoot)

        // Resized to 250x204 (error + 1 row fits) -> 1 row, 7 clickables
        val oneRowRoot = inflateWidget(DpSize(250.dp, 204.dp)) {
            FastMaskWidgetContent(state)
        }
        val oneRowTexts = collectTexts(oneRowRoot)
        assertTrue("One" in oneRowTexts)
        assertFalse("Two" in oneRowTexts)
        assertEquals(7, collectClickableViews(oneRowRoot).size)
        assertAllClickableTargetsAtLeast48dp(oneRowRoot)

        // Resized to 320x280 (error + 2 rows fit) -> 2 rows, 9 clickables
        val twoRowRoot = inflateWidget(DpSize(320.dp, 280.dp)) {
            FastMaskWidgetContent(state)
        }
        val twoRowTexts = collectTexts(twoRowRoot)
        assertTrue("One" in twoRowTexts)
        assertTrue("Two" in twoRowTexts)
        assertFalse("Three" in twoRowTexts)
        assertEquals(9, collectClickableViews(twoRowRoot).size)
        assertAllClickableTargetsAtLeast48dp(twoRowRoot)
    }

    @Test
    fun `narrow expanded widget under large font scale and long locale keeps all 48dp targets reachable`() = runTest {
        val wideLocaleContext = configuredContext(locale = Locale.GERMAN, fontScale = 1.5f)
        val state = FastMaskWidgetState.Populated(
            masks = listOf(
                FastMaskWidgetMaskItem(id = "1", label = "Fastmail", email = "fast@example.com"),
            ),
            cachedAt = null,
            refreshStatus = WidgetRefreshStatus(
                isRefreshing = false,
                error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
            ),
        )

        val error140Root = inflateWidget(FastMaskWidget.EXPANDED_SIZE, targetContext = wideLocaleContext) {
            FastMaskWidgetContent(state)
        }
        assertFalse("Fastmail" in collectTexts(error140Root))
        assertFalse(hasNestedClickable(error140Root))
        assertAllClickableTargetsAtLeast48dp(error140Root, targetContext = wideLocaleContext)

        val error220Root = inflateWidget(DpSize(250.dp, 220.dp), targetContext = wideLocaleContext) {
            FastMaskWidgetContent(state)
        }
        assertTrue("Fastmail" in collectTexts(error220Root))
        assertFalse(hasNestedClickable(error220Root))
        assertAllClickableTargetsAtLeast48dp(error220Root, targetContext = wideLocaleContext)
    }

    @Test
    fun `expanded empty, create-only, and status states at 140dp keep all 48dp targets unclipped`() = runTest {
        val states = listOf(
            FastMaskWidgetState.Empty(),
            FastMaskWidgetState.Empty(
                refreshStatus = WidgetRefreshStatus(
                    isRefreshing = false,
                    error = WidgetRefreshError(R.string.error_network, WidgetRefreshErrorAction.RETRY),
                ),
            ),
            FastMaskWidgetState.CreateOnly,
            FastMaskWidgetState.Locked,
            FastMaskWidgetState.SignedOut,
            FastMaskWidgetState.Demo,
        )

        states.forEach { state ->
            val root = inflateWidget(FastMaskWidget.EXPANDED_SIZE) {
                FastMaskWidgetContent(state)
            }
            assertFalse("Unexpected nested clickable for $state at 140dp", hasNestedClickable(root))
            assertAllClickableTargetsAtLeast48dp(root)
        }
    }
}
