package com.fastmask.ui.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.fastmask.data.local.AppLockStore
import com.fastmask.data.local.MaskedEmailCache
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.WidgetSetting
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.FakePreferencesDataStore
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeWidgetSetting
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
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
        appLockStore: AppLockStore,
        widgetSetting: FakeWidgetSetting,
        onUpdate: () -> Unit,
    ): FastMaskWidgetUpdater {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        return FastMaskWidgetUpdater(
            appScope = scope,
            ioDispatcher = dispatcher,
            maskedEmailRepository = FakeMaskedEmailRepository(),
            maskedEmailCache = MaskedEmailCache(context, scope, dispatcher),
            sessionRepository = sessionRepository,
            appLockStore = appLockStore,
            widgetSetting = widgetSetting,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            updateWidgets = { onUpdate() },
            debounceWindowMs = 0L,
        )
    }

    @Test
    fun `evaluateWidgetOptInGate returns SHOW_SHEET when unlocked and signed in`() = runTest {
        val appLockStore = AppLockStore(FakePreferencesDataStore())
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)

        assertEquals(
            WidgetOptInGateResult.SHOW_SHEET,
            evaluateWidgetOptInGate(appLockStore, sessionRepository),
        )
    }

    @Test
    fun `evaluateWidgetOptInGate fails closed to LOCKED when App Lock is armed or unreadable`() = runTest {
        val sessionRepository = FakeSessionRepository(initial = Session.ACCOUNT)

        val armedStore = AppLockStore(FakePreferencesDataStore()).apply { setAppLockEnabled(true) }
        assertEquals(
            WidgetOptInGateResult.LOCKED,
            evaluateWidgetOptInGate(armedStore, sessionRepository),
        )

        val brokenStore = AppLockStore(
            FakePreferencesDataStore().apply { readFailure = IOException("storage error") },
        )
        assertEquals(
            WidgetOptInGateResult.LOCKED,
            evaluateWidgetOptInGate(brokenStore, sessionRepository),
        )
    }

    @Test
    fun `evaluateWidgetOptInGate returns NOT_ACCOUNT when signed out, demo, or session unreadable`() = runTest {
        val unlockedStore = AppLockStore(FakePreferencesDataStore())

        assertEquals(
            WidgetOptInGateResult.NOT_ACCOUNT,
            evaluateWidgetOptInGate(unlockedStore, FakeSessionRepository(initial = Session.SIGNED_OUT)),
        )
        assertEquals(
            WidgetOptInGateResult.NOT_ACCOUNT,
            evaluateWidgetOptInGate(unlockedStore, FakeSessionRepository(initial = Session.DEMO)),
        )

        val delegate = FakeSessionRepository(initial = Session.ACCOUNT)
        val brokenSession = object : SessionRepository by delegate {
            override suspend fun current(): Session = throw IOException("session error")
        }
        assertEquals(
            WidgetOptInGateResult.NOT_ACCOUNT,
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

        val result = confirmWidgetOptIn(appLockStore, sessionRepository, widgetSetting, updater)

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

        val failedResult = confirmWidgetOptIn(appLockStore, sessionRepository, flakyWidgetSetting, updater)

        assertEquals(WidgetOptInConfirmResult.WRITE_FAILED, failedResult)
        assertFalse(delegate.showAddresses.first())
        assertTrue(delegate.setCalls.isEmpty())
        assertEquals(0, refreshCount)

        // Retrying once storage recovers persists the opt-in and refreshes widgets.
        failWrite = false
        val retryResult = confirmWidgetOptIn(appLockStore, sessionRepository, flakyWidgetSetting, updater)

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
            confirmWidgetOptIn(lockedStore, accountSession, lockedWidgetSetting, lockedUpdater),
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
            confirmWidgetOptIn(unlockedStore, signedOutSession, signedOutWidgetSetting, signedOutUpdater),
        )
        assertFalse(signedOutWidgetSetting.showAddresses.first())
        assertTrue(signedOutWidgetSetting.setCalls.isEmpty())
        assertEquals(1, signedOutRefreshes)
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
