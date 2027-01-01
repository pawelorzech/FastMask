package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.testutil.FakeAccentSetting
import com.fastmask.testutil.FakeAppLockSetting
import com.fastmask.testutil.FakeConfirmDisableSetting
import com.fastmask.testutil.FakeCrashReportingSetting
import com.fastmask.testutil.FakeDefaultPrefixSetting
import com.fastmask.testutil.FakeLanguageSetting
import com.fastmask.testutil.FakeMaskExporter
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakeMonetizationAnalytics
import com.fastmask.testutil.FakeNotificationPromptSetting
import com.fastmask.testutil.FakeNotificationStatusProvider
import com.fastmask.testutil.FakeProRepository
import com.fastmask.testutil.FakeRowMetadataSetting
import com.fastmask.testutil.FakeSessionRepository
import com.fastmask.testutil.FakeSettingsBackupRepository
import com.fastmask.testutil.FakeSwipeActionSetting
import com.fastmask.testutil.FakeThemeModeSetting
import com.fastmask.testutil.FakeWatchSettings
import com.fastmask.testutil.FakeWatchedMaskSyncScheduler
import com.fastmask.testutil.FakeWatchedMasksRepository
import com.fastmask.testutil.FakeWidgetSetting
import com.fastmask.ui.theme.FastMaskTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsRowMetadataUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val temp = TemporaryFolder()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(rowMetadataSetting: FakeRowMetadataSetting): SettingsViewModel =
        SettingsViewModel(
            languageSetting = FakeLanguageSetting(null),
            sessionRepository = FakeSessionRepository(),
            accentSetting = FakeAccentSetting(),
            themeModeSetting = FakeThemeModeSetting(),
            rowMetadataSetting = rowMetadataSetting,
            appLockSetting = FakeAppLockSetting(enabled = false),
            proRepository = FakeProRepository(),
            maskedEmailRepository = FakeMaskedEmailRepository(),
            maskExporter = FakeMaskExporter { File(temp.root, "exports") },
            analytics = FakeMonetizationAnalytics(),
            crashReportingSetting = FakeCrashReportingSetting(initial = true),
            notificationPromptSetting = FakeNotificationPromptSetting(),
            notificationStatusProvider = FakeNotificationStatusProvider(),
            widgetSetting = FakeWidgetSetting(),
            swipeActionSetting = FakeSwipeActionSetting(),
            confirmDisableSetting = FakeConfirmDisableSetting(),
            watchSettings = FakeWatchSettings(),
            defaultPrefixSetting = FakeDefaultPrefixSetting(),
            watchedMasksRepository = FakeWatchedMasksRepository(),
            watchedMaskSyncScheduler = FakeWatchedMaskSyncScheduler(),
            settingsBackupRepository = FakeSettingsBackupRepository(),
        )

    @Test
    fun rowDetailsDialogUpdatesLivePreviewAndPersistsSelectionOnSave() {
        val rowMetadataSetting = FakeRowMetadataSetting(RowMetadataField.DEFAULT)
        val viewModel = createViewModel(rowMetadataSetting)

        composeRule.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    viewModel = viewModel,
                )
            }
        }

        // Default summary: "All details"
        composeRule.onNodeWithText(string(R.string.settings_row_metadata))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_all)).assertIsDisplayed()

        // Open dialog
        composeRule.onNodeWithText(string(R.string.settings_row_metadata)).performClick()
        composeRule.waitForIdle()

        // Preview initially displays all 4 fields for the disabled sample row
        val previewTime = string(R.string.settings_row_metadata_preview_time)
        val previewNote = string(R.string.settings_row_metadata_preview_note)
        val previewState = string(R.string.state_disabled)
        composeRule.onNodeWithTag("row_metadata_preview")
            .assertIsDisplayed()
            .assert(hasText("acme.com · $previewState · $previewTime · $previewNote"))

        // Uncheck Status and Note; verify live preview updates immediately
        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_status)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertIsOn().performClick()
        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_note)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertIsOn().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("row_metadata_preview")
            .assert(hasText("acme.com · $previewTime"))

        // Save persists subset and updates summary to comma-separated labels
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_save)).performClick()
        composeRule.waitForIdle()

        val expectedSubset = setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME)
        assertEquals(expectedSubset, rowMetadataSetting.state.value)
        assertEquals(listOf(expectedSubset), rowMetadataSetting.setCalls)
        composeRule.onNodeWithText(
            "${string(R.string.settings_row_metadata_domain)}, ${string(R.string.settings_row_metadata_time)}",
        ).assertIsDisplayed()

        // Re-open, uncheck remaining fields, verify address-only preview, then save
        composeRule.onNodeWithText(string(R.string.settings_row_metadata)).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_domain)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertIsOn().performClick()
        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_time)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertIsOn().performClick()
        composeRule.waitForIdle()

        composeRule.onNode(
            hasTestTag("row_metadata_preview") and hasText("acme.com", substring = true),
        ).assertDoesNotExist()
        composeRule.onNodeWithTag("row_metadata_preview")
            .assert(hasText("shop.a7k2@fastmail.com"))
        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_domain)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).assertIsOff()

        composeRule.onNodeWithText(string(R.string.settings_default_prefix_save)).performClick()
        composeRule.waitForIdle()

        assertEquals(emptySet<RowMetadataField>(), rowMetadataSetting.state.value)
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_address_only)).assertIsDisplayed()
    }

    @Test
    fun cancelDiscardsUncommittedCheckboxChanges() {
        val rowMetadataSetting = FakeRowMetadataSetting(setOf(RowMetadataField.DOMAIN))
        val viewModel = createViewModel(rowMetadataSetting)

        composeRule.setContent {
            FastMaskTheme {
                SettingsScreen(
                    onNavigateBack = {},
                    onLogout = {},
                    onSignInFromDemo = {},
                    onNavigateToPro = {},
                    viewModel = viewModel,
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_row_metadata))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNode(
            hasText(string(R.string.settings_row_metadata_note)) and
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
        ).performClick()
        composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(RowMetadataField.DOMAIN), rowMetadataSetting.state.value)
        assertEquals(emptyList<Set<RowMetadataField>>(), rowMetadataSetting.setCalls)
    }

    @Test
    fun addressOnlySummaryDisplaysInSettingsContent() {
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(visibleRowMetadata = emptySet()),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = {},
                )
            }
        }

        composeRule.onNodeWithText(string(R.string.settings_row_metadata))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_address_only)).assertIsDisplayed()
    }

    @Test
    fun statusOnlyPreviewDisplaysDisabledStateConsistentWithListRow() {
        composeRule.setContent {
            FastMaskTheme {
                RowMetadataDialog(
                    selectedFields = setOf(RowMetadataField.STATE),
                    onSave = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("row_metadata_preview")
            .assertIsDisplayed()
            .assert(hasText("shop.a7k2@fastmail.com"))
            .assert(hasText(string(R.string.state_disabled)))
        composeRule.onNode(
            hasTestTag("row_metadata_preview") and hasText(string(R.string.state_enabled), substring = true),
        ).assertDoesNotExist()
        composeRule.onNode(
            hasTestTag("row_metadata_preview") and hasText("acme.com", substring = true),
        ).assertDoesNotExist()
    }
}
