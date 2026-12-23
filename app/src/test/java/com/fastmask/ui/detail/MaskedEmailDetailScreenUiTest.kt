package com.fastmask.ui.detail

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskedEmailDetailScreenUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        emailId: String = "m1",
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
    ) =
        MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to emailId)),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(initial = com.fastmask.domain.model.Session.ACCOUNT),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )

    private fun setDetailScreen(
        viewModel: MaskedEmailDetailViewModel,
        onArchived: (String, EmailState) -> Unit = { _, _ -> },
    ) {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailScreen(
                    onNavigateBack = {},
                    onArchived = onArchived,
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    showDemoBanner = false,
                    viewModel = viewModel,
                )
            }
        }
    }

    @Test
    fun dirtyCancelOpensDiscardDialogAndRespectsDismissAndConfirm() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "Original")))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.startEditing()
            viewModel.onDescriptionChange("Unsaved draft")
        }
        composeRule.waitForIdle()

        // Tapping Cancel with dirty edits must open DiscardChangesDialog rather than wiping edits.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()
        assertTrue(viewModel.uiState.value.isEditing)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Dismissing keeps edit mode and the draft intact.
        composeRule.onNodeWithText(string(R.string.discard_changes_cancel)).performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertTrue(viewModel.uiState.value.isEditing)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Re-opening and confirming discards edits and exits edit mode.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_confirm)).performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertFalse(viewModel.uiState.value.isEditing)
        assertEquals("Original", viewModel.uiState.value.editedDescription)
    }

    @Test
    fun cleanCancelExitsEditModeWithoutDiscardDialog() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "Original")))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle { viewModel.startEditing() }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertFalse(viewModel.uiState.value.isEditing)
    }

    @Test
    fun inlineErrorBannerCanBeDismissedAndRetried() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "Original")))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            repo.failure = IOException("offline")
            viewModel.startEditing()
            viewModel.onDescriptionChange("Updated")
            viewModel.saveChanges()
        }
        composeRule.waitForIdle()

        // Inline banner shows Retry and Close controls.
        composeRule.onNodeWithText(string(R.string.error_network)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.error_retry)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.action_close)).performClick()
        composeRule.waitForIdle()
        assertNull(viewModel.uiState.value.error)

        // Trigger another failed save, then tap Retry once network recovers.
        composeRule.runOnIdle { viewModel.saveChanges() }
        composeRule.waitForIdle()
        assertEquals(2, repo.updateCalls)

        repo.failure = null
        repo.beforeUpdate = { repo.emails = listOf(mask("m1", description = "Updated")) }
        composeRule.onNodeWithText(string(R.string.error_retry)).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(3, repo.updateCalls)
        assertNull(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.isEditing)
        assertEquals("Updated", viewModel.uiState.value.email?.description)
    }

    @Test
    fun pinButtonTogglesPinStateImmediatelyAndHidesForDeletedMask() {
        val pinnedRepo = FakePinnedMasksRepository()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo, pinnedRepo = pinnedRepo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_pin)).performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("m1" in pinnedRepo.state.value)
        composeRule.onNodeWithText(string(R.string.action_unpin)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertFalse("m1" in pinnedRepo.state.value)
        composeRule.onNodeWithText(string(R.string.action_pin)).assertIsDisplayed()
    }

    @Test
    fun pinButtonIsHiddenForDeletedMask() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_unpin)).assertDoesNotExist()
    }

    @Test
    fun archiveButtonArchivesImmediatelyWithoutConfirmationDialog() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DISABLED)))
        val viewModel = createViewModel(repo)
        var archivedCallback: Pair<String, EmailState>? = null
        setDetailScreen(viewModel, onArchived = { id, prev -> archivedCallback = id to prev })
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_delete))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertEquals("m1" to EmailState.DISABLED, archivedCallback)
    }

    @Test
    fun archivedMaskDisplaysRestoreActionLabel() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Restore").assertIsDisplayed()
    }

    @Test
    fun showFullScreenOpensDialogSwitchesModesAndDismisses() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", email = "alpha.9@fastmail.com", state = EmailState.ENABLED)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performClick()
        composeRule.onNodeWithText("Alfa").assertIsDisplayed()

        composeRule.onNodeWithText(string(R.string.presentation_mode_qr)).performClick()
        composeRule.onNodeWithText(string(R.string.presentation_qr_mailto_toggle)).assertIsDisplayed()

        composeRule.onNodeWithContentDescription(string(R.string.action_close)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).assertDoesNotExist()
    }

    @Test
    fun archivedMaskCanOpenFullScreenDisplayFromDetailScreen() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", email = "archived.1@fastmail.com", state = EmailState.DELETED)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).assertIsDisplayed()
    }
}
