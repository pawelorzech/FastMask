package com.fastmask.ui.list

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.util.RelativeTime
import com.fastmask.ui.util.RelativeTimeBucket
import com.fastmask.ui.util.RelativeTimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskListRecompositionUiTest {

    @get:Rule(order = 0)
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>(
        ComposeUiTestConfig(effectContext = mainDispatcherRule.dispatcher),
    )

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun mask(
        id: String,
        email: String,
        domain: String,
        moment: Instant,
        state: EmailState = EmailState.ENABLED,
    ): MaskedEmail = MaskedEmail(
        id = id,
        email = email,
        state = state,
        forDomain = domain,
        description = null,
        createdBy = null,
        url = null,
        emailPrefix = null,
        createdAt = moment,
        lastMessageAt = moment,
    )

    @Suppress("DEPRECATION")
    private class CountingResources(delegate: Resources) : Resources(
        delegate.assets,
        delegate.displayMetrics,
        delegate.configuration,
    ) {
        var copyLabelReads = 0
        var todaySectionReads = 0

        override fun getString(id: Int): String {
            if (id == R.string.list_copy_action) copyLabelReads++
            if (id == R.string.list_section_today) todaySectionReads++
            return super.getString(id)
        }
    }

    private fun createViewModel(
        emails: List<MaskedEmail>,
        initialSort: MaskSort = MaskSort.DEFAULT,
        nowMs: () -> Long,
    ): MaskedEmailListViewModel {
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = FakeMaskedEmailRepository(emails = emails),
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(initialSort),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        viewModel.clockMillis = nowMs
        return viewModel
    }

    @Test
    fun typingMultipleCharactersIntoSearchFieldTriggersZeroMaskRowRecompositionsBeforeDebounce() {
        val base = Instant.parse("2026-06-15T12:00:00Z")
        val emails = listOf(
            mask("m1", "alpha.github@fastmail.com", "github.com", base.minusSeconds(600)),
            mask("m2", "bravo.bank@fastmail.com", "bank.example", base.minusSeconds(1_200)),
            mask("m3", "charlie.shop@fastmail.com", "shop.example", base.minusSeconds(1_800)),
        )
        val viewModel = createViewModel(emails) { base.toEpochMilli() }
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val countingResources = CountingResources(baseContext.resources)
        val countingContext = object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = countingResources
        }

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(
                    LocalContext provides countingContext,
                    LocalResources provides countingResources,
                ) {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        val initialRowReads = countingResources.copyLabelReads
        val initialSectionReads = countingResources.todaySectionReads
        assertTrue("Expected initial MaskRow compositions, got $initialRowReads", initialRowReads >= 3)
        assertTrue("Expected initial section header composition, got $initialSectionReads", initialSectionReads >= 1)

        // Type multiple characters within the 150 ms debounce window.
        val searchNode = composeRule.onNodeWithContentDescription(string(R.string.email_list_search_placeholder))
        for (ch in listOf("g", "i", "t")) {
            searchNode.performTextInput(ch)
            mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(20L)
            mainDispatcherRule.dispatcher.scheduler.runCurrent()
            composeRule.waitForIdle()
        }

        assertEquals("git", viewModel.searchQuery.value)
        assertEquals("", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(
            "Typing before debounce must trigger zero MaskRow recompositions",
            initialRowReads,
            countingResources.copyLabelReads,
        )
        assertEquals(
            "Typing before debounce must trigger zero MaskList section recompositions",
            initialSectionReads,
            countingResources.todaySectionReads,
        )

        // Once the 150 ms debounce elapses, the list filters once to the matching row.
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.SEARCH_DEBOUNCE_MS)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals("git", viewModel.uiState.value.appliedSearchQuery)
        assertEquals(listOf("m1"), viewModel.uiState.value.filteredEmails.map { it.id })
        composeRule.onNodeWithText("alpha.github@fastmail.com").assertIsDisplayed()
    }

    @Test
    fun togglingOneRowInSelectionModeRecomposesOnlyTheToggledMaskRow() {
        val base = Instant.parse("2026-06-15T12:00:00Z")
        val emails = listOf(
            mask("m1", "first.mask@fastmail.com", "one.example", base.minusSeconds(600)),
            mask("m2", "second.mask@fastmail.com", "two.example", base.minusSeconds(1_200)),
            mask("m3", "third.mask@fastmail.com", "three.example", base.minusSeconds(1_800)),
        )
        val viewModel = createViewModel(emails) { base.toEpochMilli() }
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val countingResources = CountingResources(baseContext.resources)
        val countingContext = object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = countingResources
        }

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(
                    LocalContext provides countingContext,
                    LocalResources provides countingResources,
                ) {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        // Enter selection mode with m1 selected and let selection mode layout settle.
        composeRule.runOnIdle { viewModel.enterSelectionMode("m1") }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        val readsBeforeToggle = countingResources.copyLabelReads

        // Tap m2 to select it: only m2's MaskRow should recompose; m1 and m3 must skip.
        composeRule.onNodeWithText("second.mask@fastmail.com").performClick()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(setOf("m1", "m2"), viewModel.uiState.value.selectedIds)
        assertEquals(
            "Selecting one row must recompose only the toggled MaskRow and skip unchanged visible rows",
            1,
            countingResources.copyLabelReads - readsBeforeToggle,
        )

        val readsAfterSelect = countingResources.copyLabelReads

        // Tap m2 again to deselect it: again only m2's MaskRow should recompose.
        composeRule.onNodeWithText("second.mask@fastmail.com").performClick()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(setOf("m1"), viewModel.uiState.value.selectedIds)
        assertEquals(
            "Deselecting one row must recompose only the toggled MaskRow and skip unchanged visible rows",
            1,
            countingResources.copyLabelReads - readsAfterSelect,
        )
    }

    @Test
    fun minuteBoundaryTickUpdatesRelativeTimeLabelViaPipeline() {
        val base = Instant.parse("2026-06-15T12:00:00Z")
        var nowMs = base.toEpochMilli()
        val recentMask = mask("m1", "recent.mask@fastmail.com", "example.com", base.minusSeconds(30))
        val viewModel = createViewModel(listOf(recentMask)) { nowMs }

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = viewModel,
                )
            }
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialNowSec = viewModel.nowSec.value
        assertEquals(base.epochSecond, initialNowSec)
        val justNowLabel = RelativeTime.format(context, RelativeTimeBucket(RelativeTimeUnit.JUST_NOW, 0))
        composeRule.onNodeWithText(justNowLabel, substring = true).assertIsDisplayed()

        // Advance clock by 60 seconds and trigger the minute-aligned pipeline tick.
        nowMs = base.plusSeconds(60L).toEpochMilli()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(base.epochSecond + 60L, viewModel.nowSec.value)
        val oneMinAgoLabel = RelativeTime.format(context, RelativeTimeBucket(RelativeTimeUnit.MINUTES, 1))
        composeRule.onNodeWithText(oneMinAgoLabel, substring = true).assertIsDisplayed()
    }

    @Test
    fun minuteBoundaryTickUpdatesRelativeTimeLabelForNonDateSortWithoutRegrouping() {
        val base = Instant.parse("2026-06-15T12:00:00Z")
        var nowMs = base.toEpochMilli()
        val recentMask = mask("m1", "alpha.recent@fastmail.com", "example.com", base.minusSeconds(30))
        val olderMask = mask("m2", "bravo.older@fastmail.com", "archive.example", base.minusSeconds(3 * 86_400L))
        val viewModel = createViewModel(
            emails = listOf(recentMask, olderMask),
            initialSort = MaskSort(MaskSortField.EMAIL_ADDRESS, SortDirection.ASCENDING),
        ) { nowMs }

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    viewModel = viewModel,
                )
            }
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(MaskSortField.EMAIL_ADDRESS, viewModel.uiState.value.sort.field)
        assertEquals(base.epochSecond, viewModel.nowSec.value)
        val justNowLabel = RelativeTime.format(context, RelativeTimeBucket(RelativeTimeUnit.JUST_NOW, 0))
        composeRule.onNodeWithText(justNowLabel, substring = true).assertIsDisplayed()

        val uiStateBeforeTick = viewModel.uiState.value
        val sectionsBeforeTick = uiStateBeforeTick.sections

        // Advance clock by 60 seconds and trigger the minute-aligned pipeline tick.
        nowMs = base.plusSeconds(60L).toEpochMilli()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(base.epochSecond + 60L, viewModel.nowSec.value)
        val oneMinAgoLabel = RelativeTime.format(context, RelativeTimeBucket(RelativeTimeUnit.MINUTES, 1))
        composeRule.onNodeWithText(oneMinAgoLabel, substring = true).assertIsDisplayed()
        assertSame(
            "Minute tick under non-date sort must not re-emit uiState",
            uiStateBeforeTick,
            viewModel.uiState.value,
        )
        assertSame(
            "Minute tick under non-date sort must not regroup sections",
            sectionsBeforeTick,
            viewModel.uiState.value.sections,
        )
    }

    @Test
    fun minuteBoundaryTickTriggersZeroSectionAndUnchangedRowRecompositionsWhileUpdatingRecentRow() {
        val base = Instant.parse("2026-06-15T12:00:00Z")
        var nowMs = base.toEpochMilli()
        val recentMask = mask("m1", "recent.mask@fastmail.com", "one.example", base.minusSeconds(30))
        val olderMask1 = mask("m2", "older1.mask@fastmail.com", "two.example", base.minusSeconds(3 * 3_600L))
        val olderMask2 = mask("m3", "older2.mask@fastmail.com", "three.example", base.minusSeconds(4 * 3_600L))
        val viewModel = createViewModel(listOf(recentMask, olderMask1, olderMask2)) { nowMs }
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val countingResources = CountingResources(baseContext.resources)
        val countingContext = object : ContextWrapper(baseContext) {
            override fun getResources(): Resources = countingResources
        }

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(
                    LocalContext provides countingContext,
                    LocalResources provides countingResources,
                ) {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = {},
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        val justNowLabel = RelativeTime.format(baseContext, RelativeTimeBucket(RelativeTimeUnit.JUST_NOW, 0))
        composeRule.onNodeWithText(justNowLabel, substring = true).assertIsDisplayed()

        val initialRowReads = countingResources.copyLabelReads
        val initialSectionReads = countingResources.todaySectionReads
        val uiStateBeforeTick = viewModel.uiState.value
        assertTrue("Expected initial MaskRow compositions, got $initialRowReads", initialRowReads >= 3)
        assertTrue("Expected initial SectionHeader composition, got $initialSectionReads", initialSectionReads >= 1)

        // Advance clock by 60 seconds: recentMask transitions JUST_NOW -> 1m; older masks keep 3h/4h.
        nowMs = base.plusSeconds(60L).toEpochMilli()
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(MaskedEmailListViewModel.MINUTE_MS)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        composeRule.waitForIdle()

        assertEquals(base.epochSecond + 60L, viewModel.nowSec.value)
        val oneMinAgoLabel = RelativeTime.format(baseContext, RelativeTimeBucket(RelativeTimeUnit.MINUTES, 1))
        composeRule.onNodeWithText(oneMinAgoLabel, substring = true).assertIsDisplayed()
        assertSame(
            "Non-boundary minute tick under date sort must not re-emit uiState",
            uiStateBeforeTick,
            viewModel.uiState.value,
        )
        assertEquals(
            "Minute tick must trigger zero SectionHeader recompositions",
            initialSectionReads,
            countingResources.todaySectionReads,
        )
        assertEquals(
            "Minute tick must recompose only the one row whose RelativeTimeBucket changed",
            1,
            countingResources.copyLabelReads - initialRowReads,
        )
    }

    @Test
    fun sourceGuardsVerifyNoDuplicateTimerInMaskListAndNoComposeImportsInViewModel() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val appDir = if (File(cwd, "src/main/AndroidManifest.xml").isFile) cwd else File(cwd, "app")

        val maskListSource = File(appDir, "src/main/java/com/fastmask/ui/list/MaskList.kt").readText()
        assertFalse(
            "MaskList.kt must not launch its own LaunchedEffect timer loop",
            maskListSource.contains("LaunchedEffect"),
        )
        assertFalse(
            "MaskList.kt must not define RELATIVE_TIME_REFRESH_MS",
            maskListSource.contains("RELATIVE_TIME_REFRESH_MS"),
        )

        val viewModelSource = File(appDir, "src/main/java/com/fastmask/ui/list/MaskedEmailListViewModel.kt").readText()
        assertFalse(
            "MaskedEmailListViewModel.kt must stay free of Compose runtime imports",
            viewModelSource.contains("import androidx.compose."),
        )
    }
}
