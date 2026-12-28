package com.fastmask.ui.adaptive

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.WindowSize
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import androidx.window.testing.layout.FoldingFeature
import androidx.window.testing.layout.WindowLayoutInfoPublisherRule
import com.fastmask.R
import com.fastmask.domain.model.AppLockTimeout
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.SwipeAction
import com.fastmask.ui.common.labelRes
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.settings.BackupPassphraseDialog
import com.fastmask.ui.settings.LanguagePickerDialog
import com.fastmask.ui.settings.LicensesDialog
import com.fastmask.ui.settings.MoreApps
import com.fastmask.ui.settings.MoreAppsDialog
import com.fastmask.ui.settings.RestorePassphraseDialog
import com.fastmask.ui.settings.SettingsAction
import com.fastmask.ui.settings.SettingsDialog
import com.fastmask.ui.settings.SettingsDialogHost
import com.fastmask.ui.settings.SettingsUiState
import com.fastmask.ui.settings.displayNameRes
import com.fastmask.ui.settings.labelRes
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp")
class HingeAwareAlertDialogScrollTest {

    private val publisherRule = WindowLayoutInfoPublisherRule()
    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val testRule: TestRule = RuleChain.outerRule(publisherRule).around(composeRule)

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Composable
    private fun DialogViewport(
        size: DpSize,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        DeviceConfigurationOverride(
            DeviceConfigurationOverride.ForcedSize(size) then
                DeviceConfigurationOverride.WindowSize(size),
        ) {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                FastMaskTheme {
                    ProvideFastMaskAdaptiveInfo {
                        content()
                    }
                }
            }
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun appLockTimeoutPickerScrollsToLastOptionAt200PercentFontScale() {
        val lastOption = AppLockTimeout.entries.last()
        var selectedAction: SettingsAction? = null
        var dismissed = false

        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.APP_LOCK_TIMEOUT,
                    state = SettingsUiState(appLockTimeout = AppLockTimeout.entries.first()),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { dismissed = true },
                    onAction = { selectedAction = it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_app_lock_timeout)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()

        composeRule.onNodeWithText(string(lastOption.labelRes))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SettingsAction.SelectAppLockTimeout(lastOption), selectedAction)
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun swipeStartToEndPickerScrollsToLastOptionInLandscape() {
        val lastOption = SwipeAction.entries.last()
        var selectedAction: SettingsAction? = null
        var dismissed = false

        composeRule.setContent {
            DialogViewport(size = DpSize(640.dp, 360.dp), fontScale = 1f) {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.SWIPE_START_TO_END,
                    state = SettingsUiState(swipeStartToEnd = SwipeAction.entries.first()),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { dismissed = true },
                    onAction = { selectedAction = it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()

        composeRule.onNodeWithText(string(lastOption.labelRes))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SettingsAction.SelectSwipeStartToEnd(lastOption), selectedAction)
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun swipeEndToStartPickerScrollsToLastOptionAt200PercentFontScale() {
        val lastOption = SwipeAction.entries.last()
        var selectedAction: SettingsAction? = null
        var dismissed = false

        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.SWIPE_END_TO_START,
                    state = SettingsUiState(swipeEndToStart = SwipeAction.entries.first()),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { dismissed = true },
                    onAction = { selectedAction = it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()

        composeRule.onNodeWithText(string(lastOption.labelRes))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SettingsAction.SelectSwipeEndToStart(lastOption), selectedAction)
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun confirmDialogWithLongMessageScrollsWhileButtonsStayClickableAt200PercentFontScale() {
        var confirmed = false
        var dismissed = false
        val longMessage = List(12) { index ->
            "Paragraph ${index + 1}: Permanently deleting this masked email address cannot be undone and any future messages will bounce."
        }.joinToString("\n\n")

        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                ConfirmDialog(
                    title = "Delete permanently?",
                    message = longMessage,
                    confirmText = "Delete",
                    dismissText = "Cancel",
                    onConfirm = { confirmed = true },
                    onDismiss = { dismissed = true },
                )
            }
        }

        val scrollNode = composeRule.onNode(hasScrollAction()).assertIsDisplayed()
        val initialRange = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected scrollable overflow for multi-paragraph message, maxValue=${initialRange.maxValue()}", initialRange.maxValue() > 0f)

        scrollNode.performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        val scrolledValue = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Expected scroll offset to advance after swipeUp, value=$scrolledValue", scrolledValue > 0f)

        composeRule.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertTrue(dismissed)
        assertTrue(confirmed)
    }

    @Test
    @Config(qualifiers = "w840dp-h800dp")
    fun confirmDialogWithLongMessageScrollsAndKeepsButtonsReachableInTabletopPosture() {
        var observedTabletop = false
        var confirmed = false
        val longMessage = List(10) { index ->
            "Paragraph ${index + 1}: Signing out clears your locally stored API token and pauses watch alerts until you sign in again."
        }.joinToString("\n\n")

        composeRule.setContent {
            DialogViewport(size = DpSize(840.dp, 800.dp), fontScale = 1f) {
                observedTabletop = currentFastMaskAdaptiveInfo().posture.isTabletop
                ConfirmDialog(
                    title = "Sign out?",
                    message = longMessage,
                    confirmText = "Sign out",
                    dismissText = "Cancel",
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }

        val tabletopFeature = FoldingFeature(
            activity = composeRule.activity,
            size = 20,
            state = FoldingFeature.State.HALF_OPENED,
            orientation = FoldingFeature.Orientation.HORIZONTAL,
        )
        publisherRule.overrideWindowLayoutInfo(WindowLayoutInfo(listOf(tabletopFeature)))
        composeRule.waitForIdle()

        assertTrue(observedTabletop)
        composeRule.onNodeWithTag("hinge_aware_dialog_box").assertIsDisplayed()
        val scrollNode = composeRule.onNode(hasScrollAction()).assertIsDisplayed()
        val range = scrollNode.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("Expected scrollable overflow in tabletop posture, maxValue=${range.maxValue()}", range.maxValue() > 0f)

        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Sign out").assertIsDisplayed().performClick()
        assertTrue(confirmed)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun settingsInfoDialogAllowsScrollingAndDismissingInLandscape() {
        var dismissed = false

        composeRule.setContent {
            DialogViewport(size = DpSize(640.dp, 360.dp), fontScale = 1f) {
                SettingsDialogHost(
                    activeDialog = SettingsDialog.TILE_MANUAL,
                    state = SettingsUiState(),
                    moreApps = emptyList(),
                    snackbarHostState = remember { SnackbarHostState() },
                    onDismissDialog = { dismissed = true },
                    onAction = {},
                )
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.settings_quick_access_tile_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_ok)).assertIsDisplayed().performClick()
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp")
    fun languagePickerDialogScrollsLazyColumnToLastLanguageInLandscape() {
        val lastLanguage = Language.entries.last()
        var selectedLanguage: Language? = null

        composeRule.setContent {
            DialogViewport(size = DpSize(640.dp, 360.dp), fontScale = 1f) {
                LanguagePickerDialog(
                    selected = null,
                    onSelect = { selectedLanguage = it },
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()

        val lastLabel = string(lastLanguage.displayNameRes)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(lastLabel))
        composeRule.onNodeWithText(lastLabel)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .performClick()
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()

        assertEquals(lastLanguage, selectedLanguage)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun languagePickerDialogRendersWithoutCrashAt200PercentFontScale() {
        val lastLanguage = Language.entries.last()

        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                LanguagePickerDialog(
                    selected = Language.ENGLISH,
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()
        val lastLabel = string(lastLanguage.displayNameRes)
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(lastLabel))
        composeRule.onNodeWithText(lastLabel).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun backupPassphraseDialogHasSingleScrollContainerAt200PercentFontScale() {
        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                BackupPassphraseDialog(onConfirm = {}, onDismiss = {})
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.backup_passphrase_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun restorePassphraseDialogHasSingleScrollContainerAt200PercentFontScale() {
        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                RestorePassphraseDialog(
                    fileName = "fastmask-backup-2026.fmbak",
                    errorRes = null,
                    isDecrypting = false,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.restore_passphrase_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun moreAppsDialogHasSingleScrollContainerAt200PercentFontScale() {
        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                MoreAppsDialog(
                    apps = MoreApps.otherThan("com.fastmask"),
                    onOpenApp = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.more_apps_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_close)).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp")
    fun licensesDialogHasSingleScrollContainerAt200PercentFontScale() {
        composeRule.setContent {
            DialogViewport(size = DpSize(360.dp, 640.dp), fontScale = 2f) {
                LicensesDialog(onDismiss = {})
            }
        }

        composeRule.onAllNodes(hasScrollAction()).assertCountEquals(1)
        composeRule.onNodeWithText(string(R.string.settings_licenses_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_close)).assertIsDisplayed()
    }
}
