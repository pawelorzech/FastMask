package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.RestoreMode
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class SettingsBackupRestoreUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun backupAndRestoreRowsVisibleForSignedInFreeUsersEvenWhenMonetizationDisabled() {
        val actions = mutableListOf<SettingsAction>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isDemo = false,
                        isPro = false,
                        appLockEnabled = false,
                        crashReportingEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                    monetizationEnabled = false,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_backup_title))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.settings_restore_title))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertEquals(
            listOf(SettingsAction.RequestBackup, SettingsAction.RequestRestore),
            actions,
        )
    }

    @Test
    fun backupAndRestoreRowsHiddenInDemoMode() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isDemo = true,
                        isPro = false,
                        appLockEnabled = false,
                        crashReportingEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                    monetizationEnabled = true,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_backup_title)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.settings_restore_title)).assertDoesNotExist()
    }

    @Test
    fun restorePreviewSheetDisplaysSummaryAndSwitchesMergeReplaceModes() {
        var selectedMode = RestoreMode.MERGE
        var confirmed = false
        val summary = BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 12,
            watchedCount = 4,
            preferencesCount = 8,
            isDifferentAccount = false,
        )

        composeRule.setContent {
            FastMaskTheme {
                RestoreBackupSheetContent(
                    fileName = "fastmask-2026-12-24.fastmask-backup",
                    summary = summary,
                    selectedMode = selectedMode,
                    isApplying = false,
                    onSelectMode = { selectedMode = it },
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_summary_pinned, 12)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_summary_watched, 4)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_summary_preferences, 8)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_api_token_notice)).assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.restore_mode_replace_title)).performClick()
        assertEquals(RestoreMode.REPLACE, selectedMode)

        composeRule.onNodeWithText(string(R.string.restore_action_confirm)).performClick()
        assertEquals(true, confirmed)
    }

    @Test
    fun restorePreviewSheetShowsDifferentAccountWarningAndPreferencesOnlyAction() {
        val summary = BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 3,
            watchedCount = 2,
            preferencesCount = 8,
            isDifferentAccount = true,
        )

        composeRule.setContent {
            FastMaskTheme {
                RestoreBackupSheetContent(
                    fileName = "other-account.fastmask-backup",
                    summary = summary,
                    selectedMode = RestoreMode.PREFERENCES_ONLY,
                    isApplying = false,
                    onSelectMode = {},
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.restore_different_account_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_action_preferences_only)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_mode_merge_title)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.restore_mode_replace_title)).assertDoesNotExist()
    }

    @Test
    fun backupPassphraseDialogDisablesSubmitUntilPassphraseValid() {
        composeRule.setContent {
            FastMaskTheme {
                BackupPassphraseDialog(
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.backup_passphrase_dialog_message)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_passphrase_continue)).assertIsNotEnabled()
    }

    @Test
    fun restoreBackupBottomSheetIgnoresDismissWhileApplyingAndRoutesCancelThroughRequestDismiss() {
        val summary = BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 5,
            watchedCount = 2,
            preferencesCount = 8,
            isDifferentAccount = false,
        )
        var fileName by mutableStateOf<String?>("backup.fastmask-backup")
        var currentSummary by mutableStateOf<BackupSummary?>(summary)
        var isApplying by mutableStateOf(true)
        var dismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                RestoreBackupBottomSheet(
                    fileName = fileName,
                    summary = currentSummary,
                    selectedMode = RestoreMode.MERGE,
                    isApplying = isApplying,
                    onSelectMode = {},
                    onConfirm = {},
                    onDismiss = {
                        dismissCalls++
                        fileName = null
                        currentSummary = null
                    },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assertIsDisplayed()

        // While applying, Cancel is disabled and dismiss requests are ignored.
        composeRule.onNodeWithText(string(R.string.action_cancel))
            .assertIsNotEnabled()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assertIsDisplayed()
        assertEquals(0, dismissCalls)

        // Once applying finishes, Cancel routes through requestDismiss (animates hide before onDismiss).
        composeRule.runOnIdle { isApplying = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsEnabled()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide: sheet remains mounted and onDismiss has not fired yet.
            composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assertExists()
            assertEquals(0, dismissCalls)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assertDoesNotExist()
            assertEquals(1, dismissCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun backupPassphraseDialogDefersLengthErrorUntilBlurOrSubmitAndSubmitsOnDone() {
        var submitted: String? = null
        composeRule.setContent {
            FastMaskTheme {
                BackupPassphraseDialog(
                    onConfirm = { chars ->
                        submitted = String(chars)
                        chars.fill('\u0000')
                    },
                    onDismiss = {},
                )
            }
        }

        val passphraseField = composeRule.onNodeWithText(string(R.string.backup_passphrase_label))
        val confirmField = composeRule.onNodeWithText(string(R.string.backup_passphrase_confirm_label))

        // First typed character must not flash the short-passphrase error.
        passphraseField.performClick()
        passphraseField.performTextInput("a")
        composeRule.onNodeWithText(string(R.string.backup_passphrase_error_short)).assertDoesNotExist()

        // Leaving the passphrase field via IME Next shows the short-passphrase error.
        passphraseField.performImeAction()
        composeRule.onNodeWithText(string(R.string.backup_passphrase_error_short)).assertIsDisplayed()

        // Pressing Done while invalid does not submit.
        confirmField.performImeAction()
        assertNull(submitted)

        // Completing a valid matching passphrase and pressing Done submits immediately.
        passphraseField.performClick()
        passphraseField.performTextInput("bcdefgh")
        confirmField.performClick()
        confirmField.performTextInput("abcdefgh")
        confirmField.performImeAction()

        assertEquals("abcdefgh", submitted)
    }

    @Test
    fun restorePassphraseDialogSubmitsOnImeDoneAndShowsLoadingLabelWhileDecrypting() {
        var isDecrypting by mutableStateOf(false)
        var submitted: String? = null

        composeRule.setContent {
            FastMaskTheme {
                RestorePassphraseDialog(
                    fileName = "backup.fastmask-backup",
                    errorRes = null,
                    isDecrypting = isDecrypting,
                    onConfirm = { chars ->
                        submitted = String(chars)
                        chars.fill('\u0000')
                    },
                    onDismiss = {},
                )
            }
        }

        val passphraseField = composeRule.onNodeWithText(string(R.string.backup_passphrase_label))
        passphraseField.performClick()
        passphraseField.performTextInput("secret-pass")
        passphraseField.performImeAction()
        assertEquals("secret-pass", submitted)

        composeRule.runOnIdle { isDecrypting = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.state_working)).assertIsDisplayed()
    }

    @Test
    fun backupPassphraseDialogExposesErrorSemanticsAndPoliteLiveRegionAndScrolls() {
        composeRule.setContent {
            FastMaskTheme {
                BackupPassphraseDialog(
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        val passphraseField = composeRule.onNodeWithText(string(R.string.backup_passphrase_label))
        val shortError = string(R.string.backup_passphrase_error_short)

        // Trigger short-passphrase error via blur/IME Next.
        passphraseField.performClick()
        passphraseField.performTextInput("abc")
        passphraseField.performImeAction()

        passphraseField.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, shortError))
        composeRule.onNode(
            hasText(shortError) and hasAnyAncestor(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ),
            useUnmergedTree = true,
        ).assertExists()

        // Body column is vertically scrollable.
        composeRule.onNode(hasScrollAction()).assertExists()
    }

    @Test
    fun restorePassphraseDialogExposesDecryptionErrorSemanticsAndScrollsWithLongFileName() {
        val longFileName = "very-long-fastmask-encrypted-backup-archive-name-2026-12-26-with-extra-segments.fastmask-backup"
        composeRule.setContent {
            FastMaskTheme {
                RestorePassphraseDialog(
                    fileName = longFileName,
                    errorRes = R.string.restore_error_wrong_passphrase,
                    isDecrypting = false,
                    onConfirm = {},
                    onDismiss = {},
                )
            }
        }

        val wrongPassError = string(R.string.restore_error_wrong_passphrase)
        composeRule.onNodeWithText(string(R.string.backup_passphrase_label))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, wrongPassError))
        composeRule.onNode(
            hasText(wrongPassError) and hasAnyAncestor(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
            ),
            useUnmergedTree = true,
        ).assertExists()
        composeRule.onNode(hasScrollAction()).assertExists()
        composeRule.onNodeWithText(longFileName).assertIsDisplayed()
    }

    @Test
    fun restorePreviewSheetMarksHeadingPoliteWarningAndStylesReplaceModeDestructively() {
        var selectedMode by mutableStateOf(RestoreMode.MERGE)
        var confirmedCount = 0
        val recordedHaptics = mutableListOf<HapticFeedbackType>()
        val fakeHaptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                recordedHaptics += hapticFeedbackType
            }
        }
        val summary = BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 12,
            watchedCount = 4,
            preferencesCount = 8,
            isDifferentAccount = false,
        )

        composeRule.setContent {
            CompositionLocalProvider(LocalHapticFeedback provides fakeHaptic) {
                FastMaskTheme {
                    RestoreBackupSheetContent(
                        fileName = "fastmask-2026-12-24.fastmask-backup",
                        summary = summary,
                        selectedMode = selectedMode,
                        isApplying = false,
                        onSelectMode = { selectedMode = it },
                        onConfirm = { confirmedCount++ },
                        onDismiss = {},
                    )
                }
            }
        }

        // Title has heading semantics for TalkBack navigation.
        composeRule.onNodeWithText(string(R.string.restore_sheet_title)).assert(isHeading())

        // Merge mode uses standard Restore label and does not fire confirm haptic.
        composeRule.onNodeWithText(string(R.string.restore_action_confirm))
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, confirmedCount)
        assertEquals(emptyList<HapticFeedbackType>(), recordedHaptics)

        // Switching to Replace updates the confirm button label and fires Confirm haptic on click.
        composeRule.onNodeWithText(string(R.string.restore_mode_replace_title)).performClick()
        composeRule.onNodeWithText(string(R.string.restore_action_replace))
            .assertIsDisplayed()
            .performClick()
        assertEquals(2, confirmedCount)
        assertEquals(listOf(HapticFeedbackType.Confirm), recordedHaptics)
    }

    @Test
    fun restorePreviewSheetMarksDifferentAccountWarningAsPoliteLiveRegionAndReflowsAt200PercentFontScale() {
        val summary = BackupSummary(
            createdAtEpochMs = 1_798_099_200_000L,
            pinnedCount = 3,
            watchedCount = 2,
            preferencesCount = 8,
            isDifferentAccount = true,
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2f),
            ) {
                FastMaskTheme {
                    Box(modifier = Modifier.width(360.dp)) {
                        RestoreBackupSheetContent(
                            fileName = "other-account.fastmask-backup",
                            summary = summary,
                            selectedMode = RestoreMode.PREFERENCES_ONLY,
                            isApplying = false,
                            onSelectMode = {},
                            onConfirm = {},
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        val politeLiveRegion = SemanticsMatcher.expectValue(
            SemanticsProperties.LiveRegion,
            LiveRegionMode.Polite,
        )
        composeRule.onNode(
            hasText(string(R.string.restore_different_account_title)) and hasAnyAncestor(politeLiveRegion),
            useUnmergedTree = true,
        ).assertExists()

        // Both action buttons remain reachable and displayed at 200% font scale on a 360dp width.
        composeRule.onNodeWithText(string(R.string.action_cancel))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.restore_action_preferences_only))
            .performScrollTo()
            .assertIsDisplayed()
    }
}
