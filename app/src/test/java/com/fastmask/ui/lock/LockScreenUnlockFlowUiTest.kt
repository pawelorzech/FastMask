package com.fastmask.ui.lock

import android.content.Context
import android.hardware.biometrics.BiometricManager as PlatformBiometricManager
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.biometric.AuthenticationResult
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class LockScreenUnlockFlowUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        AppLockGate.resetDefaultProcessStateForTest()
    }

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun autoPromptLaunchesAndSuccessUnlocksLockScreen() {
        val gate = AppLockGate()
        gate.restore(savedInstanceState = null, lockAtLaunch = true)
        var launchCount = 0
        val fakeLauncher = UnlockPromptLauncher {
            launchCount++
            true
        }

        composeRule.setContent {
            FastMaskTheme {
                LockScreen(
                    onUnlockClick = { gate.requestUnlock(fakeLauncher, "Unlock") },
                    promptActive = gate.promptShowing,
                    unlocked = gate.unlocked,
                    onUnlockedAnimationFinished = gate::onUnlockAnimationFinished,
                )
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner, gate.autoPromptPending) {
                    if (!gate.autoPromptPending) return@LaunchedEffect
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        gate.consumeAutoPrompt(fakeLauncher, "Unlock")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, launchCount)
        assertTrue(gate.promptShowing)
        assertFalse(gate.autoPromptPending)

        composeRule.runOnIdle {
            gate.onAuthenticationResult(
                AuthenticationResult.Success(null, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC),
            )
        }
        composeRule.mainClock.advanceTimeBy(UnlockSuccessMillis + 50L)
        composeRule.waitForIdle()

        assertFalse(gate.promptShowing)
        assertFalse(gate.locked)
        assertFalse(gate.unlocked)
    }

    @Test
    fun userCancellationClearsPromptShowingAndAllowsTappingUnlockAgain() {
        val gate = AppLockGate()
        gate.restore(savedInstanceState = null, lockAtLaunch = true)
        var launchCount = 0
        val fakeLauncher = UnlockPromptLauncher {
            launchCount++
            true
        }

        composeRule.setContent {
            FastMaskTheme {
                LockScreen(
                    onUnlockClick = { gate.requestUnlock(fakeLauncher, "Unlock") },
                    promptActive = gate.promptShowing,
                    unlocked = gate.unlocked,
                    onUnlockedAnimationFinished = gate::onUnlockAnimationFinished,
                )
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner, gate.autoPromptPending) {
                    if (!gate.autoPromptPending) return@LaunchedEffect
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        gate.consumeAutoPrompt(fakeLauncher, "Unlock")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, launchCount)
        assertTrue(gate.promptShowing)

        composeRule.runOnIdle {
            gate.onAuthenticationResult(
                AuthenticationResult.Error(BiometricPrompt.ERROR_USER_CANCELED, "Canceled"),
            )
        }
        composeRule.waitForIdle()

        assertFalse(gate.promptShowing)
        assertTrue(gate.locked)

        composeRule.onNodeWithText(string(R.string.app_lock_unlock))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, launchCount)
        assertTrue(gate.promptShowing)
    }

    @Test
    fun rememberUnlockPromptLauncherComposesAndOpensGateWhenDeviceHasNoLock() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val biometricManager = context.getSystemService(PlatformBiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometricManager).setCanAuthenticate(false)
        assertFalse(canUseAppLock(context))

        val gate = AppLockGate()
        gate.restore(savedInstanceState = null, lockAtLaunch = true)

        composeRule.setContent {
            FastMaskTheme {
                val launcher = rememberUnlockPromptLauncher(gate)
                LockScreen(
                    onUnlockClick = { gate.requestUnlock(launcher, "Unlock") },
                    promptActive = gate.promptShowing,
                    unlocked = gate.unlocked,
                    onUnlockedAnimationFinished = gate::onUnlockAnimationFinished,
                )
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner, gate.autoPromptPending, launcher) {
                    if (!gate.autoPromptPending) return@LaunchedEffect
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        gate.consumeAutoPrompt(launcher, "Unlock")
                    }
                }
            }
        }

        composeRule.waitForIdle()
        // Robolectric has no enrolled biometrics or device credential, so canUseAppLock is false
        // and the launcher immediately opens the gate without leaving promptShowing stuck.
        assertFalse(gate.promptShowing)
        assertFalse(gate.locked)
        assertFalse(gate.autoPromptPending)
    }
}
