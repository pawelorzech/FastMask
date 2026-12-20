package com.fastmask.quickmask

import com.fastmask.domain.repository.NotificationPromptSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Who gets asked for POST_NOTIFICATIONS, and when.
 *
 * The prompt is deferred until after the user actually uses Quick Mask without
 * notification permission on Android 13+, and is presented via an in-app
 * rationale dialog first. Accepting the rationale launches the OS dialog and
 * marks `notification_prompt_shown = true`; choosing "Not now" suppresses
 * automatic re-prompting while keeping the OS prompt unspent for Settings.
 */
class NotificationPermissionPromptTest {

    private val preTiramisu = 32
    private val tiramisu = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK
    private val current = 36

    private fun shouldAsk(
        sdkInt: Int = current,
        permissionGranted: Boolean = false,
        alreadyAsked: Boolean = false,
        signedIn: Boolean = true,
        locked: Boolean = false,
        demoMode: Boolean = false,
        quickMaskUsed: Boolean = true,
        rationaleDismissed: Boolean = false,
    ) = QuickMaskPolicy.shouldRequestNotificationPermission(
        sdkInt = sdkInt,
        permissionGranted = permissionGranted,
        alreadyAsked = alreadyAsked,
        signedIn = signedIn,
        locked = locked,
        demoMode = demoMode,
        quickMaskUsed = quickMaskUsed,
        rationaleDismissed = rationaleDismissed,
    )

    // --- the predicate --------------------------------------------------------

    @Test
    fun `signing in without using Quick Mask does not trigger the prompt`() {
        assertFalse(shouldAsk(quickMaskUsed = false))
        assertFalse(shouldAsk(sdkInt = tiramisu, quickMaskUsed = false))
    }

    @Test
    fun `a signed-in user who used Quick Mask and has not been asked is asked`() {
        assertTrue(shouldAsk(quickMaskUsed = true))
        assertTrue(shouldAsk(sdkInt = tiramisu, quickMaskUsed = true))
    }

    @Test
    fun `a signed-out user is not asked`() {
        assertFalse(shouldAsk(signedIn = false))
    }

    @Test
    fun `below Android 13 there is nothing to ask for`() {
        assertFalse(shouldAsk(sdkInt = preTiramisu))
        assertFalse(shouldAsk(sdkInt = preTiramisu, signedIn = true, alreadyAsked = false, quickMaskUsed = true))
    }

    @Test
    fun `nobody is asked twice`() {
        assertFalse(shouldAsk(alreadyAsked = true))
    }

    @Test
    fun `dismissing the rationale suppresses automatic re-prompting`() {
        assertFalse(shouldAsk(alreadyAsked = false, rationaleDismissed = true))
    }

    @Test
    fun `nobody is asked for what they already granted`() {
        assertFalse(shouldAsk(permissionGranted = true))
    }

    @Test
    fun `the app lock defers the prompt`() {
        assertFalse(shouldAsk(locked = true))
        assertTrue(shouldAsk(locked = false))
    }

    @Test
    fun `demo mode is not asked`() {
        assertFalse(shouldAsk(demoMode = true))
        assertFalse(shouldAsk(demoMode = true, signedIn = true, alreadyAsked = false, quickMaskUsed = true))
    }

    @Test
    fun `leaving demo for a real session after Quick Mask still gets the ask`() {
        assertTrue(shouldAsk(demoMode = false, alreadyAsked = false, quickMaskUsed = true))
    }

    // --- the gate: rationale vs OS prompt launch vs dismissal ----------------

    private class FakeNotificationPromptSetting(
        var shown: Boolean = false,
        var dismissed: Boolean = false,
        used: Boolean = false,
    ) : NotificationPromptSetting {
        private val usedFlow = MutableStateFlow(used)
        override val quickMaskUsed: Flow<Boolean> = usedFlow

        val shownWrites = mutableListOf<Boolean>()
        val dismissedWrites = mutableListOf<Boolean>()

        override suspend fun notificationPromptShown(): Boolean = shown

        override suspend fun setNotificationPromptShown(shown: Boolean) {
            shownWrites += shown
            this.shown = shown
        }

        override suspend fun notificationRationaleDismissed(): Boolean = dismissed

        override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) {
            dismissedWrites += dismissed
            this.dismissed = dismissed
        }

        override suspend fun quickMaskUsed(): Boolean = usedFlow.value

