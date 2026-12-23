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

    suspend fun signIn(token: String): Result<Unit>

    /** Starts the demo from its seed list. Throws if the mode could not be stored. */
    suspend fun enterDemo()

    suspend fun signOut()

    val tutorialCompleted: StateFlow<Boolean>

    suspend fun completeTutorial()
}
