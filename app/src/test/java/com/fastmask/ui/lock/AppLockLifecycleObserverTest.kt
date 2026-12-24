package com.fastmask.ui.lock

import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.testutil.FakeAppLockSetting
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class AppLockLifecycleObserverTest {

    private class FakeLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun fakeBundle(): Bundle {
        val values = mutableMapOf<String, Any?>()
        return mockk {
            every { putBoolean(any(), any()) } answers { values[firstArg()] = secondArg<Boolean>() }
            every { putString(any(), any()) } answers { values[firstArg()] = secondArg<String?>() }
            every { getBoolean(any(), any()) } answers {
                values[firstArg()] as? Boolean ?: secondArg()
            }
            every { getString(any()) } answers { values[firstArg()] as? String }
        }
    }

    @Test
    fun `two-Activity flow where B shortens timeout to IMMEDIATE while A is stopped locks A on resume before rendering unlocked content`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 10_000L
            val processState = ProcessLockState()
            val appLockSetting = FakeAppLockSetting(
                enabled = true,
                timeout = AppLockTimeout.FIVE_MINUTES,
            )

            // Activity A: unlocked with stale Compose-collected FIVE_MINUTES timeout.
            val ownerA = FakeLifecycleOwner()
            var unlockA: (() -> Unit)? = null
            val gateA = AppLockGate(
                launcher = { _, _, onSuccess, _, onFinished ->
                    unlockA = {
                        onSuccess()
                        onFinished()
                    }
                    true
                },
                nowMillis = { now },
                processState = processState,
            )
            // Gate async read with a deferred so we can assert checkingResume before read completes.
            val authoritativeReadA = CompletableDeferred<AppLockTimeout>()
            val staleTimeoutA = AppLockTimeout.FIVE_MINUTES
            val observerA = AppLockLifecycleObserver(
                lockGate = gateA,
                scope = TestScope(dispatcher),
                readAuthoritativeTimeout = { authoritativeReadA.await() },
                isAppLockEnabledNow = { true },
                currentTimeoutNow = { staleTimeoutA },
                isChangingConfigurations = { false },
                isFinishing = { false },
                ioDispatcher = dispatcher,
            )
            ownerA.registry.addObserver(observerA)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            gateA.restore(
                savedInstanceState = null,
                lockAtLaunch = appLockSetting.lockAtLaunch(),
                timeoutMillis = appLockSetting.timeoutAtLaunch().durationMillis,
            )
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

            // User unlocks A.
            gateA.consumeAutoPrompt(mockk(relaxed = true), "Unlock")
            unlockA?.invoke()
            gateA.onUnlockAnimationFinished()
            assertFalse(gateA.locked)

            // A stops with FIVE_MINUTES grace; Compose collection stops so staleTimeoutA remains FIVE_MINUTES.
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertFalse(gateA.locked)

            // Fresh Activity B launches, unlocks, and shortens the authoritative setting to IMMEDIATE.
            now += 10_000L
            val ownerB = FakeLifecycleOwner()
            val gateB = AppLockGate(
                launcher = { _, _, _, _, _ -> true },
                nowMillis = { now },
                processState = processState,
            )
            val observerB = AppLockLifecycleObserver(
                lockGate = gateB,
                scope = TestScope(dispatcher),
                readAuthoritativeTimeout = { appLockSetting.timeoutAtLaunch() },
                isAppLockEnabledNow = { true },
                currentTimeoutNow = { appLockSetting.timeout },
                isChangingConfigurations = { false },
                isFinishing = { true },
                ioDispatcher = dispatcher,
            )
            ownerB.registry.addObserver(observerB)
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            gateB.restore(
                savedInstanceState = null,
                lockAtLaunch = appLockSetting.lockAtLaunch(),
                timeoutMillis = appLockSetting.timeoutAtLaunch().durationMillis,
            )
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            appLockSetting.setAppLockTimeout(AppLockTimeout.IMMEDIATE)
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            ownerB.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)

            // Activity A resumes within the old 5-minute grace (only 15s elapsed) while staleTimeoutA is still FIVE_MINUTES.
            now += 5_000L
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            runCurrent()

            // Before the authoritative read completes, A must hide unlocked content (checkingResume = true)
            // and must NOT consume the marker or render unlocked content.
            assertTrue("Unlocked content must be blocked while authoritative timeout read is in flight", gateA.checkingResume)
            assertFalse(gateA.locked)

            // Complete the authoritative read with the updated setting from appLockSetting (IMMEDIATE).
            authoritativeReadA.complete(appLockSetting.timeoutAtLaunch())
            advanceUntilIdle()

            assertFalse(gateA.checkingResume)
            assertTrue("A must lock once authoritative IMMEDIATE timeout is read", gateA.locked)
            assertTrue(gateA.autoPromptPending)
        }

    @Test
    fun `two-Activity flow where B shortens timeout from FIVE_MINUTES to ONE_MINUTE enforces new duration on A resume`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 10_000L
            val processState = ProcessLockState()
            val appLockSetting = FakeAppLockSetting(
                enabled = true,
                timeout = AppLockTimeout.FIVE_MINUTES,
            )

            val ownerA = FakeLifecycleOwner()
            val gateA = AppLockGate(
                launcher = { _, _, _, _, _ -> true },
                nowMillis = { now },
                processState = processState,
            )
            val staleTimeoutA = AppLockTimeout.FIVE_MINUTES
            val observerA = AppLockLifecycleObserver(
                lockGate = gateA,
                scope = TestScope(dispatcher),
                readAuthoritativeTimeout = { appLockSetting.timeoutAtLaunch() },
                isAppLockEnabledNow = { true },
                currentTimeoutNow = { staleTimeoutA },
                isChangingConfigurations = { false },
                isFinishing = { false },
                ioDispatcher = dispatcher,
            )
            ownerA.registry.addObserver(observerA)
            gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = staleTimeoutA.durationMillis)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertFalse(gateA.locked)

            // Activity B shortens timeout to ONE_MINUTE while A is stopped.
            appLockSetting.setAppLockTimeout(AppLockTimeout.ONE_MINUTE)

            // 90s elapsed: within old 5-minute grace, but past new 1-minute grace -> must lock.
            now += 90_000L
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            advanceUntilIdle()

            assertFalse(gateA.checkingResume)
            assertTrue(gateA.locked)
            assertTrue(gateA.autoPromptPending)
        }

    @Test
    fun `two-Activity flow where B shortens timeout to ONE_MINUTE keeps A unlocked when resumed within new grace`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 10_000L
            val processState = ProcessLockState()
            val appLockSetting = FakeAppLockSetting(
                enabled = true,
                timeout = AppLockTimeout.FIVE_MINUTES,
            )

            val ownerA = FakeLifecycleOwner()
            val gateA = AppLockGate(
                launcher = { _, _, _, _, _ -> true },
                nowMillis = { now },
                processState = processState,
            )
            val staleTimeoutA = AppLockTimeout.FIVE_MINUTES
            val observerA = AppLockLifecycleObserver(
                lockGate = gateA,
                scope = TestScope(dispatcher),
                readAuthoritativeTimeout = { appLockSetting.timeoutAtLaunch() },
                isAppLockEnabledNow = { true },
                currentTimeoutNow = { staleTimeoutA },
                isChangingConfigurations = { false },
                isFinishing = { false },
                ioDispatcher = dispatcher,
            )
            ownerA.registry.addObserver(observerA)
            gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = staleTimeoutA.durationMillis)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

            appLockSetting.setAppLockTimeout(AppLockTimeout.ONE_MINUTE)

            // 30s elapsed: within the new 1-minute grace -> stays unlocked and clears checkingResume.
            now += 30_000L
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            advanceUntilIdle()

            assertFalse(gateA.checkingResume)
            assertFalse(gateA.locked)
            assertFalse(gateA.autoPromptPending)
        }

    @Test
    fun `async authoritative timeout read failure fails closed and locks`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 10_000L
        val processState = ProcessLockState()
        val owner = FakeLifecycleOwner()
        val gate = AppLockGate(
            launcher = { _, _, _, _, _ -> true },
            nowMillis = { now },
            processState = processState,
        )
        val observer = AppLockLifecycleObserver(
            lockGate = gate,
            scope = TestScope(dispatcher),
            readAuthoritativeTimeout = { throw IOException("DataStore read failed") },
            isAppLockEnabledNow = { true },
            currentTimeoutNow = { AppLockTimeout.FIVE_MINUTES },
            isChangingConfigurations = { false },
            isFinishing = { false },
            ioDispatcher = dispatcher,
        )
        owner.registry.addObserver(observer)
        gate.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = AppLockTimeout.FIVE_MINUTES.durationMillis)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(gate.locked)

        now += 5_000L
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        advanceUntilIdle()

        assertFalse(gate.checkingResume)
        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `new ON_STOP superseding an in-flight resume check fails closed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 10_000L
        val processState = ProcessLockState()
        val owner = FakeLifecycleOwner()
        val gate = AppLockGate(
            launcher = { _, _, _, _, _ -> true },
            nowMillis = { now },
            processState = processState,
        )
        val pendingRead = CompletableDeferred<AppLockTimeout>()
        val observer = AppLockLifecycleObserver(
            lockGate = gate,
            scope = TestScope(dispatcher),
            readAuthoritativeTimeout = { pendingRead.await() },
            isAppLockEnabledNow = { true },
            currentTimeoutNow = { AppLockTimeout.FIVE_MINUTES },
            isChangingConfigurations = { false },
            isFinishing = { false },
            ioDispatcher = dispatcher,
        )
        owner.registry.addObserver(observer)
        gate.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = AppLockTimeout.FIVE_MINUTES.durationMillis)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

        // Resume starts async check.
        now += 5_000L
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        runCurrent()
        assertTrue(gate.checkingResume)
        assertFalse(gate.locked)

        // New ON_STOP arrives before async read completes -> must fail closed immediately.
        now += 1_000L
        owner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertFalse(gate.checkingResume)
        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)

        // Even if the superseded read subsequently resolves with ONE_HOUR, gate stays locked.
        pendingRead.complete(AppLockTimeout.ONE_HOUR)
        advanceUntilIdle()
        assertTrue(gate.locked)
        assertFalse(gate.checkingResume)
    }

    @Test
    fun `configuration change while resume check is in flight preserves background marker for recreated Activity`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var now = 10_000L
            val processState = ProcessLockState()
            val ownerA = FakeLifecycleOwner()
            val gateA = AppLockGate(
                launcher = { _, _, _, _, _ -> true },
                nowMillis = { now },
                processState = processState,
            )
            val pendingRead = CompletableDeferred<AppLockTimeout>()
            var changingConfigs = false
            val observerA = AppLockLifecycleObserver(
                lockGate = gateA,
                scope = TestScope(dispatcher),
                readAuthoritativeTimeout = { pendingRead.await() },
                isAppLockEnabledNow = { true },
                currentTimeoutNow = { AppLockTimeout.FIVE_MINUTES },
                isChangingConfigurations = { changingConfigs },
                isFinishing = { false },
                ioDispatcher = dispatcher,
            )
            ownerA.registry.addObserver(observerA)
            gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = AppLockTimeout.FIVE_MINUTES.durationMillis)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

            // Resume starts async check, marker is not consumed yet.
            now += 5_000L
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            runCurrent()
            assertTrue(gateA.checkingResume)

            // Activity rotates before async read completes.
            changingConfigs = true
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            val savedBundle = fakeBundle()
            gateA.save(savedBundle, isChangingConfigurations = true)
            ownerA.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)

            // Recreated Activity restores with authoritative IMMEDIATE timeout -> must lock!
            val recreatedA = AppLockGate(
                launcher = { _, _, _, _, _ -> true },
                nowMillis = { now },
                processState = processState,
            )
            recreatedA.restore(
                savedInstanceState = savedBundle,
                lockAtLaunch = true,
                timeoutMillis = AppLockTimeout.IMMEDIATE.durationMillis,
            )
            assertTrue(recreatedA.locked)
            assertTrue(recreatedA.autoPromptPending)
        }
}
