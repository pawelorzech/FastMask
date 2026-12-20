package com.fastmask.ui.components

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.adaptive.ProvideFastMaskAdaptiveInfo
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConfirmDialogWrappersTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun archiveMaskDialogRendersExpectedStringsAndInvokesCallbacks() {
        var confirmCount = 0
        var dismissCount = 0

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    ArchiveMaskDialog(
                        onConfirm = { confirmCount++ },
                        onDismiss = { dismissCount++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(string(R.string.email_detail_delete_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_delete_dialog_message)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_delete_confirm)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed().performClick()

        assertEquals(1, confirmCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun discardChangesDialogRendersExpectedStringsAndInvokesCallbacks() {
        var confirmCount = 0
        var dismissCount = 0

        composeRule.setContent {
            FastMaskTheme {
                ProvideFastMaskAdaptiveInfo {
                    DiscardChangesDialog(
                        onConfirm = { confirmCount++ },
                        onDismiss = { dismissCount++ },
                    )
                }
            }
        }

        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.discard_changes_message)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.discard_changes_confirm)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_cancel)).assertIsDisplayed().performClick()

        assertEquals(1, confirmCount)
        assertEquals(1, dismissCount)
    }
}
