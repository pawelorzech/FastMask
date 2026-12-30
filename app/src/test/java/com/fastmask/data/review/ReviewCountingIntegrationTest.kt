@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.data.review

import android.app.Activity
import androidx.lifecycle.SavedStateHandle
import com.fastmask.data.api.JmapApi
import com.fastmask.data.api.MaskedEmailDto
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.domain.model.AppUpdateUiState
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.isReviewPromptBlocked
import com.fastmask.quickmask.QuickMaskCreator
import com.fastmask.quickmask.QuickMaskResult
import com.fastmask.testutil.FakeMaskSortSetting
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.MainDispatcherRule
import com.fastmask.ui.create.CreateMaskedEmailViewModel
import com.fastmask.ui.list.MaskedEmailListViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReviewCountingIntegrationTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var persistedCreated = 0
    private var persistedAsked = false
    private var persistedPurchaseAsked = false

    private val preferences = mockk<ReviewPreferences> {
        coEvery { createdMasks() } answers { persistedCreated }
        coEvery { alreadyAsked() } answers { persistedAsked }
        coEvery { recordMaskCreated() } answers { ++persistedCreated }
        coEvery { markAsked() } answers { persistedAsked = true }
        coEvery { purchaseAsked() } answers { persistedPurchaseAsked }
        coEvery { markPurchaseAsked() } answers { persistedPurchaseAsked = true }
    }

    private val launcher = object : ReviewLauncher {
        override suspend fun launch(activity: Activity): Boolean = true
    }

    private fun buildWiring(session: Session): Wiring {
        val sessionRepo = FakeSessionRepository(initial = session)
        val prompter = ReviewPrompter(preferences, sessionRepo, launcher)
        var counter = 0
        val jmapApi = mockk<JmapApi> {
            coEvery { createMaskedEmail("tok", any()) } answers {
                val id = "mask-${++counter}"
                Result.success(
                    MaskedEmailDto(
                        id = id,
                        email = "$id@fastmail.com",
                        state = EmailState.ENABLED,
                    ),
                )
            }
            coEvery { getMaskedEmailsWithState("tok") } returns Result.success(
                com.fastmask.data.api.MaskedEmailGetResponse(list = emptyList(), state = "s1"),
            )
        }
        val tokenStorage = mockk<TokenStorage> {
            every { getToken() } returns "tok"
        }
        val cache = mockk<MaskedEmailCache>(relaxed = true) {
            coEvery { read(any()) } returns null
            coEvery { refreshWithState(any(), any(), any()) } coAnswers {
                thirdArg<suspend (com.fastmask.data.local.CachedSnapshotState?) -> Result<com.fastmask.data.local.SyncedMasks>>()
                    .invoke(null)
                    .map { it.masks }
            }
        }
        val dispatcher = UnconfinedTestDispatcher()
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val realRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = cache,
            ioDispatcher = dispatcher,
            appScope = appScope,
            reviewTrigger = prompter,
            sessionRepository = sessionRepo,
        )
        val demoRepo = DemoMaskedEmailRepositoryImpl()
        val repoDispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realRepo,
            demoRepo = demoRepo,
            sessionRepository = sessionRepo,
        )
        return Wiring(sessionRepo, prompter, repoDispatcher)
    }

    private data class Wiring(
        val sessionRepo: FakeSessionRepository,
        val prompter: ReviewPrompter,
        val repository: MaskedEmailRepositoryDispatcher,
    )

    @Test
    fun `creating three masks via QuickMaskCreator persists count of three and hydrates after process death`() = runTest {
        val wiring = buildWiring(Session.ACCOUNT)
        val appLock = mockk<AppLockSetting> {
            coEvery { isAppLockEnabled() } returns false
        }
        val quickMaskCreator = QuickMaskCreator(
            sessionRepository = wiring.sessionRepo,
            appLockSetting = appLock,
            maskedEmailRepository = wiring.repository,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
        )

        repeat(3) {
            val result = quickMaskCreator.create()
            assertTrue(result is QuickMaskResult.Created)
        }

        assertEquals(3, persistedCreated)

        // Simulate process death by constructing a fresh ReviewPrompter against persisted preferences.
        val freshPrompter = ReviewPrompter(preferences, wiring.sessionRepo, launcher)
        assertFalse(freshPrompter.due.value)

        freshPrompter.hydrate()
        assertTrue(freshPrompter.due.value)
    }

    @Test
    fun `creating three random masks via MaskedEmailListViewModel persists count of three and arms due`() = runTest {
        val wiring = buildWiring(Session.ACCOUNT)
        val listVm = MaskedEmailListViewModel(
            maskedEmailRepository = wiring.repository,
            sessionRepository = wiring.sessionRepo,
            maskSortSetting = FakeMaskSortSetting(),
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            swipeActionSetting = FakeSwipeActionSetting(),
            savedStateHandle = SavedStateHandle(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        advanceUntilIdle()

        repeat(3) {
            listVm.createRandomMask()
            advanceUntilIdle()
        }

        assertEquals(3, persistedCreated)
        assertTrue(wiring.prompter.due.value)
    }

    @Test
    fun `creating a mask via CreateMaskedEmailViewModel increments masks_created by exactly one`() = runTest {
        val wiring = buildWiring(Session.ACCOUNT)
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = wiring.repository,
            sessionRepository = wiring.sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )

        createVm.create()
        advanceUntilIdle()

        assertEquals(1, persistedCreated)
        assertFalse(wiring.prompter.due.value)
    }

    @Test
    fun `creating masks in demo mode leaves masks_created at zero and due as false`() = runTest {
        val wiring = buildWiring(Session.DEMO)
        val createVm = CreateMaskedEmailViewModel(
            savedStateHandle = SavedStateHandle(),
            maskedEmailRepository = wiring.repository,
            sessionRepository = wiring.sessionRepo,
            defaultPrefixSetting = com.fastmask.testutil.FakeDefaultPrefixSetting(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )

        repeat(4) {
            createVm.resetForm()
            createVm.create()
            advanceUntilIdle()
        }

        assertEquals(0, persistedCreated)
        assertFalse(wiring.prompter.due.value)

        wiring.prompter.hydrate()
        assertFalse(wiring.prompter.due.value)
    }

    @Test
    fun `MainActivity review launch guard blocks during lock, update prompt, or notification rationale`() {
        assertFalse(
            isReviewPromptBlocked(
                isReady = true,
                locked = false,
                updateState = AppUpdateUiState.Idle,
                notificationRationaleShowing = false,
            ),
        )
        assertTrue(
            isReviewPromptBlocked(
                isReady = false,
                locked = false,
                updateState = AppUpdateUiState.Idle,
                notificationRationaleShowing = false,
            ),
        )
        assertTrue(
            isReviewPromptBlocked(
                isReady = true,
                locked = true,
                updateState = AppUpdateUiState.Idle,
                notificationRationaleShowing = false,
            ),
        )
        assertTrue(
            isReviewPromptBlocked(
                isReady = true,
                locked = false,
                updateState = AppUpdateUiState.ReadyToInstall,
                notificationRationaleShowing = false,
            ),
        )
        assertTrue(
            isReviewPromptBlocked(
                isReady = true,
                locked = false,
                updateState = AppUpdateUiState.Idle,
                notificationRationaleShowing = true,
            ),
        )
    }
}
