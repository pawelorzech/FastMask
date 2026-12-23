package com.fastmask.domain.repository

import com.fastmask.domain.model.Session
import kotlinx.coroutines.flow.StateFlow

interface SessionRepository {
    /** [Session.SIGNED_OUT] until [current] has read storage once. */
    val session: StateFlow<Session>

    /**
     * Monotonic generation incremented on every account transition (sign-in,
     * sign-out, or demo entry) so in-flight background work can detect account
     * switches even when [session] stays [Session.ACCOUNT].
     */
    val accountGeneration: Long get() = 0L

    suspend fun current(): Session

    /**
     * Runs [block] under the account-transition lock only if the active session is
     * [Session.ACCOUNT] and its generation still equals [expectedGeneration].
     *
     * Because sign-in, demo entry, and sign-out acquire the same lock to swap credentials,
     * advance [accountGeneration], and clear caches/alerts, [block] is serialized against
     * account transitions. Keep [block] fast and non-network, and do not re-enter
     * [SessionRepository] methods from inside [block].
     */
    suspend fun <T> runIfCurrentAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = if (current() == Session.ACCOUNT && accountGeneration == expectedGeneration) {
        block()
    } else {
        null
    }

    /**
     * Runs [block] under the account-transition lock only if the active session is
     * not [Session.ACCOUNT] and its generation still equals [expectedGeneration].
     */
    suspend fun <T> runIfNotAccount(
        expectedGeneration: Long,
        block: suspend () -> T,
    ): T? = if (current() != Session.ACCOUNT && accountGeneration == expectedGeneration) {
        block()
    } else {
        null
    }

    suspend fun signIn(token: String): Result<Unit>

    /** Starts the demo from its seed list. Throws if the mode could not be stored. */
    suspend fun enterDemo()

    suspend fun signOut()

    val tutorialCompleted: StateFlow<Boolean>

    suspend fun completeTutorial()
}
