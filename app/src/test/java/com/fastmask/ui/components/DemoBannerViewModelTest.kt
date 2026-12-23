@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.fastmask.ui.components

import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DemoBannerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class SlowSignOutRepository : SessionRepository {
        val gate = CompletableDeferred<Unit>()
        var signOuts = 0
        private val state = MutableStateFlow(Session.DEMO)
        override val session: StateFlow<Session> = state
        override val tutorialCompleted: StateFlow<Boolean> = MutableStateFlow(false)
        override suspend fun current(): Session = state.value
        override suspend fun currentSnapshot(): SessionSnapshot = SessionSnapshot(state.value, 0L)
        override suspend fun runIfCurrentAccount(
            expectedGeneration: Long,
            action: suspend () -> Unit,
        ): Boolean = false
        override suspend fun signIn(token: String): Result<Unit> = Result.success(Unit)
        override suspend fun enterDemo() = Unit
        override suspend fun signOut() {
            signOuts++
            gate.await()
        }
        override suspend fun completeTutorial() = Unit
    }

    @Test
    fun `the banner is observably busy while the sign-out runs and a second tap is ignored`() = runTest {
        val sessions = SlowSignOutRepository()
        val vm = DemoBannerViewModel(sessions)
        var done = 0

        assertFalse(vm.exitInFlight.value)
        vm.exitDemoMode { done++ }
        assertTrue("the button must be able to disable itself", vm.exitInFlight.value)
        vm.exitDemoMode { done++ }
        advanceUntilIdle()
        sessions.gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, sessions.signOuts)
        assertEquals(1, done)
        assertFalse(vm.exitInFlight.value)
    }
}
