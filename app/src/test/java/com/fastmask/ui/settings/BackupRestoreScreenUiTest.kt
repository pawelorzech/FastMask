package com.fastmask.ui.settings

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupRestoreScreenUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @Test
    fun activeStateRendersSummaryCardAutomaticAndManualSections() {
        val actions = mutableListOf<BackupRestoreAction>()
        composeRule.setContent {
            FastMaskTheme {
                BackupRestoreContent(
                    state = BackupRestoreScreenUiState(
                        autoBackup = AutoBackupConfig(
                            enabled = true,
                            folderUri = "content://tree/documents/FastMask%20Backups",
                            folderDisplayName = "Documents/FastMask Backups",
                            frequency = AutoBackupFrequency.EVERY_TWO_DAYS,
                            retention = AutoBackupRetention.THIRTY_DAYS,
                            hasPassphrase = true,
                            lastBackupEpochMs = 1_798_099_200_000L,
                            lastBackupPinnedCount = 12,
                            lastBackupWatchedCount = 4,
                        ),
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_backup_restore_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_restore_status_active)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_restore_back_up_now)).assertIsDisplayed()

        // Capture screenshot of the active Backup & restore screen for visual verification.
        val outFile = File("/tmp/backup_restore_active.png")
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(outFile.length() > 0)

        composeRule.onNodeWithText("Documents/FastMask Backups").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_restore_frequency_every_two_days))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_restore_passphrase_stored))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_backup_title)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_restore_title)).performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.backup_restore_back_up_now)).performScrollTo().performClick()
        assertEquals(listOf(BackupRestoreAction.BackUpNow), actions)
    }

    @Test
    fun folderPermissionLostStateRendersRecoveryCardAndAction() {
        val actions = mutableListOf<BackupRestoreAction>()
        composeRule.setContent {
            FastMaskTheme {
                BackupRestoreContent(
                    state = BackupRestoreScreenUiState(
                        autoBackup = AutoBackupConfig(
                            enabled = true,
                            folderUri = "content://tree/revoked",
                            folderDisplayName = "Documents/FastMask Backups",
                            hasPassphrase = true,
                            lastFailureReason = AutoBackupFailureReason.FOLDER_PERMISSION_LOST,
                        ),
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.backup_restore_status_failed)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.backup_restore_error_folder)).assertIsDisplayed()

        val outFile = File("/tmp/backup_restore_error.png")
        composeRule.waitForIdle()
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(outFile.length() > 0)

        composeRule.onNodeWithText(string(R.string.backup_restore_choose_folder)).performClick()
        assertEquals(listOf(BackupRestoreAction.ChooseFolder), actions)
    }

    @Test
    fun frequencyAndRetentionDialogsEmitSelectedOptions() {
        val actions = mutableListOf<BackupRestoreAction>()
        composeRule.setContent {
            FastMaskTheme {
                BackupRestoreContent(
                    state = BackupRestoreScreenUiState(
                        autoBackup = AutoBackupConfig(
                            enabled = false,
                            frequency = AutoBackupFrequency.EVERY_TWO_DAYS,
                            retention = AutoBackupRetention.THIRTY_DAYS,
                        ),
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { actions += it },
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.backup_restore_status_inactive)).assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.backup_restore_frequency_title)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.backup_restore_frequency_daily)).performClick()

        composeRule.onNodeWithText(string(R.string.backup_restore_retention_title)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.backup_restore_retention_days, 60)).performClick()

        assertEquals(
            listOf(
                BackupRestoreAction.SelectFrequency(AutoBackupFrequency.DAILY),
                BackupRestoreAction.SelectRetention(AutoBackupRetention.SIXTY_DAYS),
            ),
            actions,
        )
    }
}
