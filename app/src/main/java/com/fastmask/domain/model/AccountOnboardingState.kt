package com.fastmask.domain.model

/**
 * Persisted discovery state for signed-in Fastmail accounts ([Session.ACCOUNT]).
 * Reset on sign-out, demo entry, and account switches, while staying preserved
 * across same-account restarts, configuration changes, and token rotations.
 */
data class AccountOnboardingState(
    val quickAccessPromptShown: Boolean = false,
    val tipIndex: Int = 0,
    val tipsDismissed: Boolean = false,
    val quickAccessPromptImpressions: Int = 0,
) {
    companion object {
        const val MAX_QUICK_ACCESS_FOREGROUND_IMPRESSIONS = 2
    }
}
