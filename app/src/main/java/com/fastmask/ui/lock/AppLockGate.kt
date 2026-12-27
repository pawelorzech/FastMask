package com.fastmask.ui.lock

import android.os.Bundle
import android.os.SystemClock
import androidx.biometric.AuthenticationResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

fun interface UnlockPromptLauncher {
    fun launch(title: String): Boolean
}

internal class ProcessLockState(
    val processToken: String = UUID.randomUUID().toString(),
) {
    sealed interface BackgroundMarker {
        data class Backgrounded(val atMillis: Long) : BackgroundMarker
        data object Relocked : BackgroundMarker
    }

    private val markers = ConcurrentHashMap<String, BackgroundMarker>()

    fun recordBackgroundedIfAbsent(instanceId: String, atMillis: Long) {
        markers.putIfAbsent(instanceId, BackgroundMarker.Backgrounded(atMillis))
    }

    fun markRelocked(instanceId: String) {
        markers[instanceId] = BackgroundMarker.Relocked
    }

    fun hasMarker(instanceId: String): Boolean = markers.containsKey(instanceId)

    fun consumeMarker(instanceId: String): BackgroundMarker? = markers.remove(instanceId)

    fun clearMarker(instanceId: String) {
        markers.remove(instanceId)
    }

    fun clearAllForTest() {
        markers.clear()
    }
}

