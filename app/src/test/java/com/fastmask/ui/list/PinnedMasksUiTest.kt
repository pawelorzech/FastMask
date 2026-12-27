package com.fastmask.ui.list

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class PinnedMasksUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun pinnedChipMatcher(): SemanticsMatcher {
        val label = string(R.string.filter_pinned)
        return (hasText(label, substring = true) or hasContentDescription(label, substring = true)) and
            isToggleable()
    }

    private fun pinnedSectionHeaderMatcher() =
        hasText(string(R.string.list_section_pinned)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun pinnedFilterChipSelectsPinnedMasksAndShowsSectionHeaderWhenAllSelected() {
        val now = Instant.now()
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now),
            mask("m2", state = EmailState.DISABLED, createdAt = now.minusSeconds(60), lastMessageAt = now.minusSeconds(60)),
        )
        val pinnedIds = setOf("m2")

        composeRule.setContent {
            FastMaskTheme {
                var selectedFilter by remember { mutableStateOf(EmailFilter.ALL) }
                val state = remember(selectedFilter) {
                    MaskedEmailListUiState(
                        emails = masks,
                        pinnedIds = pinnedIds,
                        selectedFilter = selectedFilter,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    queryActions = ListQueryActions(
                        onFilterSelect = { selectedFilter = it },
                    ),
                )
            }
        }

        // Leading Pinned section header appears when All is selected and m2 is pinned.
        composeRule.onNode(pinnedSectionHeaderMatcher()).assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed()

        // Tap Pinned filter chip: shows only pinned mask, hides unpinned mask, and omits duplicate Pinned header.
        composeRule.onNode(pinnedChipMatcher()).performClick()
        composeRule.onNode(pinnedChipMatcher()).assertIsOn()
        composeRule.onNodeWithText("m2@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithText("m1@fastmail.com").assertDoesNotExist()
        composeRule.onNode(pinnedSectionHeaderMatcher()).assertDoesNotExist()
    }

    @Test
    fun zeroPinnedMasksHidesPinnedChipWhenAllSelected() {
        val now = Instant.now()
        val masks = listOf(mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now))

        composeRule.setContent {
            FastMaskTheme {
                val state = MaskedEmailListUiState(
                    emails = masks,
                    pinnedIds = emptySet(),
                    selectedFilter = EmailFilter.ALL,
                )
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                )
            }
        }

        composeRule.onNode(pinnedChipMatcher()).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.filter_all)) and isToggleable()).assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.filter_enabled)) and isToggleable()).assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.filter_disabled)) and isToggleable()).assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.filter_deleted)) and isToggleable()).assertIsDisplayed()
    }

    @Test
    fun emptyPinnedFilterShowsPinningGuidanceAndShowAllResetsFilterAndHidesChip() {
        val now = Instant.now()
        val masks = listOf(mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now))
        var lastSelectedFilter = EmailFilter.PINNED

        composeRule.setContent {
            FastMaskTheme {
                var selectedFilter by remember { mutableStateOf(EmailFilter.PINNED) }
                val state = remember(selectedFilter) {
                    MaskedEmailListUiState(
                        emails = masks,
                        pinnedIds = emptySet(),
                        selectedFilter = selectedFilter,
                    )
                }
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                    queryActions = ListQueryActions(
                        onFilterSelect = { filter ->
                            lastSelectedFilter = filter
                            selectedFilter = filter
                        },
                    ),
                )
            }
        }

        // Pinned chip remains visible while selected, even with 0 pinned masks.
        composeRule.onNode(pinnedChipMatcher()).assertIsDisplayed().assertIsOn()
        // Dedicated PushPin empty state with guidance replaces generic SearchOff No matches.
        composeRule.onNodeWithText(string(R.string.email_list_no_pinned_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_no_pinned_body)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_no_matches)).assertDoesNotExist()

        composeRule.onNodeWithText(string(R.string.email_list_show_all)).assertIsDisplayed().performClick()

        assertEquals(EmailFilter.ALL, lastSelectedFilter)
        composeRule.onNodeWithText("m1@fastmail.com").assertIsDisplayed()
        composeRule.onNode(pinnedChipMatcher()).assertDoesNotExist()
    }

    @Test
    fun pinnedFilterWithSearchQueryUsesSearchNoMatchesInsteadOfPinningGuidance() {
        val now = Instant.now()
        val masks = listOf(mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now))

        composeRule.setContent {
            FastMaskTheme {
                val state = MaskedEmailListUiState(
                    emails = masks,
                    pinnedIds = setOf("m1"),
                    selectedFilter = EmailFilter.PINNED,
                    appliedSearchQuery = "nonexistent",
                )
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.email_list_no_matches)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_list_no_pinned_title)).assertDoesNotExist()
    }

    @Test
    fun searchQueryWithZeroPinnedHitsKeepsPinnedChipVisibleWhenAccountHasPinnedMasks() {
        val now = Instant.now()
        val masks = listOf(
            mask("m1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now),
            mask("m2", state = EmailState.ENABLED, createdAt = now.minusSeconds(60), lastMessageAt = now.minusSeconds(60)),
        )

        composeRule.setContent {
            FastMaskTheme {
                val state = MaskedEmailListUiState(
                    emails = masks,
                    pinnedIds = setOf("m2"),
                    appliedSearchQuery = "m1",
                    selectedFilter = EmailFilter.ALL,
                )
                MaskedEmailListContent(
                    uiState = state,
                    snackbarHostState = remember { SnackbarHostState() },
                    listState = rememberLazyListState(),
                )
            }
        }

        // Account pinned count is 1, even though query "m1" has 0 pinned hits.
        composeRule.onNode(pinnedChipMatcher()).assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactPinnedChipPreservesAllCountsAndRadioSemanticsOn411dpPortrait() {
        val counts = mapOf(
            EmailFilter.ALL to 120,
            EmailFilter.PINNED to 12,
            EmailFilter.ENABLED to 95,
            EmailFilter.DISABLED to 15,
            EmailFilter.DELETED to 10,
        )

        composeRule.setContent {
            FastMaskTheme {
                Box(Modifier.width(411.dp).testTag("host")) {
                    FilterGroup(
                        selected = EmailFilter.ALL,
                        counts = counts,
                        onSelect = {},
                    )
                }
            }
        }

        val host = composeRule.onNodeWithTag("host").fetchSemanticsNode().boundsInRoot
        val gutterPx = host.width * 16f / 411f

        val pinnedNode = composeRule.onNode(pinnedChipMatcher()).fetchSemanticsNode()
        val pinnedLabel = string(R.string.filter_pinned)
        val pinnedTexts = pinnedNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        val pinnedDescriptions = pinnedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals(Role.RadioButton, pinnedNode.config.getOrNull(SemanticsProperties.Role))
        assertTrue(
            "Pinned chip should announce '$pinnedLabel' via text or contentDescription: texts=$pinnedTexts, cd=$pinnedDescriptions",
            pinnedLabel in pinnedTexts || pinnedLabel in pinnedDescriptions,
        )
        assertTrue(
            "Pinned chip should preserve count '12': $pinnedTexts",
            "12" in pinnedTexts,
        )
        assertTrue(
            "Pinned chip should remain within 411dp host gutters: ${pinnedNode.boundsInRoot} in $host",
            pinnedNode.boundsInRoot.left >= host.left + gutterPx - 1f &&
                pinnedNode.boundsInRoot.right <= host.right - gutterPx + 1f,
        )

        listOf(
            string(R.string.filter_all) to "120",
            string(R.string.filter_enabled) to "95",
            string(R.string.filter_disabled) to "15",
            string(R.string.filter_deleted) to "10",
        ).forEach { (label, expectedCount) ->
            val node = composeRule.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            assertTrue("'$label' should preserve count '$expectedCount': $texts", expectedCount in texts)
            assertEquals(Role.RadioButton, node.config.getOrNull(SemanticsProperties.Role))
            assertTrue(
                "'$label' should fit within 411dp host gutters: ${node.boundsInRoot} in $host",
                node.boundsInRoot.left >= host.left + gutterPx - 1f &&
                    node.boundsInRoot.right <= host.right - gutterPx + 1f,
            )
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun polishWithZeroPinnedMasksFitsFourChipsWithoutClipping() {
        val counts = mapOf(
            EmailFilter.ALL to 10,
            EmailFilter.ENABLED to 8,
            EmailFilter.DISABLED to 1,
            EmailFilter.DELETED to 1,
        )

        composeRule.setContent {
            val base = LocalContext.current
            val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag("pl")) }
            val localized = base.createConfigurationContext(config)
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
            ) {
                FastMaskTheme {
                    Box(Modifier.width(411.dp).testTag("host")) {
                        FilterGroup(
                            selected = EmailFilter.ALL,
                            counts = counts,
                            onSelect = {},
                        )
                    }
                }
            }
        }

        val host = composeRule.onNodeWithTag("host").fetchSemanticsNode().boundsInRoot
        val gutterPx = host.width * 16f / 411f
        composeRule.onNode(
            (hasText("Przypięte", substring = true) or hasContentDescription("Przypięte", substring = true)) and
                isToggleable(),
        ).assertDoesNotExist()
        listOf("Wszystkie", "Aktywne", "Wył.", "Archiwum").forEach { label ->
            val bounds = composeRule.onNode(hasText(label) and hasClickAction())
                .fetchSemanticsNode()
                .boundsInRoot
            assertTrue(
                "'$label' must fit within 411dp Polish layout without scrolling: $bounds in $host",
                bounds.left >= host.left + gutterPx - 1f && bounds.right <= host.right - gutterPx + 1f,
            )
        }
    }

    @Test
    fun findMaskItemIndexAccountsForDemoBannerAndSectionHeaders() {
        val now = Instant.now()
        val p1 = mask("p1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now)
        val p2 = mask("p2", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now)
        val u1 = mask("u1", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now)
        val u2 = mask("u2", state = EmailState.ENABLED, createdAt = now, lastMessageAt = now)

        assertNull(findMaskListItemIndex(emptyList(), "u1@fastmail.com"))

        // With titled sections: [demo-banner(0), workflow-tip-card(1), Pinned header(2), p1(3), p2(4), Today header(5), u1(6), u2(7)]
        val titledSections = listOf(
            MaskListSection(key = "pinned", titleRes = R.string.list_section_pinned, items = listOf(p1, p2)),
            MaskListSection(key = "time-TODAY", titleRes = R.string.list_section_today, items = listOf(u1, u2)),
        )
        assertEquals(3, findMaskListItemIndex(titledSections, "p1@fastmail.com"))
        assertEquals(4, findMaskListItemIndex(titledSections, "p2@fastmail.com"))
        assertEquals(6, findMaskListItemIndex(titledSections, "u1@fastmail.com"))
        assertEquals(7, findMaskListItemIndex(titledSections, "u2@fastmail.com"))
        assertNull(findMaskListItemIndex(titledSections, "missing@fastmail.com"))

        // With flat section (titleRes == null): [demo-banner(0), workflow-tip-card(1), u1(2), u2(3)]
        val flatSections = listOf(
            MaskListSection(key = "flat", titleRes = null, items = listOf(u1, u2)),
        )
        assertEquals(2, findMaskListItemIndex(flatSections, "u1@fastmail.com"))
        assertEquals(3, findMaskListItemIndex(flatSections, "u2@fastmail.com"))
    }

    @Test
    fun creatingMaskWhilePinnedMasksExistScrollsDirectlyToCreatedRow() {
        val now = Instant.now()
        // Create 15 pinned masks so index 0 is far above the newly created unpinned mask.
        val pinnedMasks = (1..15).map { i ->
            mask(
                id = "pinned_$i",
                state = EmailState.ENABLED,
                createdAt = now.minusSeconds(i.toLong() * 60),
                lastMessageAt = now.minusSeconds(i.toLong() * 60),
            )
        }
        val createdEmail = "fresh_unpinned@fastmail.com"
        val createdMask = mask(
            id = "fresh",
            email = createdEmail,
            state = EmailState.ENABLED,
            createdAt = now,
            lastMessageAt = now,
        )
        val repo = FakeMaskedEmailRepository(emails = pinnedMasks + createdMask)
        val pinnedRepo = FakePinnedMasksRepository(initial = pinnedMasks.map { it.id }.toSet())
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        val viewModel = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        var pendingResult by mutableStateOf<ListResult?>(
            ListResult.Created(
                email = createdEmail,
                session = sessionRepo.session.value,
                accountGeneration = sessionRepo.accountGeneration,
                accountOwner = sessionRepo.accountOwner,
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
        // Without index-based scrolling, index 0 would show only pinned_1..pinned_N and not fresh_unpinned.
        composeRule.onNodeWithText(createdEmail).assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactPinnedChipActivatesBeforeDroppingCountsWhenFiveChipsOverflow() {
        val counts = mapOf(
            EmailFilter.ALL to 10,
            EmailFilter.PINNED to 2,
            EmailFilter.ENABLED to 8,
            EmailFilter.DISABLED to 1,
            EmailFilter.DELETED to 1,
        )

        // Real 411dp portrait width with native Roboto metrics: 5 full chips with counts overflow,
        // so compact Pinned mode activates while keeping counts on all five chips.
        composeRule.setContent {
            FastMaskTheme {
                Box(Modifier.width(411.dp).testTag("host")) {
                    FilterGroup(
                        selected = EmailFilter.ALL,
                        counts = counts,
                        onSelect = {},
                    )
                }
            }
        }

        val pinnedLabel = string(R.string.filter_pinned)
        val pinnedNode = composeRule.onNode(pinnedChipMatcher()).fetchSemanticsNode()
        val pinnedTexts = pinnedNode.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        val pinnedDescriptions = pinnedNode.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        assertEquals(Role.RadioButton, pinnedNode.config.getOrNull(SemanticsProperties.Role))
        assertTrue(
            "Compact Pinned chip should expose TalkBack contentDescription '$pinnedLabel': cd=$pinnedDescriptions, texts=$pinnedTexts",
            pinnedLabel in pinnedDescriptions,
        )
        assertTrue("Compact Pinned chip should show count '2': $pinnedTexts", "2" in pinnedTexts)
        assertTrue(
            "Compact Pinned chip should replace text label with PushPin icon: $pinnedTexts",
            pinnedLabel !in pinnedTexts,
        )
        // Other chips still retain their counts.
        val archivedTexts = composeRule.onNode(hasText(string(R.string.filter_deleted)) and hasClickAction())
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text }
        assertTrue("Archived chip should still keep its count '1': $archivedTexts", "1" in archivedTexts)
    }
}
