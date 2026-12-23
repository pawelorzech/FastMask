package com.fastmask.domain.repository

import com.fastmask.domain.model.Session
import kotlinx.coroutines.flow.StateFlow

data class SessionSnapshot(
    val session: Session,
    val accountGeneration: Long,
)

interface SessionRepository {
    /** [Session.SIGNED_OUT] until [current] has read storage once. */
    val session: StateFlow<Session>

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

    suspend fun signIn(token: String): Result<Unit>

    /** Starts the demo from its seed list. Throws if the mode could not be stored. */
    suspend fun enterDemo()

    suspend fun signOut()

    val tutorialCompleted: StateFlow<Boolean>

    suspend fun completeTutorial()
}
