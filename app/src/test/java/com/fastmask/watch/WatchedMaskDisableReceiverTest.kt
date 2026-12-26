package com.fastmask.watch

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.fastmask.core.sha256Hex
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.local.WatchedMasksStore
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.repository.MaskedEmailRepositoryDispatcher
import com.fastmask.data.repository.MaskedEmailRepositoryImpl
import com.fastmask.data.repository.WatchedMasksRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.UpdateMaskedEmailParams
import com.fastmask.domain.repository.MaskedEmailRepository
import com.fastmask.domain.review.ReviewTrigger
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskAlertNotifier
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.testutil.mask
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WatchedMaskDisableReceiverTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun receiver(
        watchedRepo: FakeWatchedMasksRepository,
        emailRepo: MaskedEmailRepository,
        appLockEnabled: Boolean = false,
        notifier: FakeWatchedMaskAlertNotifier = FakeWatchedMaskAlertNotifier(),
        tokenStore: WatchDisableTokenStore = WatchDisableTokenStore(),
        scope: TestScope,
        timeoutMs: Long = WatchedMaskDisableHandler.DEFAULT_DISABLE_TIMEOUT_MS,
    ): WatchedMaskDisableReceiver = WatchedMaskDisableReceiver().apply {
        disableHandler = WatchedMaskDisableHandler(
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = emailRepo,
            appLockSetting = FakeAppLockSetting(enabled = appLockEnabled),
            alertNotifier = notifier,
            disableTokenStore = tokenStore,
            timeoutMs = timeoutMs,
        )
        appScope = scope
    }

    private fun disableIntent(maskId: String, owner: String, nonce: String): Intent =
        Intent(app, WatchedMaskDisableReceiver::class.java)
            .putExtra(EXTRA_WATCH_MASK_ID, maskId)
            .putExtra(EXTRA_WATCH_OWNER, owner)
            .putExtra(EXTRA_WATCH_DISABLE_NONCE, nonce)

    @Test
    fun `keeps alert pending while executing and cancels only after confirmed server success`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var updateCalls = 0
        val emailRepo = object : MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun updateMaskedEmailForAccount(
                id: String,
                params: UpdateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail?> {
                updateCalls++
                gate.await()
                return Result.success(mask(id = id, state = EmailState.DISABLED))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        runCurrent()

        assertEquals(listOf("m1"), notifier.pendingIds)
        assertTrue("Alert must NOT be cancelled before server confirms disable", notifier.cancelledIds.isEmpty())
        assertEquals(1, updateCalls)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("m1"), notifier.cancelledIds)
        assertTrue(notifier.failureAlerts.isEmpty())
    }

    @Test
    fun `surfaces explicit failure notification with retry on API rejection without cancelling alert`() = runTest {
        val emailRepo = FakeMaskedEmailRepository(failure = IOException("server error"))
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceUntilIdle()

        assertEquals(1, emailRepo.updateCalls)
        assertTrue("Alert must NOT be cancelled on API failure", notifier.cancelledIds.isEmpty())
        assertEquals(
            listOf(FakeWatchedMaskAlertNotifier.FailureAlert("m1", "owner-a", unconfirmed = false)),
            notifier.failureAlerts,
        )
    }

    @Test
    fun `surfaces explicit unconfirmed state after timeout without cancelling alert`() = runTest {
        val emailRepo = object : MaskedEmailRepository by FakeMaskedEmailRepository() {
            override suspend fun updateMaskedEmailForAccount(
                id: String,
                params: UpdateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail?> {
                delay(20_000L)
                return Result.success(mask(id = id, state = EmailState.DISABLED))
            }
        }
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
            timeoutMs = 8_000L,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceTimeBy(8_001L)
        advanceUntilIdle()

        assertTrue("Alert must NOT be cancelled on timeout", notifier.cancelledIds.isEmpty())
        assertEquals(
            listOf(FakeWatchedMaskAlertNotifier.FailureAlert("m1", "owner-a", unconfirmed = true)),
            notifier.failureAlerts,
        )
    }

    @Test
    fun `rejects stale account A action after account B sign-in without mutating B`() = runTest {
        val emailRepo = FakeMaskedEmailRepository()
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-b",
            currentGeneration = 2L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val staleNonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", staleNonce))
        advanceUntilIdle()

        assertEquals("Stale A action must never mutate account B", 0, emailRepo.updateCalls)
        assertEquals(listOf("m1"), notifier.cancelledIds)
        assertTrue(notifier.failureAlerts.isEmpty())
    }

    @Test
    fun `refuses direct disable when App Lock is enabled at tap time and prompts unlock`() = runTest {
        val emailRepo = FakeMaskedEmailRepository()
        val watchedRepo = FakeWatchedMasksRepository(
            initial = mapOf("m1" to 100L),
            currentOwner = "owner-a",
            currentGeneration = 1L,
        )
        val notifier = FakeWatchedMaskAlertNotifier()
        val tokenStore = WatchDisableTokenStore()
        val nonce = tokenStore.issue(maskId = "m1", owner = "owner-a")
        val sut = receiver(
            watchedRepo = watchedRepo,
            emailRepo = emailRepo,
            appLockEnabled = true,
            notifier = notifier,
            tokenStore = tokenStore,
            scope = this,
        )

        sut.dispatch(disableIntent("m1", "owner-a", nonce))
        advanceUntilIdle()

        assertEquals("Locked session must not mutate mask without AppLockGate", 0, emailRepo.updateCalls)
        assertEquals(listOf("m1"), notifier.unlockRequiredIds)
        assertTrue(notifier.cancelledIds.isEmpty())
    }

    @Test
    fun `account A passes check then account B signs in before mutation acquires token issues no B update and preserves B alert`() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)!!
        val dispatcher = StandardTestDispatcher(testScheduler)

        var storedToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { storedToken != null }
            every { getToken() } answers { storedToken }
            every { saveToken(any()) } answers { storedToken = firstArg() }
            every { clearToken() } answers { storedToken = null }
        }
        val observedUpdateTokens = mutableListOf<String>()
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
            coEvery { updateMaskedEmail(any(), any(), any()) } coAnswers {
                observedUpdateTokens += firstArg<String>()
                Result.success(null)
            }
        }
        var storedDemo = false
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-disable"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val tokenStore = WatchDisableTokenStore()
        val realNotifier = WatchedMaskNotifier(app, QuickMaskNonceStore(), tokenStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(app, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = realNotifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )
        val realEmailRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = mockk<MaskedEmailCache>(relaxed = true),
            ioDispatcher = dispatcher,
            appScope = backgroundScope,
            reviewTrigger = object : ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
            sessionRepository = sessionRepo,
        )
        val realDispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realEmailRepo,
            demoRepo = DemoMaskedEmailRepositoryImpl(),
            sessionRepository = sessionRepo,
        )

        // Sign in account A, watch "shared-mask", and post A's activity alert.
        assertTrue(sessionRepo.signIn("token-account-a").isSuccess)
        val ownerA = "token-account-a".sha256Hex()
        val ownerB = "token-account-b".sha256Hex()
        watchedRepo.setWatched("shared-mask", true)
        assertTrue(
            realNotifier.showActivityAlert(
                mask = mask("shared-mask", forDomain = "a.example", state = EmailState.ENABLED),
                appLockEnabled = false,
                accountOwner = ownerA,
            ),
        )
        val nonceA = shadowOf(
            shadowOf(notificationManager).allNotifications.single().actions.first {
                it.title.toString() == app.getString(com.fastmask.R.string.watch_alert_action_disable)
            }.actionIntent,
        ).savedIntent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)!!

        // Gate right before MaskedEmailRepositoryImpl acquires the token under SessionRepositoryImpl.mutex.
        val mutationEntered = CompletableDeferred<Unit>()
        val releaseMutation = CompletableDeferred<Unit>()
        val gatedRepo = object : MaskedEmailRepository by realDispatcher {
            override suspend fun updateMaskedEmailForAccount(
                id: String,
                params: UpdateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail?> {
                mutationEntered.complete(Unit)
                releaseMutation.await()
                return realDispatcher.updateMaskedEmailForAccount(
                    id = id,
                    params = params,
                    expectedOwner = expectedOwner,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
        val handler = WatchedMaskDisableHandler(
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            alertNotifier = realNotifier,
            disableTokenStore = tokenStore,
            timeoutMs = WatchedMaskDisableHandler.DEFAULT_DISABLE_TIMEOUT_MS,
        )

        val disableDeferred = async {
            handler.handleDisable(maskId = "shared-mask", accountOwner = ownerA, nonce = nonceA)
        }
        mutationEntered.await()

        // Account A passed snapshot, nonce, App Lock, and showDisablePending checks.
        // Now account B signs in before the mutation acquires the token, watches the same maskId,
        // and receives its own alert.
        assertTrue(sessionRepo.signIn("token-account-b").isSuccess)
        watchedRepo.setWatched("shared-mask", true)
        assertTrue(
            realNotifier.showActivityAlert(
                mask = mask("shared-mask", forDomain = "b.example", state = EmailState.ENABLED),
                appLockEnabled = false,
                accountOwner = ownerB,
            ),
        )

        releaseMutation.complete(Unit)
        val outcome = disableDeferred.await()

        assertEquals(WatchDisableOutcome.REJECTED_STALE, outcome)
        assertTrue("No JMAP update may be issued after B sign-in", observedUpdateTokens.isEmpty())
        val remaining = shadowOf(notificationManager).allNotifications
        assertEquals(1, remaining.size)
        val remainingText = remaining.single().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Account B's notification must remain untouched", remainingText.contains("b.example"))
    }

    @Test
    fun `same-token re-login with new same-mask alert before stale action completes preserves new alert`() = runTest {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = app.getSystemService(NotificationManager::class.java)!!
        val dispatcher = StandardTestDispatcher(testScheduler)

        var storedToken: String? = null
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { storedToken != null }
            every { getToken() } answers { storedToken }
            every { saveToken(any()) } answers { storedToken = firstArg() }
            every { clearToken() } answers { storedToken = null }
        }
        val updateInFlight = CompletableDeferred<Unit>()
        val releaseUpdate = CompletableDeferred<Unit>()
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
            coEvery { updateMaskedEmail(any(), any(), any()) } coAnswers {
                updateInFlight.complete(Unit)
                releaseUpdate.await()
                Result.success(null)
            }
        }
        var storedDemo = false
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        val watchedDataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(temp.newFolder("ds-same-token"), "watched.preferences_pb") },
        )
        val watchedStore = WatchedMasksStore(watchedDataStore)
        val tokenStore = WatchDisableTokenStore()
        val realNotifier = WatchedMaskNotifier(app, QuickMaskNonceStore(), tokenStore)
        val scheduler = FakeWatchedMaskSyncScheduler()
        val sessionRepo = SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(app, dispatcher),
            maskCache = mockk<MaskedEmailCache>(relaxed = true),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = watchedStore,
            watchedMaskSyncScheduler = scheduler,
            watchedMaskAlertNotifier = realNotifier,
            widgetSetting = FakeWidgetSetting(),
            ioDispatcher = dispatcher,
        )
        val watchedRepo = WatchedMasksRepositoryImpl(
            store = watchedStore,
            tokenStorage = tokenStorage,
            sessionRepository = sessionRepo,
            watchSettings = FakeWatchSettings(),
            syncScheduler = scheduler,
            ioDispatcher = dispatcher,
        )
        val realEmailRepo = MaskedEmailRepositoryImpl(
            jmapApi = jmapApi,
            tokenStorage = tokenStorage,
            cache = mockk<MaskedEmailCache>(relaxed = true),
            ioDispatcher = dispatcher,
            appScope = backgroundScope,
            reviewTrigger = object : ReviewTrigger {
                override suspend fun onMaskCreated() = Unit
            },
            sessionRepository = sessionRepo,
        )
        val realDispatcher = MaskedEmailRepositoryDispatcher(
            realRepo = realEmailRepo,
            demoRepo = DemoMaskedEmailRepositoryImpl(),
            sessionRepository = sessionRepo,
        )

        val sameToken = "token-same-account"
        val owner = sameToken.sha256Hex()

        // Session 1: sign in, watch "shared-mask", post alert 1, start disable (pauses mid-HTTP).
        assertTrue(sessionRepo.signIn(sameToken).isSuccess)
        watchedRepo.setWatched("shared-mask", true)
        assertTrue(
            realNotifier.showActivityAlert(
                mask = mask("shared-mask", forDomain = "old-session.example", state = EmailState.ENABLED),
                appLockEnabled = false,
                accountOwner = owner,
            ),
        )
        val nonce1 = shadowOf(
            shadowOf(notificationManager).allNotifications.single().actions.first {
                it.title.toString() == app.getString(com.fastmask.R.string.watch_alert_action_disable)
            }.actionIntent,
        ).savedIntent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)!!

        val handler = WatchedMaskDisableHandler(
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = realDispatcher,
            appLockSetting = FakeAppLockSetting(enabled = false),
            alertNotifier = realNotifier,
            disableTokenStore = tokenStore,
            timeoutMs = WatchedMaskDisableHandler.DEFAULT_DISABLE_TIMEOUT_MS,
        )

        val disabledDeferred = async {
            handler.handleDisable(maskId = "shared-mask", accountOwner = owner, nonce = nonce1)
        }
        updateInFlight.await()

        // Sign out and sign back in with the SAME token (identical owner hash, new generation),
        // re-watch the same mask, and post a new alert for the new session.
        sessionRepo.signOut()
        assertTrue(sessionRepo.signIn(sameToken).isSuccess)
        watchedRepo.setWatched("shared-mask", true)
        assertTrue(
            realNotifier.showActivityAlert(
                mask = mask("shared-mask", forDomain = "new-session.example", state = EmailState.ENABLED),
                appLockEnabled = false,
                accountOwner = owner,
            ),
        )

        // Release the stale gen-1 completion and verify it fails closed as REJECTED_STALE
        // while the new session's alert survives.
        releaseUpdate.complete(Unit)
        assertEquals(WatchDisableOutcome.REJECTED_STALE, disabledDeferred.await())

        val afterDisabled = shadowOf(notificationManager).allNotifications
        assertEquals("New session's alert must not be cancelled by stale DISABLED completion", 1, afterDisabled.size)
        val afterDisabledText = afterDisabled.single().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(afterDisabledText.contains("new-session.example"))

        // Also verify the REJECTED_STALE path on same-token re-login: pause before mutation acquires token.
        val nonce2 = shadowOf(
            afterDisabled.single().actions.first {
                it.title.toString() == app.getString(com.fastmask.R.string.watch_alert_action_disable)
            }.actionIntent,
        ).savedIntent.getStringExtra(EXTRA_WATCH_DISABLE_NONCE)!!
        val preMutationEntered = CompletableDeferred<Unit>()
        val releasePreMutation = CompletableDeferred<Unit>()
        val gatedRepo = object : MaskedEmailRepository by realDispatcher {
            override suspend fun updateMaskedEmailForAccount(
                id: String,
                params: UpdateMaskedEmailParams,
                expectedOwner: String,
                expectedGeneration: Long,
            ): Result<MaskedEmail?> {
                preMutationEntered.complete(Unit)
                releasePreMutation.await()
                return realDispatcher.updateMaskedEmailForAccount(id, params, expectedOwner, expectedGeneration)
            }
        }
        val gatedHandler = WatchedMaskDisableHandler(
            watchedMasksRepository = watchedRepo,
            maskedEmailRepository = gatedRepo,
            appLockSetting = FakeAppLockSetting(enabled = false),
            alertNotifier = realNotifier,
            disableTokenStore = tokenStore,
            timeoutMs = WatchedMaskDisableHandler.DEFAULT_DISABLE_TIMEOUT_MS,
        )

        val staleDeferred = async {
            gatedHandler.handleDisable(maskId = "shared-mask", accountOwner = owner, nonce = nonce2)
        }
        preMutationEntered.await()

        // Sign out and re-login with the same token again, posting a fresh alert for the same mask.
        sessionRepo.signOut()
        assertTrue(sessionRepo.signIn(sameToken).isSuccess)
        watchedRepo.setWatched("shared-mask", true)
        assertTrue(
            realNotifier.showActivityAlert(
                mask = mask("shared-mask", forDomain = "third-session.example", state = EmailState.ENABLED),
                appLockEnabled = false,
                accountOwner = owner,
            ),
        )

        releasePreMutation.complete(Unit)
        assertEquals(WatchDisableOutcome.REJECTED_STALE, staleDeferred.await())

        val afterStale = shadowOf(notificationManager).allNotifications
        assertEquals("New session's alert must not be cancelled by stale REJECTED_STALE completion", 1, afterStale.size)
        val afterStaleText = afterStale.single().extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(afterStaleText.contains("third-session.example"))
    }
}
