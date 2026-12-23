package com.fastmask.ui.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.api.JmapApi
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.ExportCache
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.data.local.PinnedMasksStore
import com.fastmask.data.local.TokenStorage
import com.fastmask.data.repository.DemoMaskedEmailRepositoryImpl
import com.fastmask.data.session.SessionRepositoryImpl
import com.fastmask.data.session.SessionStore
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AppLockSetting
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WidgetOptInTest {

    private fun testUpdater(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        sessionRepository: SessionRepository,
        appLockSetting: AppLockSetting,
        widgetSetting: FakeWidgetSetting,
        onUpdate: () -> Unit,
    ): FastMaskWidgetUpdater {
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        return FastMaskWidgetUpdater(
            appScope = scope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = FakeMaskedEmailRepository(),
            sessionRepository = sessionRepository,
            appLockSetting = appLockSetting,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { onUpdate() },
            debounceWindowMs = 0L,
        )
    }

    private fun realSessionRepository(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        widgetSetting: WidgetSetting,
        initialHasToken: Boolean = true,
    ): SessionRepositoryImpl {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        var hasToken = initialHasToken
        var storedDemo = false
        val tokenStorage = mockk<TokenStorage> {
            every { hasToken() } answers { hasToken }
            every { saveToken(any()) } answers { hasToken = true }
            every { clearToken() } answers { hasToken = false }
        }
        val jmapApi = mockk<JmapApi> {
            justRun { clearSession() }
            coEvery { getSession(any()) } returns Result.success(mockk(relaxed = true))
        }
        val sessionStore = mockk<SessionStore> {
            coEvery { isDemo() } answers { storedDemo }
            coEvery { startDemo() } answers { storedDemo = true }
            coEvery { endDemo() } answers { storedDemo = false }
            every { tutorialCompleted } returns flowOf(false)
            coJustRun { completeTutorial() }
        }
        return SessionRepositoryImpl(
            tokenStorage = tokenStorage,
            jmapApi = jmapApi,
            store = sessionStore,
            demoRepository = DemoMaskedEmailRepositoryImpl(),
            exportCache = ExportCache(context, dispatcher),
            maskCache = MaskedEmailCache(context, scope, dispatcher),
            pinnedMasksStore = mockk<PinnedMasksStore>(relaxed = true),
            watchedMasksStore = mockk(relaxed = true),
            watchedMaskSyncScheduler = mockk(relaxed = true),
            watchedMaskAlertNotifier = mockk(relaxed = true),
            widgetSetting = widgetSetting,
            ioDispatcher = dispatcher,
        )
    }

    @Test
    fun `evaluateWidgetOptInGate returns ShowSheet with generation when unlocked and signed in`() = runTest {
        val appLockStore = AppLockStore(FakePreferencesDataStore())
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)

        assertEquals(
            WidgetOptInGateResult.ShowSheet(accountGeneration = 0L),
            evaluateWidgetOptInGate(appLockStore, sessionRepository),
        )
    }

    @Test
    fun `evaluateWidgetOptInGate fails closed to Locked when App Lock is armed or unreadable`() = runTest {
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)

        val armedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        assertEquals(
            WidgetOptInGateResult.Locked,
            evaluateWidgetOptInGate(armedStore, sessionRepository),
        )

        val brokenStore = AppLockStore(
            FakePreferencesDataStore().apply { readFailure = IOException("storage error") },
        )
        assertEquals(
            WidgetOptInGateResult.Locked,
            evaluateWidgetOptInGate(brokenStore, sessionRepository),
        )
    }

    @Test
    fun `evaluateWidgetOptInGate returns NotAccount when signed out, demo, or session unreadable`() = runTest {
        val unlockedStore = AppLockStore(FakePreferencesDataStore())

        assertEquals(
            WidgetOptInGateResult.NotAccount,
            evaluateWidgetOptInGate(unlockedStore, FakeSessionRepository(initial = Session.SIGNED_OUT)),
        )
        assertEquals(
            WidgetOptInGateResult.NotAccount,
            evaluateWidgetOptInGate(unlockedStore, FakeSessionRepository(initial = Session.DEMO)),
        )

        val delegate = FakeSessionRepository(initial = Session.ACCOUNT)
        val brokenSession = object : SessionRepository by delegate {
            override suspend fun currentSnapshot(): SessionSnapshot = throw IOException("session error")
        }
        assertEquals(
            WidgetOptInGateResult.NotAccount,
            evaluateWidgetOptInGate(unlockedStore, brokenSession),
        )
    }

    @Test
    fun `confirmWidgetOptIn enables widget addresses and refreshes widgets when unlocked account`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appLockStore = AppLockStore(FakePreferencesDataStore())
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
        val widgetSetting = FakeWidgetSetting(show = false)
        var refreshCount = 0
        val updater = testUpdater(dispatcher, sessionRepository, appLockStore, widgetSetting) {
            refreshCount++
        }
        val gate = evaluateWidgetOptInGate(appLockStore, sessionRepository) as WidgetOptInGateResult.ShowSheet

        val result = confirmWidgetOptIn(
            appLockSetting = appLockStore,
            sessionRepository = sessionRepository,
            widgetSetting = widgetSetting,
            widgetUpdater = updater,
            expectedAccountGeneration = gate.accountGeneration,
        )

        assertEquals(WidgetOptInConfirmResult.SAVED, result)
        assertTrue(widgetSetting.showAddresses.first())
        assertEquals(listOf(true), widgetSetting.setCalls)
        assertEquals(1, refreshCount)
    }

    @Test
    fun `confirmWidgetOptIn returns WRITE_FAILED and skips refresh when WidgetSetting throws`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appLockStore = AppLockStore(FakePreferencesDataStore())
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)
        val delegate = FakeWidgetSetting(show = false)
        var failWrite = true
        val flakyWidgetSetting = object : WidgetSetting by delegate {
            override suspend fun setShowAddresses(show: Boolean) {
                if (failWrite) throw IOException("storage full")
                delegate.setShowAddresses(show)
            }
        }
        var refreshCount = 0
        val updater = testUpdater(dispatcher, sessionRepository, appLockStore, delegate) {
            refreshCount++
        }
        val gate = evaluateWidgetOptInGate(appLockStore, sessionRepository) as WidgetOptInGateResult.ShowSheet

        val failedResult = confirmWidgetOptIn(
            appLockSetting = appLockStore,
            sessionRepository = sessionRepository,
            widgetSetting = flakyWidgetSetting,
            widgetUpdater = updater,
            expectedAccountGeneration = gate.accountGeneration,
        )

        assertEquals(WidgetOptInConfirmResult.WRITE_FAILED, failedResult)
        assertFalse(delegate.showAddresses.first())
        assertTrue(delegate.setCalls.isEmpty())
        assertEquals(0, refreshCount)

        // Retrying once storage recovers persists the opt-in and refreshes widgets.
        failWrite = false
        val retryResult = confirmWidgetOptIn(
            appLockSetting = appLockStore,
            sessionRepository = sessionRepository,
            widgetSetting = flakyWidgetSetting,
            widgetUpdater = updater,
            expectedAccountGeneration = gate.accountGeneration,
        )

        assertEquals(WidgetOptInConfirmResult.SAVED, retryResult)
        assertTrue(delegate.showAddresses.first())
        assertEquals(listOf(true), delegate.setCalls)
        assertEquals(1, refreshCount)
    }

    @Test
    fun `confirmWidgetOptIn performs no write and refreshes when locked or signed out`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)

        val lockedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        val accountSession = FakeSessionRepository(initial = Session.ACCOUNT)
        val lockedWidgetSetting = FakeWidgetSetting(show = false)
        var lockedRefreshes = 0
        val lockedUpdater = testUpdater(dispatcher, accountSession, lockedStore, lockedWidgetSetting) {
            lockedRefreshes++
        }

        assertEquals(
            WidgetOptInConfirmResult.LOCKED,
            confirmWidgetOptIn(lockedStore, accountSession, lockedWidgetSetting, lockedUpdater, 0L),
        )
        assertFalse(lockedWidgetSetting.showAddresses.first())
        assertTrue(lockedWidgetSetting.setCalls.isEmpty())
        assertEquals(1, lockedRefreshes)

        val unlockedStore = AppLockStore(FakePreferencesDataStore())
        val signedOutSession = FakeSessionRepository(initial = Session.SIGNED_OUT)
        val signedOutWidgetSetting = FakeWidgetSetting(show = false)
        var signedOutRefreshes = 0
        val signedOutUpdater = testUpdater(dispatcher, signedOutSession, unlockedStore, signedOutWidgetSetting) {
            signedOutRefreshes++
        }

        assertEquals(
            WidgetOptInConfirmResult.NOT_ACCOUNT,
            confirmWidgetOptIn(unlockedStore, signedOutSession, signedOutWidgetSetting, signedOutUpdater, 0L),
        )
        assertFalse(signedOutWidgetSetting.showAddresses.first())
        assertTrue(signedOutWidgetSetting.setCalls.isEmpty())
        assertEquals(1, signedOutRefreshes)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `suspended confirmation during account replacement does not opt in the new account`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val widgetSetting = FakeWidgetSetting(show = false)
        val sessionRepository = realSessionRepository(dispatcher, widgetSetting, initialHasToken = true)

        val baseStore = FakePreferencesDataStore()
        val gate = evaluateWidgetOptInGate(AppLockStore(baseStore), sessionRepository) as WidgetOptInGateResult.ShowSheet

        // Pause confirmWidgetOptIn during its App Lock check while account B signs in concurrently.
        val lockCheckStarted = CompletableDeferred<Unit>()
        val resumeLockCheck = CompletableDeferred<Unit>()
        val pausingDataStore = object : DataStore<Preferences> by baseStore {
            override val data: Flow<Preferences> = flow {
                lockCheckStarted.complete(Unit)
                resumeLockCheck.await()
                emitAll(baseStore.data)
            }
        }
        val pausingAppLockStore = AppLockStore(pausingDataStore)
        var refreshCount = 0
        val updater = testUpdater(dispatcher, sessionRepository, AppLockStore(baseStore), widgetSetting) {
            refreshCount++
        }

        val confirmDeferred = async(dispatcher) {
            confirmWidgetOptIn(
                appLockSetting = pausingAppLockStore,
                sessionRepository = sessionRepository,
                widgetSetting = widgetSetting,
                widgetUpdater = updater,
                expectedAccountGeneration = gate.accountGeneration,
            )
        }
        runCurrent()
        lockCheckStarted.await()

        // Account B signs in while account A's confirmation is suspended.
        assertTrue(sessionRepository.signIn("token-account-b").isSuccess)
        assertFalse(widgetSetting.showAddresses.first())

        // Resume account A's confirmation: it must be rejected and leave account B opted out.
        resumeLockCheck.complete(Unit)
        assertEquals(WidgetOptInConfirmResult.NOT_ACCOUNT, confirmDeferred.await())
        assertFalse(widgetSetting.showAddresses.first())
        assertEquals(listOf(false), widgetSetting.setCalls)
        assertEquals(1, refreshCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `in-flight opt-in write is serialized against concurrent signIn so new account stays opted out`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val baseWidgetSetting = FakeWidgetSetting(show = false)
        val writeStarted = CompletableDeferred<Unit>()
        val allowWriteToFinish = CompletableDeferred<Unit>()
        val pausingWidgetSetting = object : WidgetSetting by baseWidgetSetting {
            override suspend fun setShowAddresses(show: Boolean) {
                if (show) {
                    writeStarted.complete(Unit)
                    allowWriteToFinish.await()
                }
                baseWidgetSetting.setShowAddresses(show)
            }
        }
        val sessionRepository = realSessionRepository(dispatcher, pausingWidgetSetting, initialHasToken = true)
        val appLockStore = AppLockStore(FakePreferencesDataStore())
        val gate = evaluateWidgetOptInGate(appLockStore, sessionRepository) as WidgetOptInGateResult.ShowSheet
        val updater = testUpdater(dispatcher, sessionRepository, appLockStore, baseWidgetSetting) {}

        val confirmDeferred = async(dispatcher) {
            confirmWidgetOptIn(
                appLockSetting = appLockStore,
                sessionRepository = sessionRepository,
                widgetSetting = pausingWidgetSetting,
                widgetUpdater = updater,
                expectedAccountGeneration = gate.accountGeneration,
            )
        }
        runCurrent()
        writeStarted.await()

        // Start signing in account B while account A's preference write is mid-flight.
        val signInDeferred = async(dispatcher) {
            sessionRepository.signIn("token-account-b")
        }
        runCurrent()
        assertFalse("signIn must wait for in-flight opt-in write to release session mutex", signInDeferred.isCompleted)

        allowWriteToFinish.complete(Unit)
        assertEquals(WidgetOptInConfirmResult.SAVED, confirmDeferred.await())
        assertTrue(signInDeferred.await().isSuccess)

        // Account B's clearAccountCaches() ran after A's write, so B stays opted out.
        assertFalse(baseWidgetSetting.showAddresses.first())
        assertEquals(listOf(true, false), baseWidgetSetting.setCalls)
    }

    @Test
    fun `opt-in intent targets WidgetOptInActivity with distinct URI and no extras`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val intent = WidgetOptInActivity.intent(context)

        assertEquals(WidgetOptInActivity::class.java.name, intent.component?.className)
        assertEquals("fastmask://widget-opt-in", intent.dataString)
        assertNull(intent.extras)
    }

    @Test
    fun `manifest declares WidgetOptInActivity unexported, transient, and translucent`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val match = Regex(
            """<activity\b[^>]*android:name="\.ui\.widget\.WidgetOptInActivity"[^>]*/>""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(manifest)

        val tag = match?.value
        assertTrue("WidgetOptInActivity declaration missing from AndroidManifest.xml", tag != null)
        assertTrue(tag!!.contains("""android:exported="false""""))
        assertTrue(tag.contains("""android:excludeFromRecents="true""""))
        assertTrue(tag.contains("""android:noHistory="true""""))
        assertTrue(tag.contains("""android:theme="@style/Theme.FastMask.TranslucentDialog""""))
    }
}
