package com.fastmask.ui.components

import com.fastmask.domain.model.Session
import com.fastmask.testutil.FakeSessionRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class DemoBannerViewModelTest {

    @Test
    fun `exitDemoMode invokes callback without signing out and keeps demo session active`() {
        val sessions = FakeSessionRepository(initial = Session.DEMO)
        val vm = DemoBannerViewModel(sessions)
        var done = 0

        vm.exitDemoMode { done++ }

        assertEquals(0, sessions.signOutCalls)
        assertEquals(Session.DEMO, sessions.session.value)
        assertEquals(1, done)
    }

    @Test
    fun `exitDemoMode does nothing when session is not demo`() {
        val sessions = FakeSessionRepository(initial = Session.ACCOUNT)
        val vm = DemoBannerViewModel(sessions)
        var done = 0

        vm.exitDemoMode { done++ }

        assertEquals(0, sessions.signOutCalls)
        assertEquals(Session.ACCOUNT, sessions.session.value)
        assertEquals(0, done)
    }
}
