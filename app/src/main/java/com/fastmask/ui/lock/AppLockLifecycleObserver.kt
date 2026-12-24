package com.fastmask.ui.lock

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.model.AppLockTimeout
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates [AppLockGate] with Activity lifecycle transitions.
 *
 * On `ON_START`, whenever a background marker is pending, this observer puts [AppLockGate] into
 * its fail-closed `checkingResume` state (blocking unlocked content) and reads the authoritative
 * current [AppLockTimeout] from storage before consuming the marker. This prevents a stopped
 * Activity from evaluating a stale Compose-collected timeout after another Activity shortened it.
 */
internal class AppLockLifecycleObserver(
    private val lockGate: AppLockGate,
    private val scope: CoroutineScope,
    private val readAuthoritativeTimeout: suspend () -> AppLockTimeout,
    private val isAppLockEnabledNow: () -> Boolean?,
    private val currentTimeoutNow: () -> AppLockTimeout,
    private val isChangingConfigurations: () -> Boolean,
    private val isFinishing: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LifecycleEventObserver {

    private var resumeCheckJob: Job? = null

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        if (event == Lifecycle.Event.ON_DESTROY) {
            resumeCheckJob?.cancel()
            resumeCheckJob = null
            if (isFinishing()) lockGate.onDestroyed()
            return
        }
        // Unknown (null, before the first composition) counts as enabled: fail closed.
        if (isAppLockEnabledNow() == false) return
        when (event) {
            Lifecycle.Event.ON_STOP -> if (!isChangingConfigurations()) {
                resumeCheckJob?.cancel()
                resumeCheckJob = null
                lockGate.onStopped(currentTimeoutNow().durationMillis)
            }
            Lifecycle.Event.ON_START -> {
                val token = lockGate.beginResumeCheck() ?: return
                resumeCheckJob?.cancel()
                resumeCheckJob = scope.launch {
                    val timeoutResult = runSuspendCatching {
                        withContext(ioDispatcher) { readAuthoritativeTimeout() }
                    }
                    timeoutResult.fold(
                        onSuccess = { timeout ->
                            lockGate.completeResumeCheck(token, timeout.durationMillis)
                        },
                        onFailure = {
                            lockGate.failResumeCheck(token)
                        },
                    )
                }
            }
            else -> Unit
        }
    }
}
