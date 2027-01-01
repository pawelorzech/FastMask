package com.fastmask.ui.workspace

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import androidx.lifecycle.SavedStateHandle
import com.fastmask.domain.model.CachedMasks
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeNotificationPromptSetting
import com.fastmask.testutil.FakeNotificationStatusProvider
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.create.CreateMaskedEmailViewModel
import com.fastmask.ui.detail.MaskedEmailDetailViewModel
import com.fastmask.ui.list.EmailFilter
import com.fastmask.ui.list.MaskedEmailListViewModel
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h800dp")
class MasksWorkspaceStateReadTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private data class WorkspaceFixture(
        val repo: FakeMaskedEmailRepository,
        val workspaceVm: WorkspaceViewModel,
        val listVm: MaskedEmailListViewModel,
        val createVm: CreateMaskedEmailViewModel,
        val detailVm: MaskedEmailDetailViewModel,
        val tracker: WorkspaceRecompositionTracker,
    )

    private fun createFixture(
        emails: List<MaskedEmail> = listOf(
            mask(
                id = "m-1",
                state = EmailState.ENABLED,
                forDomain = "https://one.example",
                description = "One",
                email = "one@fastmail.com",
            ),
            mask(
                id = "m-2",
                state = EmailState.DISABLED,
                forDomain = "https://two.example",
                description = "Two",
                email = "two@fastmail.com",
            ),
            mask(
                id = "m-3",
                state = EmailState.DELETED,
                forDomain = "https://three.example",
                description = "Three",
                email = "three@fastmail.com",
            ),
        ),
    ): WorkspaceFixture {
        val repo = FakeMaskedEmailRepository(emails = emails)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val pinnedRepo = FakePinnedMasksRepository()
        val watchedRepo = FakeWatchedMasksRepository()
        val watchSettings = FakeWatchSettings()
        val workspaceVm = WorkspaceViewModel(SavedStateHandle())
        val listVm = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val detailVm = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = watchSettings,
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
            sessionRepository = sessionRepo,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
        )
        return WorkspaceFixture(
            repo = repo,
            workspaceVm = workspaceVm,
            listVm = listVm,
            createVm = createVm,
            detailVm = detailVm,
            tracker = WorkspaceRecompositionTracker(),
        )
    }

    private fun renderWorkspace(
        fixture: WorkspaceFixture,
        modifier: Modifier = Modifier,
        onInputModeManager: (InputModeManager) -> Unit = {},
    ) {
        composeRule.setContent {
            FastMaskTheme {
                onInputModeManager(LocalInputModeManager.current)
                CompositionLocalProvider(LocalWorkspaceRecompositionTracker provides fixture.tracker) {
                    MasksWorkspace(
                        onNavigateToSettings = {},
                        onSignInFromBanner = {},
                        onReauthenticate = {},
                        workspaceViewModel = fixture.workspaceVm,
                        listViewModel = fixture.listVm,
                        createViewModel = fixture.createVm,
                        detailViewModel = fixture.detailVm,
                        modifier = modifier,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `list filter and search updates trigger zero workspace root and detail branch recompositions`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1" &&
                fixture.listVm.uiState.value.emails.isNotEmpty()
        }
        composeRule.waitForIdle()

        val rootBefore = fixture.tracker.rootCompositions
        val detailBefore = fixture.tracker.detailBranchCompositions

        composeRule.runOnIdle {
            fixture.listVm.onFilterChange(EmailFilter.ENABLED)
            fixture.listVm.onSearchQueryChange("two")
            fixture.listVm.onFilterChange(EmailFilter.ALL)
            fixture.listVm.onSearchQueryChange("")
        }
        composeRule.waitForIdle()

        assertEquals(
            "List filter/search updates must not recompose MasksWorkspace root",
            rootBefore,
            fixture.tracker.rootCompositions,
        )
        assertEquals(
            "List filter/search updates must not recompose the detail pane branch",
            detailBefore,
            fixture.tracker.detailBranchCompositions,
        )
    }

    @Test
    fun `list sync updates trigger zero workspace root and detail branch recompositions`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1" &&
                fixture.listVm.uiState.value.emails.size == 3
        }
        composeRule.waitForIdle()

        val rootBefore = fixture.tracker.rootCompositions
        val detailBefore = fixture.tracker.detailBranchCompositions

        composeRule.runOnIdle {
            fixture.repo.emails = fixture.repo.emails + mask(
                id = "m-4",
                state = EmailState.ENABLED,
                forDomain = "https://four.example",
                description = "Four",
                email = "four@fastmail.com",
            )
            fixture.listVm.refreshMaskedEmails()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.listVm.uiState.value.emails.size == 4
        }
        composeRule.waitForIdle()

        assertEquals(
            "List sync updates must not recompose MasksWorkspace root",
            rootBefore,
            fixture.tracker.rootCompositions,
        )
        assertEquals(
            "List sync updates must not recompose the detail pane branch",
            detailBefore,
            fixture.tracker.detailBranchCompositions,
        )
    }

    @Test
    fun `detail editor keystrokes trigger zero workspace root and detail branch recompositions`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1"
        }
        composeRule.waitForIdle()

        val rootBefore = fixture.tracker.rootCompositions
        val detailBefore = fixture.tracker.detailBranchCompositions

        composeRule.runOnIdle {
            fixture.detailVm.onDescriptionChange("O")
            fixture.detailVm.onDescriptionChange("On")
            fixture.detailVm.onDescriptionChange("One edited")
            fixture.detailVm.onForDomainChange("https://edited.example")
            fixture.detailVm.onUrlChange("https://edited.example/login")
        }
        composeRule.waitForIdle()

        assertTrue(fixture.detailVm.uiState.value.hasChanges)
        assertEquals(
            "Detail editor keystrokes must not recompose MasksWorkspace root",
            rootBefore,
            fixture.tracker.rootCompositions,
        )
        assertEquals(
            "Detail editor keystrokes must not recompose the detail pane branch",
            detailBefore,
            fixture.tracker.detailBranchCompositions,
        )
    }

    @Test
    fun `keyboard shortcuts read latest list and detail state lazily`() {
        val fixture = createFixture()
        var inputModeManager: InputModeManager? = null
        renderWorkspace(
            fixture = fixture,
            onInputModeManager = { inputModeManager = it },
        )
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.listVm.uiState.value.filteredEmails.size == 3
        }
        composeRule.runOnIdle {
            inputModeManager?.requestInputMode(InputMode.Keyboard)
        }
        composeRule.waitForIdle()

        // Focus a child inside listPane so key events bubble up through NavigableListDetailPaneScaffold's
        // fastMaskKeyShortcuts modifier.
        val focusedRow = composeRule.onNode(
            hasText("one@fastmail.com") and hasAnyAncestor(hasTestTag("pane_masks_list")),
        )
        fun sendKey(block: androidx.compose.ui.test.KeyInjectionScope.() -> Unit) {
            focusedRow.requestFocus()
            composeRule.waitForIdle()
            focusedRow.performKeyInput(block)
            composeRule.waitForIdle()
        }

        // ArrowDown from None selects the first item in filteredEmails.
        sendKey { pressKey(Key.DirectionDown) }
        val firstId = fixture.listVm.uiState.value.filteredEmails.first().id
        assertEquals(WorkspaceDetailPane.Detail(firstId), fixture.workspaceVm.detailPane.value)

        // ArrowDown moves to the second item, ArrowUp moves back to the first.
        sendKey { pressKey(Key.DirectionDown) }
        val secondId = fixture.listVm.uiState.value.filteredEmails[1].id
        assertEquals(WorkspaceDetailPane.Detail(secondId), fixture.workspaceVm.detailPane.value)

        sendKey { pressKey(Key.DirectionUp) }
        assertEquals(WorkspaceDetailPane.Detail(firstId), fixture.workspaceVm.detailPane.value)

        // Ctrl+C copies the selected mask's email from listViewModel.uiState.value.
        val expectedEmail = fixture.listVm.uiState.value.emails.first { it.id == firstId }.email
        sendKey { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        val clipboard = composeRule.activity.getSystemService(ClipboardManager::class.java)
        assertEquals(expectedEmail, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())

        // Escape exits selection mode first without clearing detail pane.
        composeRule.runOnIdle { fixture.listVm.enterSelectionMode(firstId) }
        composeRule.waitForIdle()
        assertTrue(fixture.listVm.uiState.value.isSelectionMode)

        sendKey { pressKey(Key.Escape) }
        assertFalse(fixture.listVm.uiState.value.isSelectionMode)
        assertEquals(WorkspaceDetailPane.Detail(firstId), fixture.workspaceVm.detailPane.value)

        // Escape clears search query next without clearing detail pane.
        composeRule.runOnIdle { fixture.listVm.onSearchQueryChange("one") }
        composeRule.waitForIdle()
        assertEquals("one", fixture.listVm.searchQuery.value)

        sendKey { pressKey(Key.Escape) }
        assertEquals("", fixture.listVm.searchQuery.value)
        assertEquals(WorkspaceDetailPane.Detail(firstId), fixture.workspaceVm.detailPane.value)

        // Escape leaves a dirty detail pane open.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == firstId
        }
        composeRule.runOnIdle { fixture.detailVm.onDescriptionChange("Dirty") }
        composeRule.waitForIdle()
        sendKey { pressKey(Key.Escape) }
        assertEquals(WorkspaceDetailPane.Detail(firstId), fixture.workspaceVm.detailPane.value)

        // Discarding edits lets Escape close the detail pane.
        composeRule.runOnIdle { fixture.detailVm.discardEdits() }
        composeRule.waitForIdle()
        sendKey { pressKey(Key.Escape) }
        assertEquals(WorkspaceDetailPane.None, fixture.workspaceVm.detailPane.value)

        // Delete archives the selected active mask (and skips already-deleted masks).
        composeRule.runOnIdle { fixture.workspaceVm.selectEmail("m-3") }
        composeRule.waitForIdle()
        sendKey { pressKey(Key.Delete) }
        assertEquals(0, fixture.repo.archiveCalls)

        composeRule.runOnIdle { fixture.workspaceVm.selectEmail("m-1") }
        composeRule.waitForIdle()
        sendKey { pressKey(Key.Delete) }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.repo.archiveCalls == 1
        }
        assertEquals(1, fixture.repo.archiveCalls)
    }

    @Test
    fun `offline state propagates to detail pane without recomposing workspace root`() {
        val emails = listOf(
            mask(
                id = "m-1",
                state = EmailState.ENABLED,
                forDomain = "https://one.example",
                description = "One",
                email = "one@fastmail.com",
            ),
            mask(
                id = "m-2",
                state = EmailState.DISABLED,
                forDomain = "https://two.example",
                description = "Two",
                email = "two@fastmail.com",
            ),
        )
        val repo = FakeMaskedEmailRepository(
            emails = emails,
            failure = IOException("offline"),
            cached = CachedMasks(
                masks = emails,
                cachedAt = Instant.parse("2026-06-15T12:00:00Z"),
            ),
            singleResult = Result.success(emails.first()),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val pinnedRepo = FakePinnedMasksRepository()
        val watchedRepo = FakeWatchedMasksRepository()
        val workspaceVm = WorkspaceViewModel(SavedStateHandle()).apply { selectEmail("m-1") }
        val listVm = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val detailVm = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = FakeWatchSettings(),
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
            sessionRepository = sessionRepo,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
        )
        repo.peeked = emails.first()
        val fixture = WorkspaceFixture(
            repo = repo,
            workspaceVm = workspaceVm,
            listVm = listVm,
            createVm = createVm,
            detailVm = detailVm,
            tracker = WorkspaceRecompositionTracker(),
        )
        renderWorkspace(fixture)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1" &&
                fixture.listVm.uiState.value.cachedAt != null
        }
        composeRule.waitForIdle()

        // While offline (cachedAt != null), detail screen shows offline caption and disables destroy.
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_delete_offline_caption")
            .performScrollTo()
            .assertIsDisplayed()

        val rootBefore = fixture.tracker.rootCompositions

        // Recover back online (cachedAt transitions to null).
        composeRule.runOnIdle {
            fixture.repo.failure = null
            fixture.listVm.refreshMaskedEmails()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.listVm.uiState.value.cachedAt == null
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsEnabled()
        composeRule.onNodeWithTag("detail_delete_offline_caption").assertDoesNotExist()
        assertEquals(
            "Online recovery must not recompose MasksWorkspace root",
            rootBefore,
            fixture.tracker.rootCompositions,
        )
    }

    @Test
    fun `mutation lock reflects pending mutations and updates immediately when switching masks`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1" &&
                fixture.listVm.uiState.value.emails.isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsEnabled()

        val updateGate = CompletableDeferred<Unit>()
        fixture.repo.beforeUpdate = { updateGate.await() }
        val m1 = fixture.listVm.uiState.value.emails.first { it.id == "m-1" }

        composeRule.runOnIdle {
            fixture.listVm.toggleMaskState(m1)
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            "m-1" in fixture.listVm.uiState.value.pendingMutationIds
        }
        composeRule.waitForIdle()

        // m-1 is mutation-locked while the list mutation is in flight.
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsNotEnabled()

        // Switching to m-2 inside the reused Detail branch must clear the lock immediately.
        composeRule.runOnIdle {
            fixture.workspaceVm.selectEmail("m-2")
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-2"
        }
        composeRule.waitForIdle()

        assertTrue("m-1" in fixture.listVm.uiState.value.pendingMutationIds)
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsEnabled()

        // Switching back to m-1 re-applies the lock while m-1 is still pending.
        composeRule.runOnIdle {
            fixture.workspaceVm.selectEmail("m-1")
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1"
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsNotEnabled()

        // Completing the mutation unlocks m-1.
        updateGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            "m-1" !in fixture.listVm.uiState.value.pendingMutationIds
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun createViewModelSkipsIndexRebuildsWhileWorkspaceShowsNoneOrDetailAndRefreshesOnCreate() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val initialMask = mask(
            id = "m-1",
            state = EmailState.ENABLED,
            forDomain = "https://github.com",
            createdAt = now,
        )
        val repo = FakeMaskedEmailRepository(
            emails = listOf(initialMask),
            cached = CachedMasks(masks = listOf(initialMask), cachedAt = now, contentUpdatedAt = now),
            singleResult = Result.success(initialMask),
        )
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
        runBlocking { sessionRepo.completeTutorial() }
        val pinnedRepo = FakePinnedMasksRepository()
        val watchedRepo = FakeWatchedMasksRepository()
        val workspaceVm = WorkspaceViewModel(SavedStateHandle())
        val listVm = MaskedEmailListViewModel(
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val createIndexDispatches = java.util.concurrent.atomic.AtomicInteger(0)
        val countingCreateDispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                createIndexDispatches.incrementAndGet()
                block.run()
            }
        }
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            sessionRepository = sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = countingCreateDispatcher,
        ).apply {
            nowProvider = { now }
        }
        val detailVm = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = FakeWatchSettings(),
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
            sessionRepository = sessionRepo,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
        )
        repo.peeked = initialMask
        val fixture = WorkspaceFixture(
            repo = repo,
            workspaceVm = workspaceVm,
            listVm = listVm,
            createVm = createVm,
            detailVm = detailVm,
            tracker = WorkspaceRecompositionTracker(),
        )
        renderWorkspace(fixture)
        composeRule.waitForIdle()

        // Workspace starts on None: cachedSnapshotUpdates must trigger zero Create host index rebuilds.
        createIndexDispatches.set(0)
        val linearMask = mask(
            id = "m-linear",
            state = EmailState.ENABLED,
            forDomain = "https://www.linear.app",
            createdAt = now.plusSeconds(10),
        )
        composeRule.runOnIdle {
            repo.cached = CachedMasks(
                masks = listOf(initialMask, linearMask),
                cachedAt = now.plusSeconds(10),
                contentUpdatedAt = now.plusSeconds(10),
            )
            repo.emitCachedSnapshotUpdate()
        }
        composeRule.waitForIdle()
        assertEquals(0, createIndexDispatches.get())

        // Switch to Detail pane: cachedSnapshotUpdates must still trigger zero Create host index rebuilds.
        composeRule.runOnIdle {
            workspaceVm.selectEmail("m-1")
        }
        composeRule.waitForIdle()
        val figmaMask = mask(
            id = "m-figma",
            state = EmailState.ENABLED,
            forDomain = "https://figma.com",
            createdAt = now.plusSeconds(20),
        )
        composeRule.runOnIdle {
            repo.cached = CachedMasks(
                masks = listOf(initialMask, linearMask, figmaMask),
                cachedAt = now.plusSeconds(20),
                contentUpdatedAt = now.plusSeconds(20),
            )
            repo.emitCachedSnapshotUpdate()
        }
        composeRule.waitForIdle()
        assertEquals(0, createIndexDispatches.get())

        // Open Create pane: CreateMaskedEmailViewModel activates, indexes the updated cache, and matches figma.com.
        composeRule.runOnIdle {
            workspaceVm.requestOpenCreate(hasUnsavedChanges = false, forDomain = "figma.com")
            createVm.resetForm(forDomain = "figma.com")
        }
        composeRule.waitForIdle()
        assertEquals(1, createIndexDispatches.get())
        assertEquals(listOf("m-figma"), createVm.uiState.value.duplicateMasks.map { it.id })
    }
}
