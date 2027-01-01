package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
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
import com.fastmask.ui.list.MaskRow
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.util.RelativeTime
import com.fastmask.ui.util.RelativeTimeBucket
import com.fastmask.ui.util.RelativeTimeUnit
import java.io.File
import java.time.Instant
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
            rowMetadataSetting = rowMetadataSetting,
        )

    private fun checkboxNode(label: String) = composeRule.onNode(
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox),
    )

    @Test
    fun rowDetailsDialogUpdatesLivePreviewAndPersistsSubsetAndAddressOnly() {
        val setting = FakeRowMetadataSetting(RowMetadataField.DEFAULT)
        val viewModel = createViewModel(setting)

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

        // Default summary shows "All details".
        composeRule.onNodeWithText(string(R.string.settings_row_metadata))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_all))
            .assertIsDisplayed()

        // Open dialog.
        composeRule.onNodeWithText(string(R.string.settings_row_metadata)).performClick()
        composeRule.waitForIdle()

        // All checkboxes start checked and preview includes all sample fields.
        checkboxNode(string(R.string.settings_row_metadata_domain)).assertIsOn()
        checkboxNode(string(R.string.settings_row_metadata_state)).assertIsOn()
        checkboxNode(string(R.string.settings_row_metadata_time)).assertIsOn()
        checkboxNode(string(R.string.settings_row_metadata_note)).assertIsOn()

        val allPreview = listOf(
            "acme.com",
            string(R.string.state_disabled),
            string(R.string.settings_row_metadata_preview_time),
            string(R.string.settings_row_metadata_preview_note),
        ).joinToString(" · ")
        composeRule.onNode(
            hasTestTag(ROW_METADATA_PREVIEW_TAG) and hasText(allPreview, substring = true),
        ).assertIsDisplayed()

        // Uncheck Status and Note -> preview updates live to "acme.com · 2h ago".
        checkboxNode(string(R.string.settings_row_metadata_state)).performClick()
        checkboxNode(string(R.string.settings_row_metadata_note)).performClick()
        composeRule.waitForIdle()

        checkboxNode(string(R.string.settings_row_metadata_state)).assertIsOff()
        checkboxNode(string(R.string.settings_row_metadata_note)).assertIsOff()

        val subsetPreview = "acme.com · ${string(R.string.settings_row_metadata_preview_time)}"
        composeRule.onNode(
            hasTestTag(ROW_METADATA_PREVIEW_TAG) and hasText(subsetPreview, substring = true),
        ).assertIsDisplayed()

        // Save -> persists {DOMAIN, TIME} and updates summary to "Domain, Time".
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_save)).performClick()
        composeRule.waitForIdle()

        assertEquals(setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME), setting.state.value)
        val expectedSubsetSummary =
            "${string(R.string.settings_row_metadata_domain)}, ${string(R.string.settings_row_metadata_time)}"
        composeRule.onNodeWithText(expectedSubsetSummary).assertIsDisplayed()

        // Re-open, uncheck remaining fields -> address-only preview hides metadata.
        composeRule.onNodeWithText(string(R.string.settings_row_metadata)).performClick()
        composeRule.waitForIdle()
        checkboxNode(string(R.string.settings_row_metadata_domain)).performClick()
        checkboxNode(string(R.string.settings_row_metadata_time)).performClick()
        composeRule.waitForIdle()

        composeRule.onNode(
            hasTestTag(ROW_METADATA_PREVIEW_TAG) and hasText("acme.com", substring = true),
        ).assertDoesNotExist()
        composeRule.onNode(
            hasTestTag(ROW_METADATA_PREVIEW_TAG) and hasText("shop.a7k2@fastmail.com", substring = true),
        ).assertIsDisplayed()

        // Save -> persists emptySet() and shows "Address only" summary.
        composeRule.onNodeWithText(string(R.string.settings_default_prefix_save)).performClick()
        composeRule.waitForIdle()

        assertEquals(emptySet<RowMetadataField>(), setting.state.value)
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_address_only)).assertIsDisplayed()
    }

    @Test
    fun cancelDiscardsDraftChanges() {
        val setting = FakeRowMetadataSetting(RowMetadataField.DEFAULT)
        val viewModel = createViewModel(setting)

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

        checkboxNode(string(R.string.settings_row_metadata_domain)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()

        assertEquals(RowMetadataField.DEFAULT, setting.state.value)
        assertEquals(emptyList<Set<RowMetadataField>>(), setting.setCalls)
        composeRule.onNodeWithText(string(R.string.settings_row_metadata_all)).assertIsDisplayed()
    }

    @Test
    fun previewMatchesRealMaskRowSupportingTextAcrossSelections() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val nowSec = 1_700_000_000L
        val twoHoursAgo = Instant.ofEpochSecond(nowSec - 7_200L)
        val previewTime = string(R.string.settings_row_metadata_preview_time)
        val realTime = RelativeTime.format(context, RelativeTimeBucket(RelativeTimeUnit.HOURS, 2))
        val previewNote = string(R.string.settings_row_metadata_preview_note)
        val sampleMask = MaskedEmail(
            id = "preview-parity",
            email = SAMPLE_PREVIEW_EMAIL,
            state = SAMPLE_PREVIEW_STATE,
            forDomain = "https://$SAMPLE_PREVIEW_DOMAIN",
            description = previewNote,
            createdBy = null,
            url = null,
            emailPrefix = "shop",
            createdAt = twoHoursAgo,
            lastMessageAt = twoHoursAgo,
        )
        var selectedFields by mutableStateOf(RowMetadataField.DEFAULT)

        composeRule.setContent {
            FastMaskTheme {
                Column {
                    MaskRow(
                        email = sampleMask,
                        index = 0,
                        count = 1,
                        nowSec = nowSec,
                        highlighted = false,
                        visibleRowMetadata = selectedFields,
                        onOpen = {},
                        onCopy = { true },
                        modifier = Modifier.testTag("real_mask_row"),
                    )
                    RowMetadataDialog(
                        selected = selectedFields,
                        onSave = {},
                        onDismiss = {},
                    )
                }
            }
        }

        val selections = listOf(
            RowMetadataField.DEFAULT,
            setOf(RowMetadataField.DOMAIN, RowMetadataField.TIME),
            setOf(RowMetadataField.STATE),
            emptySet(),
        )

        selections.forEach { selection ->
            composeRule.runOnIdle { selectedFields = selection }
            composeRule.waitForIdle()

            val previewTexts = composeRule.onNodeWithTag(ROW_METADATA_PREVIEW_TAG)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .map { it.text }
            val realRowTexts = composeRule.onNode(
                hasAnyAncestor(hasTestTag("real_mask_row")) and hasText(SAMPLE_PREVIEW_EMAIL),
            ).let {
                composeRule.onNodeWithTag("real_mask_row")
                    .fetchSemanticsNode()
                    .let { container ->
                        container.children.flatMap { child ->
                            if (SemanticsProperties.Text in child.config) {
                                child.config[SemanticsProperties.Text].map { it.text }
                            } else {
                                emptyList()
                            }
                        }
                    }
            }

            val previewSupporting = previewTexts.drop(1).firstOrNull().orEmpty()
            val realSupporting = realRowTexts.drop(1).firstOrNull().orEmpty()
                .replace(realTime, previewTime)

            assertEquals("Mismatch for selection $selection", realSupporting, previewSupporting)
        }
    }
}
