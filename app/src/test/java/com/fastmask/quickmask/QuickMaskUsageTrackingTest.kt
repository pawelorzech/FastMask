package com.fastmask.quickmask

import android.content.Context
import com.fastmask.testutil.FakeNotificationPromptSetting
import com.fastmask.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class QuickMaskUsageTrackingTest {

    private val creator = mockk<QuickMaskCreator>()
    private val notifier = mockk<QuickMaskNotifier>(relaxed = true)
    private val promptSetting = FakeNotificationPromptSetting()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun runner(sdkInt: Int) = QuickMaskRunner(
        context = mockk<Context>(relaxed = true),
        quickMaskCreator = creator,
        notifier = notifier,
        dispatcher = mainDispatcherRule.dispatcher,
        notificationPromptSetting = promptSetting,
        sdkInt = sdkInt,
    )

    @Test
    fun `records quick mask use on Android 13+ when creation falls back to Toast`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@fastmail.com")
        every { notifier.showCreated(id = "m1", copied = any()) } returns false

        runner(sdkInt = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK).createFromTile { true }
        advanceUntilIdle()

        assertTrue(promptSetting.used)
    }

    @Test
    fun `does not record quick mask use when notification was posted`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@fastmail.com")
        every { notifier.showCreated(id = "m1", copied = any()) } returns true

        runner(sdkInt = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK).createFromTile { true }
        advanceUntilIdle()

        assertFalse(promptSetting.used)
    }

    @Test
    fun `does not record quick mask use below Android 13 even if notification fell back to Toast`() = runTest {
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@fastmail.com")
        every { notifier.showCreated(id = "m1", copied = any()) } returns false

        runner(sdkInt = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK - 1).createFromTile { true }
        advanceUntilIdle()

        assertFalse(promptSetting.used)
    }

    @Test
    fun `a storage failure when recording quick mask use does not fail creation`() = runTest {
        promptSetting.writeFailure = IOException("disk full")
        coEvery { creator.create() } returns QuickMaskResult.Created(id = "m1", email = "a@fastmail.com")
        every { notifier.showCreated(id = "m1", copied = any()) } returns false

        runner(sdkInt = QuickMaskPolicy.NOTIFICATION_PERMISSION_SDK).createFromTile { true }
        advanceUntilIdle()

        assertFalse(promptSetting.used)
    }
}
