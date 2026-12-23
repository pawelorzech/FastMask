package com.fastmask.testutil

import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A session store that never touches storage, for building a real view model
 * (e.g. `LoginViewModel`) around a screen without the Hilt graph.
 */
class FakeSessionRepository : SessionRepository {
    override val session: StateFlow<Session> = MutableStateFlow(Session.SIGNED_OUT)
    override suspend fun current(): Session = session.value
    override suspend fun currentSnapshot(): SessionSnapshot = SessionSnapshot(session.value, 0L)
    override suspend fun runIfCurrentAccount(
        expectedGeneration: Long,
        action: suspend () -> Unit,
    ): Boolean {
        if (session.value != Session.ACCOUNT || expectedGeneration != 0L) return false
        action()
        return true
    }
    override suspend fun signIn(token: String): Result<Unit> = Result.success(Unit)
    override suspend fun enterDemo() = Unit
    override suspend fun signOut() = Unit
    override val tutorialCompleted: StateFlow<Boolean> = MutableStateFlow(false)
    override suspend fun completeTutorial() = Unit
}
