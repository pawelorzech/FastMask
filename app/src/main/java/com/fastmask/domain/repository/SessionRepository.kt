package com.fastmask.domain.repository

import com.fastmask.domain.model.AccountOnboardingState
import com.fastmask.domain.model.Session
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SessionSnapshot(
    val session: Session,
    val accountGeneration: Long,
)

/** Prefix of [SessionRepository.accountOwnerFor] values; the rest is the hashed JMAP account id. */
const val ACCOUNT_OWNER_PREFIX = "account:"

interface SessionRepository {
    /** [Session.SIGNED_OUT] until [current] has read storage once. */
    val session: StateFlow<Session>

    /**
     * Monotonic generation incremented on every account transition (sign-in,
     * sign-out, or demo entry) so in-flight background work can detect account
     * switches even when [session] stays [Session.ACCOUNT].
     */
    val accountGeneration: Long get() = 0L

    /**
     * Reactive stream of [accountGeneration] so UI layers can drop account-bound
     * transient state even on direct Account A -> Account B switches where
     * [session] stays [Session.ACCOUNT].
     */
    val accountGenerationFlow: StateFlow<Long>
        get() = MutableStateFlow(accountGeneration)

    /**
     * Stable, hashed identifier for the signed-in Fastmail account, or `null` when
     * signed out, in demo mode, on a pre-upgrade install, or when the persisted
     * account binding does not match the currently stored token.
     */
    val accountOwner: String? get() = null

    /**
     * Returns the stable hashed account identifier only when it is bound to [token],
     * or `null` otherwise so local stores fail closed on token/owner mismatches.
     */
    fun accountOwnerFor(token: String): String? = accountOwner

    suspend fun current(): Session

    suspend fun currentSnapshot(): SessionSnapshot

    /**
     * Runs [action] serialized against account transitions (`signIn`, `enterDemo`, `signOut`)
     * if and only if the active session is still [Session.ACCOUNT] at [expectedGeneration].
     * Returns `false` without running [action] otherwise.
     */
    suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean

    /**
     * Runs [block] under the account-transition lock only if the active session is
     * [Session.ACCOUNT] and its generation still equals [expectedGeneration].
     *
     * Because sign-in, demo entry, and sign-out acquire the same lock to swap credentials,
     * advance [accountGeneration], and clear caches/alerts, [block] is serialized against
     * account transitions. Keep [block] fast and non-network, and do not re-enter
     * [SessionRepository] methods from inside [block].
     */
    suspend fun <T> withCurrentAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? {
        var result: T? = null
        val ran = runIfCurrentAccount(expectedGeneration) {
            result = block()
        }
        return if (ran) result else null
    }

    /**
     * Runs [block] under the account-transition lock only if the active session is
     * not [Session.ACCOUNT] and its generation still equals [expectedGeneration].
     */
    suspend fun <T> runIfNotAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? {
        val snapshot = currentSnapshot()
        return if (snapshot.session != Session.ACCOUNT && snapshot.accountGeneration == expectedGeneration) {
            block()
        } else {
            null
        }
    }

    suspend fun signIn(token: String): Result<Unit>

    /** Starts the demo from its seed list. Throws if the mode could not be stored. */
    suspend fun enterDemo()

    suspend fun signOut()

    val tutorialCompleted: StateFlow<Boolean>

    suspend fun completeTutorial()

    val accountOnboarding: StateFlow<AccountOnboardingState>
        get() = MutableStateFlow(AccountOnboardingState())

    suspend fun markQuickAccessPromptShown(expectedGeneration: Long): Boolean = false

    suspend fun recordQuickAccessPromptForegroundImpression(expectedGeneration: Long): Boolean = false

    suspend fun setWorkflowTipIndex(index: Int, expectedGeneration: Long): Boolean = false

    suspend fun dismissWorkflowTips(expectedGeneration: Long): Boolean = false

    suspend fun dismissHygieneBanner(
        flaggedCount: Int,
        dismissedAtMillis: Long,
        expectedGeneration: Long,
    ): Boolean = false
}
