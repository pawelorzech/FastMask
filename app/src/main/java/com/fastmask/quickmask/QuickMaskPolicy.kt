package com.fastmask.quickmask

import android.os.Build

/**
 * Both rules here are about *not* silently losing the created address: the tile
 * copies a masked address and then tells the user about it. If the telling path
 * is unavailable (no POST_NOTIFICATIONS on 33+, or notifications switched off
 * for the app), the caller must fall back to a Toast.
 */
internal object QuickMaskPolicy {

    /** POST_NOTIFICATIONS became runtime-granted on Android 13. */
    const val NOTIFICATION_PERMISSION_SDK: Int = Build.VERSION_CODES.TIRAMISU

    /**
     * @param notificationsEnabled app-level notification switch (user can kill it on any version).
     * @param postPermissionGranted result of `checkSelfPermission(POST_NOTIFICATIONS)`;
     *   meaningless below [NOTIFICATION_PERMISSION_SDK], where the permission does
     *   not exist and the check answers DENIED for every app.
     */
    fun canPostNotification(
        sdkInt: Int,
        notificationsEnabled: Boolean,
        postPermissionGranted: Boolean,
    ): Boolean = com.fastmask.core.platform.canPostNotification(
        sdkInt = sdkInt,
        notificationsEnabled = notificationsEnabled,
        postPermissionGranted = postPermissionGranted,
    )

    /**
     * On Android 13+ the permission is DENIED on a fresh install, and without it
     * the quick-create confirmation — the only place the "Undo" action exists —
     * never appears. Deferred until the user has actually tried Quick Mask, and
     * only shown where it means something: a signed-in user looking at their
     * masks, not a cold welcome screen.
     *
     * @param locked a dialog stacked on the biometric gate asks about a
     *   feature the user cannot see.
     * @param demoMode the confirmation notification this permission exists for
     *   can never be posted in demo, and a denial there is remembered by the
     *   platform and makes the later real request harder to surface.
     * @param quickMaskUsed true once Quick Mask has created a mask without
     *   notification permission on Android 13+.
     * @param rationaleDismissed true if the user chose "Not now" on the in-app
     *   rationale dialog, suppressing automatic re-prompts while keeping the OS
     *   permission prompt unspent for Settings recovery.
     */
    fun shouldRequestNotificationPermission(
        sdkInt: Int,
        permissionGranted: Boolean,
        alreadyAsked: Boolean,
        signedIn: Boolean,
        locked: Boolean,
        demoMode: Boolean,
        quickMaskUsed: Boolean,
        rationaleDismissed: Boolean = false,
    ): Boolean {
        if (sdkInt < NOTIFICATION_PERMISSION_SDK) return false
        if (permissionGranted || alreadyAsked || rationaleDismissed) return false
        if (!quickMaskUsed) return false
        if (locked) return false
        if (demoMode) return false
        return signedIn
    }

    enum class SettingsNotificationAction {
        REQUEST_PERMISSION,
        OPEN_SETTINGS,
    }

    /**
     * Resolves what a user-initiated notification enablement action in Settings
     * should do after any in-app rationale is confirmed.
     *
     * Intentionally ignores automatic rationale dismissal so user-initiated
     * Settings requests are never permanently blocked by an earlier cold or
     * unshown prompt.
     */
    fun resolveSettingsNotificationAction(
        sdkInt: Int,
        canPost: Boolean,
        postPermissionGranted: Boolean,
        alreadyAsked: Boolean,
        shouldShowRationale: Boolean,
    ): SettingsNotificationAction {
        if (sdkInt < NOTIFICATION_PERMISSION_SDK) return SettingsNotificationAction.OPEN_SETTINGS
        if (canPost || postPermissionGranted) return SettingsNotificationAction.OPEN_SETTINGS
        return if (!alreadyAsked || shouldShowRationale) {
            SettingsNotificationAction.REQUEST_PERMISSION
        } else {
            SettingsNotificationAction.OPEN_SETTINGS
        }
    }

    /**
     * Whether Settings should offer the brief Undo notification rationale right
     * after the user pins the Quick Settings tile or home screen shortcut.
     */
    fun shouldOfferPostPinNotificationRationale(
        sdkInt: Int,
        canPost: Boolean,
        postPermissionGranted: Boolean,
        demoMode: Boolean,
    ): Boolean = !demoMode &&
        sdkInt >= NOTIFICATION_PERMISSION_SDK &&
        !canPost &&
        !postPermissionGranted
}
