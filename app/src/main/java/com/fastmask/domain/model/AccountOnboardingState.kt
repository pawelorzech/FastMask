package com.fastmask.domain.model

/**
 * Persisted discovery state for signed-in Fastmail accounts ([Session.ACCOUNT]) and
 * demo-mode hygiene snooze state ([Session.DEMO]).
 * Reset on sign-out, demo entry/reset, and account switches, while staying preserved
 * across same-account restarts, configuration changes, and token rotations.
 */
data class AccountOnboardingState(
    val quickAccessPromptShown: Boolean = false,
    val tipIndex: Int = 0,
    val tipsDismissed: Boolean = false,
    val quickAccessPromptImpressions: Int = 0,
    val hygieneBannerDismissedCount: Int? = null,
    val hygieneBannerDismissedAtMillis: Long? = null,
) {
    companion object {
        const val MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS = 2
        const val HYGIENE_BANNER_COOLDOWN_MS: Long = 14L * 24L * 60L * 60L * 1000L
    }
}