        override suspend fun setQuickMaskUsed(used: Boolean) {
            usedFlow.value = used
        }
    }

    @Test
    fun `nothing is asked until the persisted flags have been loaded`() {
        val setting = FakeNotificationPromptSetting(shown = false, dismissed = false)
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))

        assertFalse(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )
        assertTrue(setting.shownWrites.isEmpty())
        assertTrue(setting.dismissedWrites.isEmpty())
    }

    @Test
    fun `signing in on a fresh install leaves notification_prompt_shown false`() {
        val setting = FakeNotificationPromptSetting(shown = false, dismissed = false)
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { prompt.load() }

        assertFalse(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = false,
            ),
        )
        assertFalse(setting.shown)
        assertTrue(setting.shownWrites.isEmpty())
    }

    @Test
    fun `evaluating shouldAsk does not persist notification_prompt_shown until onPromptLaunched`() {
        val setting = FakeNotificationPromptSetting(shown = false, dismissed = false)
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { prompt.load() }

        assertTrue(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )
        assertFalse("showing rationale alone must not spend the OS prompt", setting.shown)
        assertTrue(setting.shownWrites.isEmpty())

        prompt.onPromptLaunched()

        assertEquals(listOf(true), setting.shownWrites)
        assertTrue(setting.shown)
        assertFalse(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )
    }

    @Test
    fun `dismissing the rationale keeps notification_prompt_shown false and suppresses re-prompts`() {
        val setting = FakeNotificationPromptSetting(shown = false, dismissed = false)
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { prompt.load() }

        assertTrue(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )

        prompt.onRationaleDismissed()

        assertFalse("dismissing rationale must keep the OS prompt unspent", setting.shown)
        assertTrue(setting.shownWrites.isEmpty())
        assertEquals(listOf(true), setting.dismissedWrites)
        assertTrue(setting.dismissed)
        assertFalse(
            prompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )

        // Restarting the app after dismissing the rationale still does not re-prompt automatically.
        val nextProcessPrompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { nextProcessPrompt.load() }
        assertFalse(
            nextProcessPrompt.shouldAsk(
                permissionGranted = false,
                signedIn = true,
                locked = false,
                demoMode = false,
                quickMaskUsed = true,
            ),
        )
    }

    @Test
    fun `a deferred prompt while locked or in demo does not consume either flag`() {
        val setting = FakeNotificationPromptSetting(shown = false, dismissed = false)
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { prompt.load() }

        assertFalse(prompt.shouldAsk(false, signedIn = true, locked = true, demoMode = false, quickMaskUsed = true))
        assertFalse(prompt.shouldAsk(false, signedIn = true, locked = false, demoMode = true, quickMaskUsed = true))
        assertTrue(setting.shownWrites.isEmpty())
        assertTrue(setting.dismissedWrites.isEmpty())

        assertTrue(prompt.shouldAsk(false, signedIn = true, locked = false, demoMode = false, quickMaskUsed = true))
    }

    @Test
    fun `a failing write does not crash and still latches in memory`() {
        val setting = object : NotificationPromptSetting {
            override val quickMaskUsed: Flow<Boolean> = MutableStateFlow(true)
            override suspend fun notificationPromptShown() = false
            override suspend fun setNotificationPromptShown(shown: Boolean) = throw java.io.IOException("disk full")
            override suspend fun notificationRationaleDismissed() = false
            override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) =
                throw java.io.IOException("disk full")
            override suspend fun quickMaskUsed() = true
            override suspend fun setQuickMaskUsed(used: Boolean) = Unit
        }
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))
        runBlocking { prompt.load() }

        assertTrue(prompt.shouldAsk(false, signedIn = true, locked = false, demoMode = false, quickMaskUsed = true))
        prompt.onPromptLaunched()
        assertFalse(prompt.shouldAsk(false, signedIn = true, locked = false, demoMode = false, quickMaskUsed = true))
    }

    @Test
    fun `a failing flag read does not throw into startup and never asks`() {
        val setting = object : NotificationPromptSetting {
            override val quickMaskUsed: Flow<Boolean> = MutableStateFlow(true)
            override suspend fun notificationPromptShown(): Boolean = throw java.io.IOException("corrupt store")
            override suspend fun setNotificationPromptShown(shown: Boolean) = Unit
            override suspend fun notificationRationaleDismissed(): Boolean = false
            override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) = Unit
            override suspend fun quickMaskUsed(): Boolean = true
            override suspend fun setQuickMaskUsed(used: Boolean) = Unit
        }
        val prompt = NotificationPrompt(current, setting, CoroutineScope(Dispatchers.Unconfined))

        runBlocking { prompt.load() }

        assertFalse(prompt.shouldAsk(false, signedIn = true, locked = false, demoMode = false, quickMaskUsed = true))
    }
}
