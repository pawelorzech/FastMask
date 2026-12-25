package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.domain.model.BackupSummary
import com.fastmask.domain.model.RestoreMode
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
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
}
