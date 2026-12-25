package com.fastmask.ui.list

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.local.SettingsDataStore
import com.fastmask.data.local.settingsDataStore
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.RowTapAction
import com.fastmask.domain.model.Session
import com.fastmask.domain.model.SwipeAction
import com.fastmask.domain.repository.SwipeActionSetting
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskListRowTapUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var clipboard: ClipboardManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.clearPrimaryClip()
        runBlocking {
            context.settingsDataStore.edit { it.clear() }
        }
    }

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        swipeSetting: SwipeActionSetting,
    ): MaskedEmailListViewModel = MaskedEmailListViewModel(
        maskedEmailRepository = repo,
        sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT),
        maskSortSetting = FakeMaskSortSetting(),
        pinnedMasksRepository = FakePinnedMasksRepository(),
        watchedMasksRepository = FakeWatchedMasksRepository(),
        swipeActionSetting = swipeSetting,
        savedStateHandle = SavedStateHandle(),
        defaultDispatcher = Dispatchers.Unconfined,
    )

    private fun setListContent(
        viewModel: MaskedEmailListViewModel,
        onNavigateToDetail: (String) -> Unit,
    ) {
        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    MaskedEmailListScreen(
                        onNavigateToCreate = {},
                        onNavigateToDetail = onNavigateToDetail,
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        viewModel = viewModel,
                    )
                }
            }
        }
    }

    @Test
    fun firstFrameTapOpensDetailsWithoutCopyingWhileStoredOpenDetailsLoadIsDelayed() {
        val storedAction = CompletableDeferred<RowTapAction>()
        val delayedSetting = object : SwipeActionSetting {
            override val rowTapAction: Flow<RowTapAction> = flow { emit(storedAction.await()) }
            override val swipeStartToEnd: Flow<SwipeAction> = flowOf(SwipeAction.DEFAULT_START_TO_END)
            override val swipeEndToStart: Flow<SwipeAction> = flowOf(SwipeAction.DEFAULT_END_TO_START)
            override suspend fun setRowTapAction(action: RowTapAction) = Unit
            override suspend fun setSwipeStartToEnd(action: SwipeAction) = Unit
            override suspend fun setSwipeEndToStart(action: SwipeAction) = Unit
        }
        val active = mask("active", state = EmailState.ENABLED)
        val deleted = mask("archived", state = EmailState.DELETED)
        val repo = FakeMaskedEmailRepository(emails = listOf(active, deleted))
        val viewModel = createViewModel(repo, delayedSetting)
        val opened = mutableListOf<String>()

        setListContent(viewModel) { opened += it }

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        composeRule.waitForIdle()

        // First-frame taps while stored OPEN_DETAILS load is still suspended must open details, never copy.
        composeRule.onNodeWithText(active.email).performClick()
        composeRule.onNodeWithText(deleted.email).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(active.id, deleted.id), opened)
        assertNull(clipboard.primaryClip)

        // Once DataStore emits OPEN_DETAILS, tapping continues to open details without touching the clipboard.
        storedAction.complete(RowTapAction.OPEN_DETAILS)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(active.email).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(active.id, deleted.id, active.id), opened)
        assertNull(clipboard.primaryClip)
    }

    @Test
    fun existingUserUpgradeTapOpensDetailsWithoutCopyingIncludingDeletedRows() {
        runBlocking {
            context.settingsDataStore.edit { prefs ->
                prefs[stringPreferencesKey("accent")] = "BLUE"
                prefs[stringPreferencesKey("swipe_start_to_end")] = SwipeAction.TOGGLE_STATE.name
                prefs[stringPreferencesKey("swipe_end_to_start")] = SwipeAction.ARCHIVE.name
            }
        }
        val upgradedStore = SettingsDataStore(context)
        val active = mask("active", state = EmailState.ENABLED)
        val deleted = mask("archived", state = EmailState.DELETED)
        val repo = FakeMaskedEmailRepository(emails = listOf(active, deleted))
        val viewModel = createViewModel(repo, upgradedStore)
        val opened = mutableListOf<String>()

        setListContent(viewModel) { opened += it }

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 2 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(active.email).performClick()
        composeRule.onNodeWithText(deleted.email).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(active.id, deleted.id), opened)
        assertNull(clipboard.primaryClip)
    }

    @Test
    fun optedInCopyEmailRowTapCopiesAddressAndDoesNotOpenDetails() {
        val active = mask("active", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(active))
        val swipeSetting = FakeSwipeActionSetting(initialRowTapAction = RowTapAction.COPY_EMAIL)
        val viewModel = createViewModel(repo, swipeSetting)
        val opened = mutableListOf<String>()

        setListContent(viewModel) { opened += it }

        composeRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.emails.size == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(active.email).performClick()
        composeRule.waitForIdle()

        assertEquals(emptyList<String>(), opened)
        assertEquals(active.email, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
