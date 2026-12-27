package com.fastmask.ui.lock

import android.os.Bundle
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricPrompt
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppLockGateTest {

    @Before
    fun setUp() {
        AppLockGate.resetDefaultProcessStateForTest()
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
    fun `restore with lockAtLaunch arms autoPromptPending and consumeAutoPrompt clears it once launched`() {
        var launches = 0
        val launcher = UnlockPromptLauncher {
            launches++
            true
        }
        val gate = AppLockGate()

        gate.restore(savedInstanceState = null, lockAtLaunch = true)
        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)

        gate.consumeAutoPrompt(launcher, "Unlock")
        assertEquals(1, launches)
        assertTrue(gate.promptShowing)
        assertFalse(gate.autoPromptPending)

        // Second resume does not re-prompt once consumed.
        gate.consumeAutoPrompt(launcher, "Unlock")
        assertEquals(1, launches)
    }

    @Test
    fun `deferred prompt resets promptShowing and keeps autoPromptPending so Unlock never wedges`() {
        var shouldDefer = true
        var launches = 0
        val gate = AppLockGate()
        val launcher = UnlockPromptLauncher {
            launches++
            if (shouldDefer) {
                gate.onAuthenticationFinished()
                false
            } else {
                true
            }
        }

        gate.restore(savedInstanceState = null, lockAtLaunch = true)
        gate.consumeAutoPrompt(launcher, "Unlock")

        assertEquals(1, launches)
        assertFalse(gate.promptShowing)
        assertTrue(gate.autoPromptPending)

        // Manual tap while stopped also defers cleanly without locking the button.
        gate.requestUnlock(launcher, "Unlock")
        assertEquals(2, launches)
        assertFalse(gate.promptShowing)
        assertTrue(gate.autoPromptPending)

        // Once resumed, the pending auto-prompt fires and clears.
        shouldDefer = false
        gate.consumeAutoPrompt(launcher, "Unlock")
        assertEquals(3, launches)
        assertTrue(gate.promptShowing)
        assertFalse(gate.autoPromptPending)

        gate.onAuthenticationResult(
            AuthenticationResult.Error(BiometricPrompt.ERROR_USER_CANCELED, "Canceled"),
        )
        assertFalse(gate.promptShowing)
    }

    @Test
    fun `relock re-arms autoPromptPending unless a prompt is already active`() {
        val gate = AppLockGate()
        val launcher = UnlockPromptLauncher { true }

        gate.restore(savedInstanceState = null, lockAtLaunch = false)
        assertFalse(gate.locked)
        assertFalse(gate.autoPromptPending)

        // Normal ON_STOP re-locks and arms the prompt for the next resume.
        gate.relock()
        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)

        // Prompt launches (e.g. falls back to full-screen device PIN, causing ON_STOP).
        gate.consumeAutoPrompt(launcher, "Unlock")
        assertTrue(gate.promptShowing)
        assertFalse(gate.autoPromptPending)

        // ON_STOP while prompt is active must NOT re-arm autoPromptPending.
        gate.relock()
        assertFalse(gate.autoPromptPending)

        gate.onAuthenticationResult(
            AuthenticationResult.Error(BiometricPrompt.ERROR_USER_CANCELED, "Canceled"),
        )
        assertFalse(gate.promptShowing)
        assertFalse(gate.autoPromptPending)
    }

    @Test
    fun `save during unlock success animation persists unlocked state across rotation`() {
        val gate = AppLockGate()
        val launcher = UnlockPromptLauncher { true }

        gate.restore(savedInstanceState = null, lockAtLaunch = true)
        gate.consumeAutoPrompt(launcher, "Unlock")
        gate.onAuthenticationResult(
            AuthenticationResult.Success(null, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC),
        )
        assertTrue(gate.locked)
        assertTrue(gate.unlocked)

        val bundle = fakeBundle()
        gate.save(bundle, isChangingConfigurations = true)

        val restored = AppLockGate()
        restored.restore(bundle, lockAtLaunch = true)
        assertFalse(restored.locked)
        assertFalse(restored.autoPromptPending)
    }

    @Test
    fun `rotation before restore ran does not write an unlocked state that the next launch trusts`() {
        // Cold start with the lock enabled; the Activity is recreated while startup reads
        // are still in flight, so restore() has not run when onSaveInstanceState does.
        val first = AppLockGate()
        val bundle = fakeBundle()
        first.save(bundle)

        val second = AppLockGate()
        second.restore(bundle, lockAtLaunch = true)

        assertTrue("a pre-restore save must fall back to lockAtLaunch", second.locked)
        assertTrue(second.autoPromptPending)
    }

    @Test
    fun `save after restore still round-trips the locked state`() {
        val first = AppLockGate()
        first.restore(savedInstanceState = null, lockAtLaunch = true)
        val bundle = fakeBundle()
        first.save(bundle)

        val second = AppLockGate()
        second.restore(bundle, lockAtLaunch = false)

        assertTrue(second.locked)
    }

    @Test
    fun `requestUnlock does nothing when the gate is not locked`() {
        var launches = 0
        val launcher = UnlockPromptLauncher {
            launches++
            true
        }
        val gate = AppLockGate()
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.requestUnlock(launcher, "Unlock")

        assertEquals(0, launches)
        assertFalse(gate.promptShowing)
    }

    @Test
    fun `stop before restore ignores an unlocked bundle and falls back to lockAtLaunch`() {
        val first = AppLockGate()
        first.restore(savedInstanceState = null, lockAtLaunch = false)
        val bundle = fakeBundle()
        first.save(bundle) // unlocked, this process's token

        val second = AppLockGate()
        second.onStopped() // Home pressed before startup reached restore()
        second.restore(savedInstanceState = bundle, lockAtLaunch = true)

        assertTrue(second.locked)
        assertTrue(second.autoPromptPending)
    }

    @Test
    fun `without a stop before restore the same-process unlocked bundle is still trusted`() {
        val first = AppLockGate()
        first.restore(savedInstanceState = null, lockAtLaunch = false)
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = true)

        val second = AppLockGate()
        second.restore(savedInstanceState = bundle, lockAtLaunch = true)

        assertFalse(second.locked)
    }

    @Test
    fun `stop after restore relocks`() {
        val gate = AppLockGate()
        gate.restore(savedInstanceState = null, lockAtLaunch = false)
        assertFalse(gate.locked)

        gate.onStopped()

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `immediate timeout relocks on stop without waiting for onStarted`() {
        var now = 1_000L
        val gate = AppLockGate(
            nowMillis = { now },
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.onStopped(timeoutMillis = 0L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `resume within grace period stays unlocked and clears background timestamp`() {
        var now = 10_000L
        val gate = AppLockGate(
            nowMillis = { now },
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.onStopped(timeoutMillis = 60_000L)
        assertFalse(gate.locked)

        now += 59_999L
        gate.onStarted(timeoutMillis = 60_000L)
        assertFalse(gate.locked)
        assertFalse(gate.autoPromptPending)

        // A subsequent onStarted without a new onStopped must not lock using a stale timestamp.
        now += 120_000L
        gate.onStarted(timeoutMillis = 60_000L)
        assertFalse(gate.locked)
    }

    @Test
    fun `resume at or after timeout expiry relocks immediately on onStarted`() {
        var now = 10_000L
        val gate = AppLockGate(
            nowMillis = { now },
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.onStopped(timeoutMillis = 60_000L)
        assertFalse(gate.locked)

        now += 60_000L
        gate.onStarted(timeoutMillis = 60_000L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `negative monotonic clock delta fails closed and relocks`() {
        var now = 50_000L
        val gate = AppLockGate(
            nowMillis = { now },
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.onStopped(timeoutMillis = 300_000L)
        now = 49_000L
        gate.onStarted(timeoutMillis = 300_000L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `duplicate onStopped does not extend the grace period`() {
        var now = 10_000L
        val gate = AppLockGate(
            nowMillis = { now },
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false)

        gate.onStopped(timeoutMillis = 60_000L)
        now += 40_000L
        gate.onStopped(timeoutMillis = 60_000L)
        now += 25_000L // 65s since first stop, only 25s since second
        gate.onStarted(timeoutMillis = 60_000L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `process death relocks via restore even when saved bundle came from another process`() {
        val staleBundle = fakeBundle().apply {
            putBoolean("fastmask_locked", false)
            putString("fastmask_process_token", "previous-process-token")
            putBoolean("fastmask_config_change", true)
        }
        val gate = AppLockGate(
            nowMillis = { 10_000L },
        )

        gate.restore(savedInstanceState = staleBundle, lockAtLaunch = true, timeoutMillis = 300_000L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `same-process Activity destruction while stopped stays unlocked when reopened below timeout`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)

        // User backgrounds the app; OS saves state and stops, then destroys Activity while keeping process alive.
        val bundle = fakeBundle()
        first.onStopped(timeoutMillis = 60_000L)
        first.save(bundle, isChangingConfigurations = false)
        assertFalse(first.locked)

        // Reopen below grace period; ON_START may fire before async restore() completes.
        now += 59_999L
        val recreated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreated.onStarted(timeoutMillis = 0L) // pre-restore ON_START must not consume marker
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 60_000L)

        assertFalse(recreated.locked)
        assertFalse(recreated.autoPromptPending)
    }

    @Test
    fun `same-process Activity destruction while stopped relocks when reopened at or above timeout`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)

        // Both API >= 28 (onStop before save) and API < 28 (save before onStop) produce an unlocked bundle.
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = false)
        first.onStopped(timeoutMillis = 60_000L)
        assertFalse(first.locked)

        now += 60_000L
        val recreated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreated.onStarted(timeoutMillis = 0L)
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 60_000L)

        assertTrue(recreated.locked)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `same-process Activity destruction while stopped fails closed on negative clock delta`() {
        var now = 50_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 300_000L)

        val bundle = fakeBundle()
        first.onStopped(timeoutMillis = 300_000L)
        first.save(bundle, isChangingConfigurations = false)

        now = 49_999L
        val recreated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 300_000L)

        assertTrue(recreated.locked)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `same-process Activity destruction with immediate timeout relocks even if bundle was saved before onStop`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 0L)

        // API < 28 order: onSaveInstanceState runs while unlocked, then onStop relocks.
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = false)
        first.onStopped(timeoutMillis = 0L)
        assertTrue(first.locked)

        now += 1_000L
        val recreated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 0L)

        assertTrue(recreated.locked)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `same-process non-rotation recreation without background marker fails closed`() {
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { 10_000L },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 300_000L)

        // Saved without isChangingConfigurations and without a background marker: uncertain -> fail closed.
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = false)

        val recreated = AppLockGate(
            nowMillis = { 10_500L },
            processState = processState,
        )
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 300_000L)

        assertTrue(recreated.locked)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `genuine rotation stays unlocked even with immediate timeout and after prior background resume`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)

        // Brief background + resume clears the background marker.
        first.onStopped(timeoutMillis = 60_000L)
        now += 5_000L
        first.onStarted(timeoutMillis = 60_000L)
        assertFalse(first.locked)

        // Genuine foreground rotation does not call onStopped.
        now += 120_000L
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = true)

        val rotated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        rotated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 0L)

        assertFalse(rotated.locked)
        assertFalse(rotated.autoPromptPending)
    }

    @Test
    fun `config change after backgrounding still enforces expired timeout`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)

        first.onStopped(timeoutMillis = 60_000L)
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = true)

        now += 65_000L
        val recreated = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 60_000L)

        assertTrue(recreated.locked)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `process death relocks both below and above timeout`() {
        var now = 10_000L
        val oldProcess = ProcessLockState()
        val first = AppLockGate(
            nowMillis = { now },
            processState = oldProcess,
        )
        first.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 300_000L)

        val bundle = fakeBundle()
        first.onStopped(timeoutMillis = 300_000L)
        first.save(bundle, isChangingConfigurations = false)

        // Process killed and relaunched below timeout (10s < 300s).
        now += 10_000L
        val belowTimeoutNewProcess = AppLockGate(
            nowMillis = { now },
            processState = ProcessLockState(),
        )
        belowTimeoutNewProcess.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 300_000L)
        assertTrue(belowTimeoutNewProcess.locked)
        assertTrue(belowTimeoutNewProcess.autoPromptPending)

        // Process killed and relaunched above timeout (350s > 300s).
        now += 340_000L
        val aboveTimeoutNewProcess = AppLockGate(
            nowMillis = { now },
            processState = ProcessLockState(),
        )
        aboveTimeoutNewProcess.restore(savedInstanceState = bundle, lockAtLaunch = true, timeoutMillis = 300_000L)
        assertTrue(aboveTimeoutNewProcess.locked)
        assertTrue(aboveTimeoutNewProcess.autoPromptPending)
    }

    @Test
    fun `fresh Activity restore does not clear another Activity's background grace marker`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gateA = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )

        // A launches locked, user unlocks A, then backgrounds A.
        gateA.restore(savedInstanceState = null, lockAtLaunch = true, timeoutMillis = 60_000L)
        gateA.consumeAutoPrompt(UnlockPromptLauncher { true }, "Unlock")
        gateA.onAuthenticationResult(
            AuthenticationResult.Success(null, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC),
        )
        gateA.onUnlockAnimationFinished()
        assertFalse(gateA.locked)

        gateA.onStopped(timeoutMillis = 60_000L)
        assertFalse(gateA.locked)

        // Fresh standard-mode Activity B (e.g. SHARE / PROCESS_TEXT) launches and restores.
        now += 10_000L
        val gateB = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateB.restore(savedInstanceState = null, lockAtLaunch = true, timeoutMillis = 60_000L)
        assertTrue(gateB.locked)
        assertTrue(gateB.autoPromptPending)

        // Grace period for A expires (60s total since A stopped); returning to A must lock.
        now += 50_000L
        gateA.onStarted(timeoutMillis = 60_000L)
        assertTrue(gateA.locked)
        assertTrue(gateA.autoPromptPending)
    }

    @Test
    fun `fresh Activity restore preserves another Activity's unexpired grace period`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gateA = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)
        gateA.onStopped(timeoutMillis = 60_000L)

        // Fresh Activity B launches and finishes while A is still within grace.
        now += 15_000L
        val gateB = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateB.restore(savedInstanceState = null, lockAtLaunch = true, timeoutMillis = 60_000L)
        gateB.onDestroyed()
        assertTrue(gateB.locked)

        // Returning to A before 60s keeps A unlocked.
        now += 30_000L // 45s total since A stopped
        gateA.onStarted(timeoutMillis = 60_000L)
        assertFalse(gateA.locked)
        assertFalse(gateA.autoPromptPending)
    }

    @Test
    fun `multiple stopped Activities track independent grace timers`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gateA = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)
        gateA.onStopped(timeoutMillis = 60_000L)

        now += 40_000L
        val gateB = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateB.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)
        gateB.onStopped(timeoutMillis = 60_000L)

        // 65s since A stopped (expired), 25s since B stopped (still within grace).
        now += 25_000L
        gateA.onStarted(timeoutMillis = 60_000L)
        gateB.onStarted(timeoutMillis = 60_000L)

        assertTrue(gateA.locked)
        assertTrue(gateA.autoPromptPending)
        assertFalse(gateB.locked)
        assertFalse(gateB.autoPromptPending)
    }

    @Test
    fun `fresh Activity restore does not break same-process recreation timeout for another Activity`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gateA = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateA.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 60_000L)
        val bundleA = fakeBundle()
        gateA.save(bundleA, isChangingConfigurations = false)
        gateA.onStopped(timeoutMillis = 60_000L)

        // Fresh Activity B launches in the same process while A is destroyed in background.
        now += 10_000L
        val gateB = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gateB.restore(savedInstanceState = null, lockAtLaunch = true, timeoutMillis = 60_000L)

        // Recreating A after grace expiry must lock.
        now += 55_000L // 65s since A stopped
        val recreatedA = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        recreatedA.restore(savedInstanceState = bundleA, lockAtLaunch = true, timeoutMillis = 60_000L)

        assertTrue(recreatedA.locked)
        assertTrue(recreatedA.autoPromptPending)
    }

    @Test
    fun `same-process bundle without instance identity fails closed`() {
        val processState = ProcessLockState()
        val malformedBundle = fakeBundle().apply {
            putBoolean(AppLockGate.KEY_LOCKED, false)
            putString(AppLockGate.KEY_PROCESS_TOKEN, processState.processToken)
            putBoolean(AppLockGate.KEY_CONFIG_CHANGE, true)
        }
        val gate = AppLockGate(
            nowMillis = { 10_000L },
            processState = processState,
        )

        gate.restore(savedInstanceState = malformedBundle, lockAtLaunch = true, timeoutMillis = 60_000L)

        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `beginResumeCheck holds marker until completeResumeCheck and ignores stale tokens`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gate = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 300_000L)
        gate.onStopped(timeoutMillis = 300_000L)

        now += 5_000L
        val token = gate.beginResumeCheck()
        assertTrue(token != null)
        assertTrue(gate.checkingResume)
        assertFalse(gate.locked)

        // Calling beginResumeCheck again while checking is a no-op returning null.
        assertEquals(null, gate.beginResumeCheck())

        // A superseding stop fails closed and invalidates the pending token.
        gate.onStopped(timeoutMillis = 300_000L)
        assertFalse(gate.checkingResume)
        assertTrue(gate.locked)

        // Completing with the stale token must not clear the lock.
        gate.completeResumeCheck(token!!, timeoutMillis = 300_000L)
        assertTrue(gate.locked)
        assertFalse(gate.checkingResume)
    }

    @Test
    fun `failResumeCheck locks and marks relocked`() {
        var now = 10_000L
        val processState = ProcessLockState()
        val gate = AppLockGate(
            nowMillis = { now },
            processState = processState,
        )
        gate.restore(savedInstanceState = null, lockAtLaunch = false, timeoutMillis = 300_000L)
        gate.onStopped(timeoutMillis = 300_000L)

        now += 5_000L
        val token = gate.beginResumeCheck()!!
        assertTrue(gate.checkingResume)

        gate.failResumeCheck(token)
        assertFalse(gate.checkingResume)
        assertTrue(gate.locked)
        assertTrue(gate.autoPromptPending)
    }

    @Test
    fun `configuration change while prompt is showing preserves promptShowing without duplicating launch and clears on reconnected result`() {
        val processState = ProcessLockState()
        val first = AppLockGate(processState = processState)
        first.restore(savedInstanceState = null, lockAtLaunch = true)
        first.consumeAutoPrompt(UnlockPromptLauncher { true }, "Unlock")
        assertTrue(first.promptShowing)
        assertFalse(first.autoPromptPending)

        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = true)

        val recreated = AppLockGate(processState = processState)
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true)
        assertTrue(recreated.locked)
        assertTrue(recreated.promptShowing)
        assertFalse(recreated.autoPromptPending)

        // Re-entry must not launch a duplicate prompt while the surviving one is active.
        var launches = 0
        val launcher = UnlockPromptLauncher {
            launches++
            true
        }
        recreated.consumeAutoPrompt(launcher, "Unlock")
        recreated.requestUnlock(launcher, "Unlock")
        assertEquals(0, launches)

        // Reconnected cancel clears promptShowing so the user can tap Unlock again.
        recreated.onAuthenticationResult(
            AuthenticationResult.Error(BiometricPrompt.ERROR_USER_CANCELED, "Canceled"),
        )
        assertFalse(recreated.promptShowing)
        assertTrue(recreated.locked)

        recreated.requestUnlock(launcher, "Unlock")
        assertEquals(1, launches)
        assertTrue(recreated.promptShowing)

        // Reconnected success unlocks cleanly.
        recreated.onAuthenticationResult(
            AuthenticationResult.Success(null, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC),
        )
        assertFalse(recreated.promptShowing)
        assertTrue(recreated.unlocked)
    }

    @Test
    fun `non-configuration-change destruction while prompt is showing does not leave promptShowing stuck`() {
        val processState = ProcessLockState()
        val first = AppLockGate(processState = processState)
        first.restore(savedInstanceState = null, lockAtLaunch = true)
        first.consumeAutoPrompt(UnlockPromptLauncher { true }, "Unlock")
        assertTrue(first.promptShowing)

        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = false)

        val recreated = AppLockGate(processState = processState)
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true)
        assertTrue(recreated.locked)
        assertFalse(recreated.promptShowing)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `stop before restore after rotation with prompt showing does not leave promptShowing stuck`() {
        val processState = ProcessLockState()
        val first = AppLockGate(processState = processState)
        first.restore(savedInstanceState = null, lockAtLaunch = true)
        first.consumeAutoPrompt(UnlockPromptLauncher { true }, "Unlock")
        val bundle = fakeBundle()
        first.save(bundle, isChangingConfigurations = true)

        val recreated = AppLockGate(processState = processState)
        recreated.onStopped()
        recreated.restore(savedInstanceState = bundle, lockAtLaunch = true)
        assertTrue(recreated.locked)
        assertFalse(recreated.promptShowing)
        assertTrue(recreated.autoPromptPending)
    }

    @Test
    fun `onAuthenticationResult opens gate on unavailable errors without leaving promptShowing stuck`() {
        val unavailableCodes = listOf(
            BiometricPrompt.ERROR_NO_BIOMETRICS,
            BiometricPrompt.ERROR_NO_DEVICE_CREDENTIAL,
            BiometricPrompt.ERROR_HW_NOT_PRESENT,
        )

        unavailableCodes.forEach { code ->
            val gate = AppLockGate()
            gate.restore(savedInstanceState = null, lockAtLaunch = true)
            gate.consumeAutoPrompt(UnlockPromptLauncher { true }, "Unlock")
            assertTrue(gate.promptShowing)

            gate.onAuthenticationResult(AuthenticationResult.Error(code, "Unavailable"))
            assertFalse("promptShowing must clear for code $code", gate.promptShowing)
            assertFalse("locked must clear for unavailable code $code", gate.locked)
            assertFalse("unlocked must stay false (no success haptic) for code $code", gate.unlocked)
        }
    }
}
