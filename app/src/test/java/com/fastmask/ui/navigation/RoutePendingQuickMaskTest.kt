package com.fastmask.ui.navigation

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.fastmask.domain.model.Session
import com.fastmask.quickmask.PendingQuickMask
import com.fastmask.quickmask.QuickMaskNonceStore
import com.fastmask.quickmask.createOpenCreateLaunchIntent
import com.fastmask.quickmask.createOpenDetailLaunchIntent
import com.fastmask.quickmask.createOpenSettingsLaunchIntent
import com.fastmask.quickmask.createOpenSignInLaunchIntent
import com.fastmask.quickmask.createPendingQuickMaskLaunchIntent
import com.fastmask.quickmask.createReauthenticateLaunchIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoutePendingQuickMaskTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `waits while locked and executes once unlocked`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createPendingQuickMaskLaunchIntent(context, nonce), null)

        var locked by mutableStateOf(true)
        val resumedNonces = mutableListOf<String>()

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = locked,
                onResume = {
                    resumedNonces += it
                    store.consume(it)
                },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertTrue("Must not resume while locked", resumedNonces.isEmpty())
        assertNotNull("Pending request must remain held while locked", pending.requestFlow.value)

        locked = false
        composeRule.waitForIdle()

        assertEquals(listOf(nonce), resumedNonces)
        assertNull("Pending request must clear after execution", pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }

    @Test
    fun `consecutive onNewIntent handoffs both route via requestFlow`() {
        val store = QuickMaskNonceStore()
        val firstNonce = store.issue()
        val secondNonce = store.issue()
        val pending = PendingQuickMask(store)
        val resumedNonces = mutableListOf<String>()

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = false,
                onResume = {
                    resumedNonces += it
                    store.consume(it)
                },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertTrue(resumedNonces.isEmpty())

        assertTrue(pending.onNewIntent(createPendingQuickMaskLaunchIntent(context, firstNonce)))
        composeRule.waitForIdle()
        assertEquals(listOf(firstNonce), resumedNonces)
        assertNull(pending.requestFlow.value)

        assertTrue(pending.onNewIntent(createPendingQuickMaskLaunchIntent(context, secondNonce)))
        composeRule.waitForIdle()
        assertEquals(listOf(firstNonce, secondNonce), resumedNonces)
        assertNull(pending.requestFlow.value)
    }

    @Test
    fun `open-detail handoff consumes nonce once and navigates to detail`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenDetailLaunchIntent(context, "mask-42", nonce), null)

        val openedMasks = mutableListOf<String>()

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = false,
                onResume = { error("Unexpected onResume($it)") },
                onOpenDetail = { openedMasks += it },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertEquals(listOf("mask-42"), openedMasks)
        assertNull(pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }

    @Test
    fun `drops pending handoff in demo or signed-out session and revokes nonce`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createPendingQuickMaskLaunchIntent(context, nonce), null)

        var resumed = false
        var opened = false
        var openedSettings = false
        var openedSignIn = false

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.DEMO,
                locked = false,
                onResume = {
                    resumed = true
                    true
                },
                onOpenDetail = { opened = true },
                onOpenSettings = { openedSettings = true },
                onOpenSignIn = { openedSignIn = true },
            )
        }

        composeRule.waitForIdle()
        assertFalse(resumed)
        assertFalse(opened)
        assertFalse(openedSettings)
        assertFalse(openedSignIn)
        assertNull(pending.requestFlow.value)
        assertFalse("Dropped nonce must be revoked", store.contains(nonce))
    }

    @Test
    fun `open-settings handoff waits while locked and navigates once unlocked`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenSettingsLaunchIntent(context, nonce), null)

        var locked by mutableStateOf(true)
        var settingsOpens = 0

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = locked,
                onResume = { error("Unexpected onResume($it)") },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { settingsOpens++ },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertEquals(0, settingsOpens)
        assertNotNull("Pending settings request must remain held while locked", pending.requestFlow.value)

        locked = false
        composeRule.waitForIdle()

        assertEquals(1, settingsOpens)
        assertNull(pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }

    @Test
    fun `drops open-settings handoff in signed-out session without opening settings`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenSettingsLaunchIntent(context, nonce), null)

        var openedSettings = false

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.SIGNED_OUT,
                locked = false,
                onResume = { error("Unexpected onResume($it)") },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { openedSettings = true },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertFalse(openedSettings)
        assertNull(pending.requestFlow.value)
        assertFalse("Dropped nonce must be revoked", store.contains(nonce))
    }

    @Test
    fun `open-create handoff waits while locked and navigates once unlocked`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenCreateLaunchIntent(context, nonce), null)

        var locked by mutableStateOf(true)
        var createOpens = 0

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = locked,
                onResume = { error("Unexpected onResume($it)") },
                onOpenCreate = { createOpens++ },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertEquals(0, createOpens)
        assertNotNull("Pending create request must remain held while locked", pending.requestFlow.value)

        locked = false
        composeRule.waitForIdle()

        assertEquals(1, createOpens)
        assertNull(pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }

    @Test
    fun `drops open-create handoff in signed-out session without opening create`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenCreateLaunchIntent(context, nonce), null)

        var openedCreate = false
        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.SIGNED_OUT,
                locked = false,
                onResume = { error("Unexpected onResume($it)") },
                onOpenCreate = { openedCreate = true },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertFalse("Must not open create in SIGNED_OUT", openedCreate)
        assertNull(pending.requestFlow.value)
        assertFalse("Dropped nonce must be revoked in SIGNED_OUT", store.contains(nonce))
    }

    @Test
    fun `drops open-create handoff in demo session without opening create`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenCreateLaunchIntent(context, nonce), null)

        var openedCreate = false
        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.DEMO,
                locked = false,
                onResume = { error("Unexpected onResume($it)") },
                onOpenCreate = { openedCreate = true },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { error("Unexpected onOpenSignIn()") },
            )
        }

        composeRule.waitForIdle()
        assertFalse("Must not open create in DEMO", openedCreate)
        assertNull(pending.requestFlow.value)
        assertFalse("Dropped nonce must be revoked in DEMO", store.contains(nonce))
    }

    @Test
    fun `open-sign-in handoff waits while locked and navigates once unlocked`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createOpenSignInLaunchIntent(context, nonce), null)

        var locked by mutableStateOf(true)
        var signInOpens = 0

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = locked,
                onResume = { error("Unexpected onResume($it)") },
                onOpenCreate = { error("Unexpected onOpenCreate()") },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { signInOpens++ },
            )
        }

        composeRule.waitForIdle()
        assertEquals(0, signInOpens)
        assertNotNull("Pending sign-in request must remain held while locked", pending.requestFlow.value)

        locked = false
        composeRule.waitForIdle()

        assertEquals(1, signInOpens)
        assertNull(pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }

    @Test
    fun `open-sign-in handoff routes in demo and signed-out sessions and consumes nonce`() {
        val store = QuickMaskNonceStore()
        val demoNonce = store.issue()
        val signedOutNonce = store.issue()
        val pending = PendingQuickMask(store)
        var session by mutableStateOf(Session.DEMO)
        var signInOpens = 0

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = session,
                locked = false,
                onResume = { error("Unexpected onResume($it)") },
                onOpenCreate = { error("Unexpected onOpenCreate()") },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onOpenSignIn = { signInOpens++ },
            )
        }

        assertTrue(pending.onNewIntent(createOpenSignInLaunchIntent(context, demoNonce)))
        composeRule.waitForIdle()
        assertEquals(1, signInOpens)
        assertNull(pending.requestFlow.value)
        assertFalse("Demo sign-in nonce must be consumed", store.contains(demoNonce))

        session = Session.SIGNED_OUT
        assertTrue(pending.onNewIntent(createOpenSignInLaunchIntent(context, signedOutNonce)))
        composeRule.waitForIdle()
        assertEquals(2, signInOpens)
        assertNull(pending.requestFlow.value)
        assertFalse("Signed-out sign-in nonce must be consumed", store.contains(signedOutNonce))
    }

    @Test
    fun `reauthenticate handoff waits while locked, consumes nonce once, and invokes onReauthenticate`() {
        val store = QuickMaskNonceStore()
        val nonce = store.issue()
        val pending = PendingQuickMask(store)
        pending.onCreate(createReauthenticateLaunchIntent(context, nonce), null)

        var locked by mutableStateOf(true)
        var reauthCalls = 0

        composeRule.setContent {
            RoutePendingQuickMask(
                pending = pending,
                session = Session.ACCOUNT,
                locked = locked,
                onResume = { error("Unexpected onResume($it)") },
                onOpenDetail = { error("Unexpected onOpenDetail($it)") },
                onOpenSettings = { error("Unexpected onOpenSettings()") },
                onReauthenticate = { reauthCalls++ },
            )
        }

        composeRule.waitForIdle()
        assertEquals(0, reauthCalls)
        assertNotNull(pending.requestFlow.value)

        locked = false
        composeRule.waitForIdle()
        assertEquals(1, reauthCalls)
        assertNull(pending.requestFlow.value)
        assertFalse("Nonce must be consumed", store.contains(nonce))
    }
}
