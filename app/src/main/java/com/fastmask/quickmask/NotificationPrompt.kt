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
    // Until the persisted flag has been read, the safe answer is "already
    // asked": a startup race must never spend the one system prompt.
    @Volatile
    private var alreadyAsked = true

    suspend fun load() {
        // A failed read keeps the safe answer ("asked") instead of throwing into startup,
        // where it would be indistinguishable from a failed session read.
        runSuspendCatching { setting.notificationPromptShown() }
            .onSuccess { alreadyAsked = it }
    }

    fun shouldAsk(
        permissionGranted: Boolean,
        signedIn: Boolean,
        locked: Boolean,
        demoMode: Boolean,
    ): Boolean {
        val warranted =
            QuickMaskPolicy.shouldRequestNotificationPermission(
                sdkInt = sdkInt,
                permissionGranted = permissionGranted,
                alreadyAsked = alreadyAsked,
                signedIn = signedIn,
                locked = locked,
                demoMode = demoMode,
            )
        if (!warranted) return false

        alreadyAsked = true
        scope.launch { runSuspendCatching { setting.setNotificationPromptShown(true) } }
        return true
    }
}
