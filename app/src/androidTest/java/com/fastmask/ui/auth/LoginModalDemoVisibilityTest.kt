package com.fastmask.ui.auth

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.testutil.string
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Modal reauthentication sits over an active account screen. Offering the demo
 * shortcut there would wipe the user's token, caches, and preserved back stack,
 * so the demo button must only appear on non-modal login flows.
 */
@RunWith(AndroidJUnit4::class)
class LoginModalDemoVisibilityTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun renderLoginContent(isModal: Boolean) {
        compose.setContent {
            FastMaskTheme {
                LoginContent(
                    uiState = LoginUiState(),
                    showToken = false,
                    settingsOpenFailed = false,
                    onTokenChange = {},
                    onToggleShowToken = {},
                    onPaste = {},
                    onLogin = {},
                    onOpenTokenSettings = {},
                    onEnterDemo = {},
                    onBack = {},
                    isModal = isModal,
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun hidesDemoButtonWhenModal() {
        renderLoginContent(isModal = true)

        compose.onNodeWithText(string(R.string.login_try_demo)).assertDoesNotExist()
    }

    @Test
    fun showsDemoButtonWhenNotModal() {
        renderLoginContent(isModal = false)

        compose
            .onNodeWithText(string(R.string.login_try_demo))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
