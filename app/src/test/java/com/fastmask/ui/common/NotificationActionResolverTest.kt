package com.fastmask.ui.common

import com.fastmask.domain.repository.NotificationPromptSetting
import com.fastmask.domain.repository.NotificationStatus
import com.fastmask.quickmask.QuickMaskPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NotificationActionResolverTest {

    private class FakeNotificationPromptSetting(
        private val promptShown: Boolean = false,
        private val failRead: Boolean = false,
    ) : NotificationPromptSetting {
        var readCount: Int = 0
            private set

        override val quickMaskUsed: Flow<Boolean> = MutableStateFlow(false)

        override suspend fun notificationPromptShown(): Boolean {
            readCount++
            if (failRead) throw IOException("DataStore read failed")
            return promptShown
        }

        override suspend fun setNotificationPromptShown(shown: Boolean) = Unit

        override suspend fun notificationRationaleDismissed(): Boolean = false

        override suspend fun setNotificationRationaleDismissed(dismissed: Boolean) = Unit

        override suspend fun quickMaskUsed(): Boolean = false

        override suspend fun setQuickMaskUsed(used: Boolean) = Unit
    }

    @Test
    fun `watchChannelMuted is true only when app can post but watch channel is disabled`() {
        assertTrue(
            NotificationStatus(
                canPost = true,
                notificationsEnabled = true,
                postPermissionGranted = true,
                requiresRuntimePermission = true,
                watchChannelEnabled = false,
            ).watchChannelMuted,
        )
        assertFalse(
            NotificationStatus(
                canPost = true,
                notificationsEnabled = true,
                postPermissionGranted = true,
                requiresRuntimePermission = true,
                watchChannelEnabled = true,
            ).watchChannelMuted,
        )
        assertFalse(
            NotificationStatus(
                canPost = false,
                notificationsEnabled = false,
                postPermissionGranted = false,
                requiresRuntimePermission = true,
                watchChannelEnabled = false,
            ).watchChannelMuted,
        )
    }

    @Test
    fun `policySdkInt maps requiresRuntimePermission to Tiramisu boundary`() {
        val runtimeStatus = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val preRuntimeStatus = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = false,
            requiresRuntimePermission = false,
        )

        assertEquals(QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK, runtimeStatus.policySdkInt())
        assertEquals(QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK - 1, preRuntimeStatus.policySdkInt())
    }

    @Test
    fun `resolveNotificationPermissionAction requests runtime permission when never asked`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val promptSetting = FakeNotificationPromptSetting(promptShown = false)

        val action = resolveNotificationPermissionAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = false,
        )

        assertEquals(QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION, action)
        assertEquals(1, promptSetting.readCount)
    }

    @Test
    fun `resolveNotificationPermissionAction requests runtime permission when already asked and rationale allowed`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val promptSetting = FakeNotificationPromptSetting(promptShown = true)

        val action = resolveNotificationPermissionAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = true,
        )

        assertEquals(QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION, action)
    }

    @Test
    fun `resolveNotificationPermissionAction falls back to settings when already asked and rationale disallowed`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val promptSetting = FakeNotificationPromptSetting(promptShown = true)

        val action = resolveNotificationPermissionAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = false,
        )

        assertEquals(QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS, action)
    }

    @Test
    fun `resolveNotificationPermissionAction falls back to settings below runtime permission SDK`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = false,
            postPermissionGranted = false,
            requiresRuntimePermission = false,
        )
        val promptSetting = FakeNotificationPromptSetting(promptShown = false)

        val action = resolveNotificationPermissionAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = true,
        )

        assertEquals(QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS, action)
    }

    @Test
    fun `resolveNotificationPermissionAction treats prompt read failure as already asked`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
        )
        val promptSetting = FakeNotificationPromptSetting(failRead = true)

        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.OPEN_SETTINGS,
            resolveNotificationPermissionAction(
                status = status,
                notificationPromptSetting = promptSetting,
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            QuickMaskPolicy.SettingsNotificationAction.REQUEST_PERMISSION,
            resolveNotificationPermissionAction(
                status = status,
                notificationPromptSetting = promptSetting,
                shouldShowRationale = true,
            ),
        )
    }

    @Test
    fun `resolveWatchNotificationAction returns null without reading prompt setting when watch alerts can post`() = runTest {
        val status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            watchChannelEnabled = true,
        )
        val promptSetting = FakeNotificationPromptSetting(failRead = true)

        val action = resolveWatchNotificationAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = false,
        )

        assertNull(action)
        assertEquals(0, promptSetting.readCount)
    }

    @Test
    fun `resolveWatchNotificationAction opens channel settings without reading prompt setting when watch channel is muted`() = runTest {
        val status = NotificationStatus(
            canPost = true,
            notificationsEnabled = true,
            postPermissionGranted = true,
            requiresRuntimePermission = true,
            watchChannelEnabled = false,
        )
        val promptSetting = FakeNotificationPromptSetting(failRead = true)

        val action = resolveWatchNotificationAction(
            status = status,
            notificationPromptSetting = promptSetting,
            shouldShowRationale = false,
        )

        assertEquals(WatchNotificationAction.OPEN_CHANNEL_SETTINGS, action)
        assertEquals(0, promptSetting.readCount)
    }

    @Test
    fun `resolveWatchNotificationAction delegates to permission resolution when notifications cannot post`() = runTest {
        val status = NotificationStatus(
            canPost = false,
            notificationsEnabled = true,
            postPermissionGranted = false,
            requiresRuntimePermission = true,
            watchChannelEnabled = true,
        )

        assertEquals(
            WatchNotificationAction.REQUEST_PERMISSION,
            resolveWatchNotificationAction(
                status = status,
                notificationPromptSetting = FakeNotificationPromptSetting(promptShown = false),
                shouldShowRationale = false,
            ),
        )
        assertEquals(
            WatchNotificationAction.OPEN_SETTINGS,
            resolveWatchNotificationAction(
                status = status,
                notificationPromptSetting = FakeNotificationPromptSetting(failRead = true),
                shouldShowRationale = false,
            ),
        )
    }
}
