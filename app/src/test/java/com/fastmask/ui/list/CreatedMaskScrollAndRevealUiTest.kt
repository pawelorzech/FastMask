package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SortDirection
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CreatedMaskScrollAndRevealUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val appContext: Context
        get() = ApplicationProvider.getApplicationContext()

    private val now: Instant = Instant.now()

    @Test
    fun createdMaskScrollsBelowPinnedSectionIntoView() {
        val pinnedMasks = (1..25).map { idx ->
            mask(
                id = "pin-$idx",
                email = "pinned$idx@fastmail.com",
                forDomain = "pinned$idx.com",
                createdAt = now.minusSeconds(idx * 60L),
            )
        }
        val newMask = mask(
            id = "fresh-1",
            email = "fresh.below.pins@fastmail.com",
            forDomain = "fresh.com",
            createdAt = now,
        )
        val repo = FakeMaskedEmailRepository(emails = pinnedMasks + newMask)
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(initial = pinnedMasks.map { it.id }.toSet()),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        var pendingResult by mutableStateOf<ListResult?>(
            ListResult.Created(
                email = newMask.email,
                session = Session.ACCOUNT,
                accountGeneration = 0L,
                accountOwner = null,
                processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(newMask.email).assertIsDisplayed()
    }

    @Test
    fun createdMaskUnderLastMessageDescendingScrollsToNeverUsedSection() {
        val usedMasks = (1..25).map { idx ->
            mask(
                id = "used-$idx",
                email = "used$idx@fastmail.com",
                forDomain = "used$idx.com",
                createdAt = now.minusSeconds(90 * 86_400L),
                lastMessageAt = now.minusSeconds(idx * 60L),
            )
        }
        val newMask = mask(
            id = "fresh-never-used",
            email = "fresh.never.used@fastmail.com",
            forDomain = "neverused.com",
            createdAt = now,
            lastMessageAt = null,
        )
        val repo = FakeMaskedEmailRepository(emails = usedMasks + newMask)
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(
                initial = MaskSort(MaskSortField.LAST_MESSAGE, SortDirection.DESCENDING),
            ),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        var pendingResult by mutableStateOf<ListResult?>(
            ListResult.Created(
                email = newMask.email,
                session = Session.ACCOUNT,
                accountGeneration = 0L,
                accountOwner = null,
                processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText(newMask.email).assertIsDisplayed()
    }

    @Test
    fun createdMaskHiddenByFilterOffersShowAllAndRevealsWhenClicked() {
        val disabledMasks = (1..3).map { idx ->
            mask(
                id = "off-$idx",
                email = "disabled$idx@fastmail.com",
                forDomain = "disabled$idx.com",
                state = EmailState.DISABLED,
                createdAt = now.minusSeconds(idx * 60L),
            )
        }
        val newMask = mask(
            id = "fresh-active",
            email = "fresh.active@fastmail.com",
            forDomain = "active.com",
            state = EmailState.ENABLED,
            createdAt = now,
        )
        val repo = FakeMaskedEmailRepository(emails = disabledMasks + newMask)
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        viewModel.onFilterChange(EmailFilter.DISABLED)

        var pendingResult by mutableStateOf<ListResult?>(
            ListResult.Created(
                email = newMask.email,
                session = Session.ACCOUNT,
                accountGeneration = 0L,
                accountOwner = null,
                processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
            ),
        )

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        // Active filter is preserved until the user invokes Show all.
        assertEquals(EmailFilter.DISABLED, viewModel.uiState.value.selectedFilter)
        composeRule.onNodeWithText(newMask.email).assertDoesNotExist()

        val showAllLabel = appContext.getString(R.string.email_list_show_all)
        composeRule.onNodeWithText(showAllLabel).assertIsDisplayed().performClick()

        composeRule.waitForIdle()
        assertEquals(EmailFilter.ALL, viewModel.uiState.value.selectedFilter)
        assertEquals("", viewModel.searchQuery.value)
        composeRule.onNodeWithText(newMask.email).assertIsDisplayed()
    }

    @Test
    fun createdMaskHiddenBySearchQueryDoesNotScrollToTopAndRevealsOnShowAll() {
        val matchingMasks = (1..25).map { idx ->
            mask(
                id = "alpha-$idx",
                email = "alpha$idx@fastmail.com",
                forDomain = "alpha$idx.com",
                createdAt = now.minusSeconds(idx * 60L),
            )
        }
        val newMask = mask(
            id = "fresh-beta",
            email = "fresh.beta@fastmail.com",
            forDomain = "beta.com",
            createdAt = now,
        )
        val repo = FakeMaskedEmailRepository(emails = matchingMasks + newMask)
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(mapOf("search_query" to "alpha")),
            defaultDispatcher = Dispatchers.Unconfined,
        )

        var pendingResult by mutableStateOf<ListResult?>(null)

        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailListScreen(
                    onNavigateToCreate = {},
                    onNavigateToDetail = {},
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    pendingResult = pendingResult,
                    onResultConsumed = { pendingResult = null },
                    viewModel = viewModel,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.runOnIdle {
            pendingResult = ListResult.Created(
                email = newMask.email,
                session = Session.ACCOUNT,
                accountGeneration = 0L,
                accountOwner = null,
                processNonce = com.fastmask.quickmask.QuickMaskProcessSession.nonce,
            )
        }
        composeRule.waitForIdle()

        // Search query is preserved and new mask is hidden until Show all is tapped.
        assertEquals("alpha", viewModel.searchQuery.value)
        composeRule.onNodeWithText(newMask.email).assertDoesNotExist()

        val showAllLabel = appContext.getString(R.string.email_list_show_all)
        composeRule.onNodeWithText(showAllLabel).assertIsDisplayed().performClick()

        composeRule.waitForIdle()
        assertEquals("", viewModel.searchQuery.value)
        assertEquals(EmailFilter.ALL, viewModel.uiState.value.selectedFilter)
        composeRule.onNodeWithText(newMask.email).assertIsDisplayed()
    }
}
