package com.fastmask.quickmask

import com.fastmask.core.runSuspendCatching
import com.fastmask.domain.repository.NotificationPromptSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class NotificationPrompt(
    private val sdkInt: Int,
    private val setting: NotificationPromptSetting,
    private val scope: CoroutineScope,
) {

    // Until the persisted flags have been read, the safe answer is "already
    // asked / dismissed": a startup race must never surface an unwanted prompt.
    @Volatile
    private var alreadyAsked = true

    @Volatile
    private var rationaleDismissed = true

    suspend fun load() {
        // A failed read keeps the safe answer ("asked") instead of throwing into startup,
        // where it would be indistinguishable from a failed session read.
        runSuspendCatching {
            val shown = setting.notificationPromptShown()
            val dismissed = setting.notificationRationaleDismissed()
            shown to dismissed
        }.onSuccess { (shown, dismissed) ->
            alreadyAsked = shown
            rationaleDismissed = dismissed
        }
    }

    fun shouldAsk(
        permissionGranted: Boolean,
        signedIn: Boolean,
        locked: Boolean,
        demoMode: Boolean,
        quickMaskUsed: Boolean,
    ): Boolean = QuickMaskPolicy.shouldRequestNotificationPermission(
        sdkInt = sdkInt,
        permissionGranted = permissionGranted,
        alreadyAsked = alreadyAsked,
        signedIn = signedIn,
        locked = locked,
        demoMode = demoMode,
        quickMaskUsed = quickMaskUsed,
        rationaleDismissed = rationaleDismissed,
    )

    /**
     * Marks the OS permission prompt as spent after the user accepts the in-app
     * rationale and the system dialog is launched.
     */
    fun onPromptLaunched() {
        alreadyAsked = true
        scope.launch { runSuspendCatching { setting.setNotificationPromptShown(true) } }
    }

    /**
     * Suppresses automatic re-prompting after the user chooses "Not now" on the
     * in-app rationale dialog, while leaving `notification_prompt_shown` false so
     * the OS permission prompt remains unspent for Settings recovery.
     */
    fun onRationaleDismissed() {
        rationaleDismissed = true
        scope.launch { runSuspendCatching { setting.setNotificationRationaleDismissed(true) } }
    }
}
