package com.fastmask.ui.widget

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class WidgetOptInSheetUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun sheetShowsNoticeAndConfirmInvokesCallback() {
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_widget_addresses_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_widget_addresses_description)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.widget_show_addresses_action))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, confirms)
        assertEquals(0, dismisses)
    }

    @Test
    fun cancelButtonDismissesWithoutConfirming() {
        var confirms = 0
        var dismisses = 0
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                    onHidden = { hiddenCalls++ },
                )
            }
        }
        composeRule.waitForIdle()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithText(string(R.string.action_cancel))
                .assertIsDisplayed()
                .performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Cancel animates sheetState.hide() before invoking onDismiss/onHidden.
            assertEquals(0, dismisses)
            assertEquals(0, hiddenCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            assertEquals(0, confirms)
            assertEquals(1, dismisses)
            assertEquals(1, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun saveErrorKeepsSheetOpenWithLocalizedErrorAndRetry() {
        var confirms = 0
        var dismisses = 0
        var saveError by mutableStateOf(true)

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    saveError = saveError,
                    onConfirm = { confirms++ },
                    onDismiss = { dismisses++ },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.email_detail_error_save)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.error_retry))
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, confirms)
        assertEquals(0, dismisses)

        composeRule.runOnIdle { saveError = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.email_detail_error_save)).assertDoesNotExist()
    }

    @Test
    fun confirmingBlocksCancelAndProgrammaticCloseRunsOnHiddenAfterAnimation() {
        var visible by mutableStateOf(true)
        var confirming by mutableStateOf(true)
        var dismisses = 0
        var hiddenCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    visible = visible,
                    confirming = confirming,
                    onConfirm = {},
                    onDismiss = { dismisses++ },
                    onHidden = { hiddenCalls++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsNotEnabled()
        assertEquals(0, dismisses)
        assertEquals(0, hiddenCalls)

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                confirming = false
                visible = false
            }
            composeRule.mainClock.advanceTimeByFrame()

            // Still sliding out before onHidden triggers finish().
            composeRule.onNodeWithText(string(R.string.settings_widget_addresses_title)).assertExists()
            assertEquals(0, hiddenCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText(string(R.string.settings_widget_addresses_title)).assertDoesNotExist()
            assertEquals(0, dismisses)
            assertEquals(1, hiddenCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun pausedCancelBlocksStaleConfirmDuringHideAnimation() {
        var visible by mutableStateOf(true)
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    visible = visible,
                    confirming = false,
                    onConfirm = { confirms++ },
                    onDismiss = {
                        dismisses++
                        visible = false
                    },
                )
            }
        }
        composeRule.waitForIdle()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide: Confirm is disabled and ignores stale taps.
            composeRule.onNodeWithText(string(R.string.widget_show_addresses_action))
                .assertIsNotEnabled()
                .performClick()
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            assertEquals(0, confirms)
            assertEquals(1, dismisses)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun sheetTitleHasHeadingSemantics() {
        composeRule.setContent {
            FastMaskTheme {
                WidgetOptInSheet(
                    confirming = false,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_widget_addresses_title))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun actionsRemainReachableWhenScrolledAtCompactHeightAndLargeFontScale() {
        var confirms = 0
        var dismisses = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    Box(modifier = Modifier.height(220.dp)) {
                        WidgetOptInSheetContent(
                            confirming = false,
                            onConfirm = { confirms++ },
                            onDismiss = { dismisses++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(string(R.string.action_cancel))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, dismisses)

        composeRule.onNodeWithText(string(R.string.widget_show_addresses_action))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, confirms)
    }
}
