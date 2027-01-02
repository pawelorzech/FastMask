package com.fastmask.ui.widget

import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.util.SizeF
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.CachedSnapshotUpdate
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class FastMaskWidgetSizeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private data class TestGlanceId(val id: Int) : GlanceId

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

    @Test
    fun `active compact composition resized to expanded after skipped cache update shows latest entries without another event`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val baseTime = Instant.parse("2026-10-01T12:00:00Z")
        val initialMask = mask(
            id = "m-1",
            email = "old@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "old.example",
            createdAt = baseTime,
            lastMessageAt = baseTime,
        )
        val latestMask = mask(
            id = "m-2",
            email = "latest@fastmail.com",
            state = EmailState.ENABLED,
            forDomain = "latest.example",
            createdAt = baseTime.plusSeconds(120),
            lastMessageAt = baseTime.plusSeconds(120),
        )
        val repo = FakeMaskedEmailRepository(
            cached = CachedMasks(masks = listOf(initialMask), cachedAt = baseTime),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val appLockSetting = FakeAppLockSetting()
        val widgetSetting = FakeWidgetSetting(show = true)
        val pinnedRepo = FakePinnedMasksRepository()

        val w1 = TestGlanceId(1)
        var placed = listOf(PlacedWidget(w1, WidgetSizeClass.COMPACT))
        val updatedIds = mutableListOf<GlanceId>()
        lateinit var updater: FastMaskWidgetUpdater
        val loader = FastMaskWidgetStateLoader(
            appLockSetting = appLockSetting,
            sessionRepository = sessionRepo,
            maskedEmailRepository = repo,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            refreshStatusProvider = { updater.currentRefreshStatus() },
        )
        updater = FastMaskWidgetUpdater(
            appScope = backgroundScope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = pinnedRepo,
            loadState = loader::loadState,
            placedWidgets = { placed },
            updateWidget = { updatedIds += it },
            formatUpdatedLabel = { "Updated ${it.epochSecond}" },
        )

        updater.startObserving()
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        assertEquals(listOf(w1), updatedIds)

        val initialSnapshot = requireNotNull(updater.publishedState.value)
        var widgetSize by mutableStateOf(FastMaskWidget.COMPACT_SIZE)
        var renderedExpanded = false
        var renderedState: FastMaskWidgetState = initialSnapshot.state

        composeRule.setContent {
            CompositionLocalProvider(LocalSize provides widgetSize) {
                FastMaskWidgetSessionContent(
                    initialState = initialSnapshot.state,
                    initialVersion = initialSnapshot.version,
                    refreshVersionFlow = updater.refreshVersion,
                    publishedStateProvider = { updater.publishedState.value },
                    loadState = loader::loadState,
                ) { state ->
                    renderedExpanded = isExpandedWidgetSize(LocalSize.current)
                    renderedState = state
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(false, renderedExpanded)
        assertEquals(
            listOf("old.example"),
            (renderedState as FastMaskWidgetState.Populated).masks.map { it.label },
        )

        // Cache changes while compact widget is active -> compact dispatch skipped.
        updatedIds.clear()
        repo.cached = CachedMasks(masks = listOf(latestMask), cachedAt = baseTime.plusSeconds(120))
        repo.emitCachedSnapshotUpdate(CachedSnapshotUpdate.CONTENT)
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        composeRule.waitForIdle()

        assertTrue(updatedIds.isEmpty())
        assertEquals(1L, updater.refreshVersion.value)

        // Resize in place (existing running session updates LocalSize without restarting provideGlance)
        // and no further cache/repository events arrive.
        placed = listOf(PlacedWidget(w1, WidgetSizeClass.EXPANDED))
        updater.onWidgetTopologyChanged()
        composeRule.runOnIdle {
            widgetSize = FastMaskWidget.EXPANDED_SIZE
        }
        composeRule.waitForIdle()

        assertEquals(true, renderedExpanded)
        assertEquals(
            listOf("latest.example"),
            (renderedState as FastMaskWidgetState.Populated).masks.map { it.label },
        )

        // Settling the topology-change refresh also updates version and dispatches the expanded widget.
        advanceTimeBy(FastMaskWidgetUpdater.DEFAULT_DEBOUNCE_WINDOW_MS)
        runCurrent()
        composeRule.waitForIdle()

        assertEquals(listOf(w1), updatedIds)
        assertEquals(2L, updater.refreshVersion.value)
        assertEquals(
            listOf("latest.example"),
            (renderedState as FastMaskWidgetState.Populated).masks.map { it.label },
        )
    }
}