class AppLockGate internal constructor(
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    private val processState: ProcessLockState = defaultProcessState,
) {
    constructor() : this(
        nowMillis = { SystemClock.elapsedRealtime() },
        processState = defaultProcessState,
    )

    var locked by mutableStateOf(false)
        private set

    /** Also stops a tap from stacking a second prompt, which cancels the first. */
    var promptShowing by mutableStateOf(false)
        private set

    var unlocked by mutableStateOf(false)
        private set

    var autoPromptPending by mutableStateOf(false)
        private set

    /**
     * True while ON_START is reading the authoritative timeout from storage before consuming
     * a pending background marker. UI must hide unlocked content while this is true.
     */
    var checkingResume by mutableStateOf(false)
        private set

    private var resumeCheckEpoch: Long = 0L

    private var restored = false

    /** The app was backgrounded before [restore] ran: no saved bundle can be trusted. */
    private var stoppedBeforeRestore = false

    /**
     * Per-Activity-instance identity persisted across recreation so multiple standard-mode
     * MainActivity instances (e.g. fresh SHARE / PROCESS_TEXT) never overwrite or clear
     * each other's background grace marker.
     */
    private var instanceId: String = UUID.randomUUID().toString()

    /**
     * Only a bundle from this process is trusted: below API 28 onSaveInstanceState runs
     * before onStop, so a bundle from a process that later died in the background still
     * says "unlocked" from before the ON_STOP re-lock.
     *
     * Within the same process, a stopped Activity destroyed by the OS also carries an
     * unlocked bundle when a positive timeout is active. An authoritative process-scoped
     * monotonic background marker keyed by [instanceId] is checked here against [timeoutMillis];
     * without that marker, only a genuine configuration change (rotation/fold) may trust an
     * unlocked bundle — any uncertain recreation fails closed.
     */
    fun restore(
        savedInstanceState: Bundle?,
        lockAtLaunch: Boolean,
        timeoutMillis: Long = 0L,
    ) {
        restored = true
        resumeCheckEpoch += 1L
        checkingResume = false
        val sameProcess = savedInstanceState?.getString(KEY_PROCESS_TOKEN) == processState.processToken
        val savedInstanceId = if (sameProcess) {
            savedInstanceState?.getString(KEY_INSTANCE_ID)
        } else {
            null
        }
        // A real backgrounding already happened while startup was still running, and the
        // bundle (written while unlocked) predates it: fail closed to the launch decision
        // and preserve this gate's marker while this Activity remains stopped.
        if (savedInstanceState == null || !sameProcess || stoppedBeforeRestore) {
            if (savedInstanceId != null) {
                processState.clearMarker(savedInstanceId)
            }
            locked = lockAtLaunch
            promptShowing = false
            autoPromptPending = locked
            return
        }

        if (savedInstanceId == null) {
            locked = savedInstanceState.getBoolean(KEY_LOCKED, lockAtLaunch) || lockAtLaunch
            promptShowing = false
            autoPromptPending = locked
            return
        }

        instanceId = savedInstanceId
        val marker = processState.consumeMarker(savedInstanceId)

        val savedLocked = savedInstanceState.getBoolean(KEY_LOCKED, lockAtLaunch)
        val isConfigChange = savedInstanceState.getBoolean(KEY_CONFIG_CHANGE, false)
        val savedPromptShowing = savedInstanceState.getBoolean(KEY_PROMPT_SHOWING, false)

        val canStayUnlocked = when (marker) {
            is ProcessLockState.BackgroundMarker.Backgrounded -> !isExpired(marker.atMillis, timeoutMillis)
            ProcessLockState.BackgroundMarker.Relocked -> false
            null -> isConfigChange
        }

        locked = if (canStayUnlocked) savedLocked else (savedLocked || lockAtLaunch)
        // A prompt launched via rememberAuthenticationLauncher survives configuration changes
        // and reconnects to this gate's callback; keep promptShowing true without re-arming
        // autoPromptPending so we neither duplicate nor cancel the in-flight prompt.
        promptShowing = locked && isConfigChange && marker == null && savedPromptShowing
        autoPromptPending = locked && !promptShowing
    }

    fun save(outState: Bundle, isChangingConfigurations: Boolean = false) {
        // Startup is async: until restore() has run, `locked` is only its initial false, not a
        // decision. Writing it (with this process's token) would let a rotation during the splash
        // come back trusted and unlocked. Writing nothing makes the next launch fall back to
        // lockAtLaunch.
        if (!restored) return
        // Rotating during the unlock success animation must not re-lock the user.
        val effectiveLocked = locked && !unlocked
        outState.putBoolean(KEY_LOCKED, effectiveLocked)
        outState.putString(KEY_PROCESS_TOKEN, processState.processToken)
        outState.putBoolean(KEY_CONFIG_CHANGE, isChangingConfigurations)
        outState.putBoolean(KEY_PROMPT_SHOWING, isChangingConfigurations && effectiveLocked && promptShowing)
        outState.putString(KEY_INSTANCE_ID, instanceId)
    }

    /**
     * A real backgrounding (not a configuration change), observed from onCreate. Safe to call
     * before [restore]: a Home press while the async startup is still running then makes
     * restore() ignore the saved bundle.
     */
    fun onStopped(timeoutMillis: Long = 0L) {
        if (!restored) {
            stoppedBeforeRestore = true
            processState.markRelocked(instanceId)
            return
        }
        if (checkingResume) {
            // A new stop superseded an in-flight resume check before the authoritative
            // timeout could be verified: fail closed.
            resumeCheckEpoch += 1L
            checkingResume = false
            relock()
            processState.markRelocked(instanceId)
            return
        }
        if (!locked || unlocked) {
            if (timeoutMillis <= 0L) {
                relock()
                processState.markRelocked(instanceId)
            } else {
                processState.recordBackgroundedIfAbsent(instanceId, nowMillis())
            }
        } else if (timeoutMillis <= 0L) {
            relock()
        }
    }

    /**
     * Starts an authoritative resume check on ON_START before consuming the background
     * marker or allowing unlocked content to render. Returns a non-null token when an
     * async timeout read is required; returns null when no check is needed.
     */
    fun beginResumeCheck(): Long? {
        if (!restored) return null
        if (locked && !unlocked) return null
        if (checkingResume) return null
        if (!processState.hasMarker(instanceId)) return null
        checkingResume = true
        resumeCheckEpoch += 1L
        return resumeCheckEpoch
    }

    /**
     * Completes a pending resume check started by [beginResumeCheck] using the
     * authoritative [timeoutMillis]. If a newer stop or relock has superseded [token],
     * this call is ignored without consuming any newer marker.
     */
    fun completeResumeCheck(token: Long, timeoutMillis: Long) {
        if (!checkingResume || token != resumeCheckEpoch) return
        checkingResume = false
        val marker = processState.consumeMarker(instanceId)
        if (locked && !unlocked) return
        val shouldRelock = when (marker) {
            null -> true
            ProcessLockState.BackgroundMarker.Relocked -> true
            is ProcessLockState.BackgroundMarker.Backgrounded -> isExpired(marker.atMillis, timeoutMillis)
        }
        if (shouldRelock) {
            relock()
        }
    }

    /**
     * Fails closed when the authoritative timeout read fails for [token].
     * Ignored if [token] has already been superseded.
     */
    fun failResumeCheck(token: Long) {
        if (!checkingResume || token != resumeCheckEpoch) return
        checkingResume = false
        relock()
        processState.markRelocked(instanceId)
    }

    /**
     * Called on ON_START (before RESUMED) so an expired grace period re-locks before the
     * unlocked UI can render. Negative clock deltas fail closed.
     */
    fun onStarted(timeoutMillis: Long) {
        val token = beginResumeCheck() ?: return
        completeResumeCheck(token, timeoutMillis)
    }

    /**
     * Clears this instance's marker when the Activity is permanently finishing so abandoned
     * instances do not accumulate entries in [ProcessLockState].
     */
    fun onDestroyed() {
        resumeCheckEpoch += 1L
        checkingResume = false
        processState.clearMarker(instanceId)
    }

    fun relock() {
        resumeCheckEpoch += 1L
        checkingResume = false
        processState.clearMarker(instanceId)
        unlocked = false
        locked = true
        // System credential UI (e.g. device PIN) triggers ON_STOP; do not re-arm while
        // a prompt is active or cancelling it would re-prompt in a loop.
        if (!promptShowing) {
            autoPromptPending = true
        }
    }

    fun requestUnlock(launcher: UnlockPromptLauncher, title: String) {
        if (!locked || promptShowing || unlocked) return
        launchPrompt(launcher, title)
    }

    fun consumeAutoPrompt(launcher: UnlockPromptLauncher, title: String) {
        if (!autoPromptPending || !locked || unlocked || promptShowing) return
        launchPrompt(launcher, title)
    }

    fun onAuthenticationResult(result: AuthenticationResult) {
        handleUnlockAuthResult(
            result = result,
            onSuccess = ::onAuthenticationSuccess,
            onUnavailable = ::onAuthenticationUnavailable,
            onFinished = ::onAuthenticationFinished,
        )
    }

    internal fun onAuthenticationSuccess() {
        processState.clearMarker(instanceId)
        unlocked = true
    }

    // The device can no longer authenticate at all (screen lock
    // removed): open rather than brick, as on a device without a lock.
    internal fun onAuthenticationUnavailable() {
        processState.clearMarker(instanceId)
        locked = false
    }

    internal fun onAuthenticationFinished() {
        promptShowing = false
    }

    private fun launchPrompt(launcher: UnlockPromptLauncher, title: String) {
        promptShowing = true
        val launched = launcher.launch(title)
        if (launched) {
            autoPromptPending = false
        }
    }

    fun onUnlockAnimationFinished() {
        if (unlocked) {
            unlocked = false
            locked = false
        }
    }

    private fun isExpired(stoppedAtMillis: Long, timeoutMillis: Long): Boolean {
        if (timeoutMillis <= 0L) return true
        val elapsed = nowMillis() - stoppedAtMillis
        return elapsed < 0L || elapsed >= timeoutMillis
    }

    internal companion object {
        const val KEY_LOCKED = "fastmask_locked"
        const val KEY_PROCESS_TOKEN = "fastmask_process_token"
        const val KEY_CONFIG_CHANGE = "fastmask_config_change"
        const val KEY_PROMPT_SHOWING = "fastmask_prompt_showing"
        const val KEY_INSTANCE_ID = "fastmask_lock_instance_id"

        val defaultProcessState = ProcessLockState()

        fun resetDefaultProcessStateForTest() {
            defaultProcessState.clearAllForTest()
        }
    }
}
