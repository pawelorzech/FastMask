package com.fastmask.ui.list

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.testutil.mask
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskedEmailListLifecycleUiTest {

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(effectContext = mainDispatcherRule.dispatcher),
    )

    @Test
    fun observeMinuteTickStopsAfterOnStopAndResumesOnOnStart() {
        var nowMs = Instant.parse("2026-06-15T12:00:00Z").toEpochMilli()
        val maskNearBoundary = mask(
            id = "boundary",
            // 23 hours 59 minutes 30 seconds before 12:00:00Z -> TODAY at 12:00:00Z, THIS_WEEK at 12:01:00Z.
            createdAt = Instant.ofEpochMilli(nowMs).minusSeconds(24 * 3_600L - 30L),
        )
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = FakeMaskedEmailRepository(emails = listOf(maskNearBoundary)),
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        viewModel.clockMillis = { nowMs }
        viewModel.refreshMaskedEmails()
        mainDispatcherRule.dispatcher.scheduler.advanceUntilIdle()

        val lifecycleOwner = TestLifecycleOwner(Lifecycle.State.STARTED)
        var latestState: MaskedEmailListUiState? = null

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                latestState = uiState
            }
        }
        composeRule.waitForIdle()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(
            listOf(MaskTimeSection.TODAY.titleRes),
            latestState?.sections?.map { it.titleRes },
        )

        // Backgrounding triggers ON_STOP; collectAsStateWithLifecycle drops the _uiState collector,
        // so observeMinuteTick() cancels its 60-second loop.
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        nowMs += MaskedEmailListViewModel.MINUTE_MS
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS * 2)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(
            listOf(MaskTimeSection.TODAY.titleRes),
            viewModel.uiState.value.sections.map { it.titleRes },
        )

        // Returning to foreground triggers ON_START; collectAsStateWithLifecycle resubscribes and
        // observeMinuteTick() immediately ticks with the current clock.
        composeRule.runOnIdle {
            lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(
            listOf(MaskTimeSection.THIS_WEEK.titleRes),
            latestState?.sections?.map { it.titleRes },
        )
    }

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }
        override val lifecycle: Lifecycle = registry
    }
}
