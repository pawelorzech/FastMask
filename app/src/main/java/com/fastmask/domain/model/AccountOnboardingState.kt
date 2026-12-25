package com.fastmask.domain.model

/**
 * Persisted discovery state for signed-in Fastmail accounts ([Session.ACCOUNT]).
 * Reset only on explicit sign-out so dismissed tips and one-time prompts stay
 * hidden across restarts and configuration changes.
 */
data class AccountOnboardingState(
    val quickAccessPromptShown: Boolean = false,
    val tipIndex: Int = 0,
    val tipsDismissed: Boolean = false,
)
