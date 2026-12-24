package com.fastmask.ui.lock

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import java.util.UUID

internal fun interface UnlockPromptLauncher {
    fun show(
        activity: FragmentActivity,
        title: String,
        onSuccess: () -> Unit,
        onUnavailable: () -> Unit,
        onFinished: () -> Unit,
    ): Boolean
}

internal class ProcessLockState(
    val processToken: String = UUID.randomUUID().toString(),
) {
    sealed interface BackgroundMarker {
        data class Backgrounded(val atMillis: Long) : BackgroundMarker
        data object Relocked : BackgroundMarker
    }

    @Volatile
    var backgroundMarker: BackgroundMarker? = null
}

class AppLockGate internal constructor(
    private val launcher: UnlockPromptLauncher,
    private val nowMillis: () -> Long = { SystemClock.elapsedRealtime() },
    private val processState: ProcessLockState = defaultProcessState,
) {
    internal constructor(launcher: UnlockPromptLauncher) : this(
        launcher = launcher,
        nowMillis = { SystemClock.elapsedRealtime() },
        processState = defaultProcessState,
    )

    constructor() : this(UnlockPromptLauncher(::showUnlockPrompt))

    var locked by mutableStateOf(false)
        private set

    /** Also stops a tap from stacking a second prompt, which cancels the first. */
    var promptShowing by mutableStateOf(false)
        private set

    var unlocked by mutableStateOf(false)
        private set

    var autoPromptPending by mutableStateOf(false)
        private set

    private var restored = false

    /** The app was backgrounded before [restore] ran: no saved bundle can be trusted. */
    private var stoppedBeforeRestore = false

    /**
     * Only a bundle from this process is trusted: below API 28 onSaveInstanceState runs
     * before onStop, so a bundle from a process that later died in the background still
     * says "unlocked" from before the ON_STOP re-lock.
     *
     * Within the same process, a stopped Activity destroyed by the OS also carries an
     * unlocked bundle when a positive timeout is active. An authoritative process-scoped
     * monotonic background marker is checked here against [timeoutMillis]; without that
     * marker, only a genuine configuration change (rotation/fold) may trust an unlocked
     * bundle — any uncertain recreation fails closed.
     */
    fun restore(
        savedInstanceState: Bundle?,
        lockAtLaunch: Boolean,
        timeoutMillis: Long = 0L,
    ) {
        restored = true
        val sameProcess = savedInstanceState?.getString(KEY_PROCESS_TOKEN) == processState.processToken
        // A real backgrounding already happened while startup was still running, and the
        // bundle (written while unlocked) predates it: fail closed to the launch decision
        // and preserve the process marker while this Activity remains stopped.
        if (savedInstanceState == null || !sameProcess || stoppedBeforeRestore) {
            if (!stoppedBeforeRestore) {
                processState.backgroundMarker = null
            }
            locked = lockAtLaunch
            autoPromptPending = locked
            return
        }

        val marker = processState.backgroundMarker
        processState.backgroundMarker = null

        val savedLocked = savedInstanceState.getBoolean(KEY_LOCKED, lockAtLaunch)
        val isConfigChange = savedInstanceState.getBoolean(KEY_CONFIG_CHANGE, false)

        val canStayUnlocked = when (marker) {
            is ProcessLockState.BackgroundMarker.Backgrounded -> !isExpired(marker.atMillis, timeoutMillis)
            ProcessLockState.BackgroundMarker.Relocked -> false
            null -> isConfigChange
        }

        locked = if (canStayUnlocked) savedLocked else (savedLocked || lockAtLaunch)
        autoPromptPending = locked
    }

    fun save(outState: Bundle, isChangingConfigurations: Boolean = false) {
        // Startup is async: until restore() has run, `locked` is only its initial false, not a
        // decision. Writing it (with this process's token) would let a rotation during the splash
        // come back trusted and unlocked. Writing nothing makes the next launch fall back to
        // lockAtLaunch.
        if (!restored) return
        // Rotating during the unlock success animation must not re-lock the user.
        outState.putBoolean(KEY_LOCKED, locked && !unlocked)
        outState.putString(KEY_PROCESS_TOKEN, processState.processToken)
        outState.putBoolean(KEY_CONFIG_CHANGE, isChangingConfigurations)
    }

    /**
     * A real backgrounding (not a configuration change), observed from onCreate. Safe to call
     * before [restore]: a Home press while the async startup is still running then makes
     * restore() ignore the saved bundle.
     */
    fun onStopped(timeoutMillis: Long = 0L) {
        if (!restored) {
            stoppedBeforeRestore = true
            processState.backgroundMarker = ProcessLockState.BackgroundMarker.Relocked
            return
        }
        if (!locked || unlocked) {
            if (timeoutMillis <= 0L) {
                relock()
                processState.backgroundMarker = ProcessLockState.BackgroundMarker.Relocked
            } else if (processState.backgroundMarker == null) {
                processState.backgroundMarker = ProcessLockState.BackgroundMarker.Backgrounded(nowMillis())
            }
        } else if (timeoutMillis <= 0L) {
            relock()
        }
    }

    /**
     * Called on ON_START (before RESUMED) so an expired grace period re-locks before the
     * unlocked UI can render. Negative clock deltas fail closed.
     */
    fun onStarted(timeoutMillis: Long) {
        if (!restored) return
        val marker = processState.backgroundMarker ?: return
        processState.backgroundMarker = null
        if (locked && !unlocked) return
        val shouldRelock = when (marker) {
            ProcessLockState.BackgroundMarker.Relocked -> true
            is ProcessLockState.BackgroundMarker.Backgrounded -> isExpired(marker.atMillis, timeoutMillis)
        }
        if (shouldRelock) {
            relock()
        }
    }

    fun relock() {
        processState.backgroundMarker = null
        unlocked = false
        locked = true
        // System credential UI (e.g. device PIN) triggers ON_STOP; do not re-arm while
        // a prompt is active or cancelling it would re-prompt in a loop.
        if (!promptShowing) {
            autoPromptPending = true
        }
    }

    fun requestUnlock(activity: FragmentActivity, title: String) {
        if (!locked || promptShowing || unlocked) return
        launchPrompt(activity, title)
    }

    fun consumeAutoPrompt(activity: FragmentActivity, title: String) {
        if (!autoPromptPending || !locked || unlocked || promptShowing) return
        launchPrompt(activity, title)
    }

    private fun launchPrompt(activity: FragmentActivity, title: String) {
        promptShowing = true
        val launched = launcher.show(
            activity = activity,
            title = title,
            onSuccess = {
                processState.backgroundMarker = null
                unlocked = true
            },
            // The device can no longer authenticate at all (screen lock
            // removed): open rather than brick, as on a device without a lock.
            onUnavailable = {
                processState.backgroundMarker = null
                locked = false
            },
            onFinished = { promptShowing = false },
        )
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

        val defaultProcessState = ProcessLockState()

        fun resetDefaultProcessStateForTest() {
            defaultProcessState.backgroundMarker = null
        }
    }
}
