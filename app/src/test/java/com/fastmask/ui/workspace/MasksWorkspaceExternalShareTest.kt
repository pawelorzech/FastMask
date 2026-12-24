package com.fastmask.ui.workspace

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.domain.model.EmailState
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
import com.fastmask.ui.list.MaskedEmailListViewModel
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1000dp-h800dp")
class MasksWorkspaceExternalShareTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private data class WorkspaceFixture(
        val navHandle: SavedStateHandle,
        val repo: FakeMaskedEmailRepository,
        val workspaceVm: WorkspaceViewModel,
        val listVm: MaskedEmailListViewModel,
        val createVm: CreateMaskedEmailViewModel,
        val detailVm: MaskedEmailDetailViewModel,
    )

    private fun createFixture(
        emails: List<com.fastmask.domain.model.MaskedEmail> = listOf(
            mask("m-1", state = EmailState.ENABLED, forDomain = "https://one.example", description = "One"),
            mask("m-2", state = EmailState.ENABLED, forDomain = "https://two.example", description = "Two"),
        ),
    ): WorkspaceFixture {
        val navHandle = SavedStateHandle()
        val repo = FakeMaskedEmailRepository(emails = emails)
        val sessionRepo = FakeSessionRepository(initial = Session.ACCOUNT)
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
            defaultDispatcher = Dispatchers.Unconfined,
        )
        val detailVm = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = watchSettings,
            sessionRepository = sessionRepo,
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
        )
        return WorkspaceFixture(
            navHandle = navHandle,
            repo = repo,
            workspaceVm = workspaceVm,
            listVm = listVm,
            createVm = createVm,
            detailVm = detailVm,
        )
    }

    private fun renderWorkspace(fixture: WorkspaceFixture) {
        composeRule.setContent {
            FastMaskTheme {
                val pendingDetailId by fixture.navHandle.pendingWorkspaceDetail().collectAsStateWithLifecycle()
                val pendingCreateDomain by fixture.navHandle.pendingWorkspaceCreate().collectAsStateWithLifecycle()
                MasksWorkspace(
                    onNavigateToSettings = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    externalPendingDetailId = pendingDetailId,
                    onExternalDetailConsumed = { fixture.navHandle.consumePendingWorkspaceDetail(it) },
                    externalPendingCreateDomain = pendingCreateDomain,
                    onExternalCreateConsumed = { fixture.navHandle.consumePendingWorkspaceCreate(it) },
                    workspaceViewModel = fixture.workspaceVm,
                    listViewModel = fixture.listVm,
                    createViewModel = fixture.createVm,
                    detailViewModel = fixture.detailVm,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun `share create arriving while create pane is saving is retained and opens after save succeeds`() {
        val fixture = createFixture()
        val saveGate = CompletableDeferred<Unit>()
        fixture.repo.beforeCreate = { saveGate.await() }
        fixture.workspaceVm.openCreate()
        renderWorkspace(fixture)

        composeRule.runOnIdle {
            fixture.createVm.onDomainChange("https://first.example")
            fixture.createVm.create()
        }
        composeRule.waitForIdle()
        assertTrue(fixture.createVm.uiState.value.isLoading)

        composeRule.runOnIdle {
            fixture.navHandle.postPendingWorkspaceCreate("https://shared.example")
        }
        composeRule.waitForIdle()

        // Must remain pending (not consumed) while the create save is still in flight.
        assertEquals("https://shared.example", fixture.navHandle.pendingWorkspaceCreate().value)
        assertEquals("https://first.example", fixture.createVm.uiState.value.forDomain)

        saveGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.navHandle.pendingWorkspaceCreate().value == null &&
                fixture.workspaceVm.detailPane.value == WorkspaceDetailPane.Create &&
                fixture.createVm.uiState.value.forDomain == "https://shared.example"
        }

        assertNull(fixture.navHandle.pendingWorkspaceCreate().value)
        assertEquals(WorkspaceDetailPane.Create, fixture.workspaceVm.detailPane.value)
        assertEquals("https://shared.example", fixture.createVm.uiState.value.forDomain)
        assertEquals("https://shared.example", fixture.createVm.uiState.value.prefilledDomain)
        assertFalse(fixture.createVm.uiState.value.isLoading)
    }

    @Test
    fun `share create arriving while create pane is saving triggers discard dialog after save fails`() {
        val fixture = createFixture()
        val saveGate = CompletableDeferred<Unit>()
        fixture.repo.beforeCreate = { saveGate.await() }
        fixture.repo.createFailure = RuntimeException("network failed")
        fixture.workspaceVm.openCreate()
        renderWorkspace(fixture)

        composeRule.runOnIdle {
            fixture.createVm.onDomainChange("https://unsaved.example")
            fixture.createVm.create()
        }
        composeRule.waitForIdle()
        assertTrue(fixture.createVm.uiState.value.isLoading)

        composeRule.runOnIdle {
            fixture.navHandle.postPendingWorkspaceCreate("https://shared.example")
        }
        composeRule.waitForIdle()
        assertEquals("https://shared.example", fixture.navHandle.pendingWorkspaceCreate().value)

        saveGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.navHandle.pendingWorkspaceCreate().value == null &&
                fixture.workspaceVm.pendingNavigation.value == PendingWorkspaceNavigation.OpenCreate("https://shared.example")
        }

        assertNull(fixture.navHandle.pendingWorkspaceCreate().value)
        assertEquals(
            PendingWorkspaceNavigation.OpenCreate(forDomain = "https://shared.example"),
            fixture.workspaceVm.pendingNavigation.value,
        )
        assertEquals("https://unsaved.example", fixture.createVm.uiState.value.forDomain)
    }

    @Test
    fun `share create arriving while detail pane is rotating is retained and opens create after rotation completes`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1"
        }

        val rotateGate = CompletableDeferred<Unit>()
        fixture.repo.beforeCreate = { rotateGate.await() }
        composeRule.runOnIdle {
            fixture.detailVm.confirmRotate()
        }
        composeRule.waitForIdle()
        assertTrue(fixture.detailVm.uiState.value.isRotating)

        composeRule.runOnIdle {
            fixture.navHandle.postPendingWorkspaceCreate("https://shared-during-rotate.example")
        }
        composeRule.waitForIdle()

        // Must remain pending while rotation is still in flight.
        assertEquals("https://shared-during-rotate.example", fixture.navHandle.pendingWorkspaceCreate().value)
        assertEquals(WorkspaceDetailPane.Detail("m-1"), fixture.workspaceVm.detailPane.value)

        rotateGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.navHandle.pendingWorkspaceCreate().value == null &&
                fixture.workspaceVm.detailPane.value == WorkspaceDetailPane.Create &&
                fixture.createVm.uiState.value.forDomain == "https://shared-during-rotate.example"
        }
        composeRule.waitForIdle()

        assertNull(fixture.navHandle.pendingWorkspaceCreate().value)
        assertEquals(WorkspaceDetailPane.Create, fixture.workspaceVm.detailPane.value)
        assertEquals("https://shared-during-rotate.example", fixture.createVm.uiState.value.forDomain)
        assertEquals("https://shared-during-rotate.example", fixture.createVm.uiState.value.prefilledDomain)
    }

    @Test
    fun `share detail arriving while detail pane is rotating is retained and selects target mask after rotation completes`() {
        val fixture = createFixture()
        fixture.workspaceVm.selectEmail("m-1")
        renderWorkspace(fixture)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.detailVm.uiState.value.email?.id == "m-1"
        }

        val rotateGate = CompletableDeferred<Unit>()
        fixture.repo.beforeCreate = { rotateGate.await() }
        composeRule.runOnIdle {
            fixture.detailVm.confirmRotate()
        }
        composeRule.waitForIdle()
        assertTrue(fixture.detailVm.uiState.value.isRotating)

        composeRule.runOnIdle {
            fixture.navHandle.postPendingWorkspaceDetail("m-2")
        }
        composeRule.waitForIdle()

        assertEquals("m-2", fixture.navHandle.pendingWorkspaceDetail().value)
        assertEquals(WorkspaceDetailPane.Detail("m-1"), fixture.workspaceVm.detailPane.value)

        rotateGate.complete(Unit)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fixture.navHandle.pendingWorkspaceDetail().value == null &&
                fixture.workspaceVm.detailPane.value == WorkspaceDetailPane.Detail("m-2")
        }
        composeRule.waitForIdle()

        assertNull(fixture.navHandle.pendingWorkspaceDetail().value)
        assertEquals(WorkspaceDetailPane.Detail("m-2"), fixture.workspaceVm.detailPane.value)
    }
}
