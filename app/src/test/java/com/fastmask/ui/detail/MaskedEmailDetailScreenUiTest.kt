package com.fastmask.ui.detail

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.theme.FastMaskTheme
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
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
        onRotated: (RotationNotice) -> Unit = {},
        pendingRotationNotice: RotationNotice? = null,
        onRotationNoticeConsumed: (RotationNotice) -> Unit = {},
        onCopyEmail: ((String) -> Boolean)? = null,
    ) {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailScreen(
                    onNavigateBack = {},
                    onArchived = onArchived,
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    showDemoBanner = false,
                    onRotated = onRotated,
                    pendingRotationNotice = pendingRotationNotice,
                    onRotationNoticeConsumed = onRotationNoticeConsumed,
                    onCopyEmail = onCopyEmail,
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

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label))
            .performScrollTo()
            .performTextReplacement("Unsaved draft")
        composeRule.waitForIdle()

        // Tapping Cancel with dirty edits must open DiscardChangesDialog rather than wiping edits.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()
        assertTrue(viewModel.uiState.value.hasChanges)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Dismissing keeps the draft intact.
        composeRule.onNodeWithText(string(R.string.discard_changes_cancel)).performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertTrue(viewModel.uiState.value.hasChanges)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Re-opening and confirming discards edits and hides EditActions.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().performClick()
        composeRule.onNodeWithText(string(R.string.discard_changes_confirm)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertFalse(viewModel.uiState.value.hasChanges)
        assertEquals("Original", viewModel.uiState.value.editedDescription)
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.email_detail_save)).assertDoesNotExist()
    }

    @Test
    fun cleanStateShowsDirectInlineFieldsAndMetadataWithoutEditToggleOrActions() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    description = "Original",
                    forDomain = "example.com",
                    url = "https://example.com",
                    createdAt = Instant.parse("2026-06-01T10:00:00Z"),
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        // No Edit/Close header toggle and no EditActions when clean.
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_edit_action)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_edit_stop)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.email_detail_save)).assertDoesNotExist()

        // Inline fields are directly editable and read-only metadata is visible.
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_domain_label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_url_label))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()

        composeRule.onNodeWithText(string(R.string.email_detail_created)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_last_message)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_created_by)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun directInlineEditFocusesImmediatelyAndKeepsMetadataVisible() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    description = "Original",
                    createdAt = Instant.parse("2026-06-01T10:00:00Z"),
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val descriptionField = composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label))
        descriptionField.performScrollTo().performClick()
        descriptionField.assertIsFocused()
        descriptionField.performTextReplacement("New note")
        composeRule.waitForIdle()

        // Contextual actions appear while read-only metadata remains visible.
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_save)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_created)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_last_message)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_created_by)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun imeDoneOnUrlFieldSavesWhenDirtyAndClearsFocusWhenClean() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "Original", url = "https://example.com")),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val urlField = composeRule.onNodeWithContentDescription(string(R.string.email_detail_url_label))

        // Clean state: IME Done clears focus without saving.
        urlField.performScrollTo().requestFocus().assertIsFocused().performImeAction()
        composeRule.waitForIdle()
        assertEquals(0, repo.updateCalls)
        urlField.assertIsNotFocused()

        // Dirty state: IME Done triggers saveChanges(), emits Updated, and clears focus.
        urlField.performScrollTo().performTextReplacement("https://figma.com")
        composeRule.waitForIdle()
        urlField.requestFocus().assertIsFocused().performImeAction()
        composeRule.waitForIdle()

        assertEquals(1, repo.updateCalls)
        assertEquals("https://figma.com", repo.lastUpdateParams?.url)
        assertEquals("https://figma.com", viewModel.uiState.value.email?.url)
        assertFalse(viewModel.uiState.value.hasChanges)
        urlField.assertIsNotFocused()
        composeRule.onNodeWithText(string(R.string.email_detail_updated)).assertIsDisplayed()
    }

    @Test
    fun busyStateLocksInlineFieldsAndEditActions() {
        val releaseUpdate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "Original")),
        ).apply {
            beforeUpdate = { releaseUpdate.await() }
        }
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label))
            .performScrollTo()
            .performTextReplacement("Saving draft")
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_save)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_domain_label)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_url_label)).assertIsNotEnabled()
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsNotEnabled()

        releaseUpdate.complete(Unit)
        composeRule.waitForIdle()
        assertFalse(viewModel.uiState.value.hasChanges)
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label)).assertIsEnabled()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w411dp-h891dp")
    fun compactTopActionsShareRowWith48dpTargetsAndBringDetailsAboveFold() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "Original", state = EmailState.ENABLED)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val copyNode = composeRule.onNodeWithText(string(R.string.email_detail_copy_email))
        val pinNode = composeRule.onNodeWithText(string(R.string.action_pin))
        val copyBounds = copyNode.getUnclippedBoundsInRoot()
        val pinBounds = pinNode.getUnclippedBoundsInRoot()

        // Side by side in the same horizontal row.
        assertTrue("Copy and Pin should share a row", kotlin.math.abs(copyBounds.top.value - pinBounds.top.value) < 8f)
        assertTrue("Pin should sit to the right of Copy", pinBounds.left >= copyBounds.right)

        // Minimum 48dp touch target on both compact buttons.
        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val copyTouch = copyNode.fetchSemanticsNode().touchBoundsInRoot
        val pinTouch = pinNode.fetchSemanticsNode().touchBoundsInRoot
        assertTrue("Copy touch height >= 48dp", copyTouch.height >= minTouchPx - 1f)
        assertTrue("Copy touch width >= 48dp", copyTouch.width >= minTouchPx - 1f)
        assertTrue("Pin touch height >= 48dp", pinTouch.height >= minTouchPx - 1f)
        assertTrue("Pin touch width >= 48dp", pinTouch.width >= minTouchPx - 1f)

        // Details section and Note field are visible above the fold with zero scrolling.
        composeRule.onNodeWithText(string(R.string.email_detail_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label)).assertIsDisplayed()
    }

    @Test
    fun inlineErrorBannerCanBeDismissedAndRetried() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", description = "Original")))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            repo.failure = IOException("offline")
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
        assertFalse(viewModel.uiState.value.hasChanges)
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

    @Test
    fun rotateButtonShownForNonDeletedMaskAndHiddenForDeletedMask() {
        val activeRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val activeVm = createViewModel(activeRepo)
        setDetailScreen(activeVm)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun rotateButtonHiddenForDeletedMask() {
        val deletedRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val deletedVm = createViewModel(deletedRepo)
        setDetailScreen(deletedVm)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).assertDoesNotExist()
    }

    @Test
    fun rotateWithDirtyEditsPromptsDiscardBeforeOpeningSheet() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "https://example.com",
                    description = "Original",
                    url = "https://example.com/login",
                    emailPrefix = "ex_prefix",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.onDescriptionChange("Unsaved draft")
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()
        assertFalse(viewModel.uiState.value.rotation.isOpen)

        composeRule.onNodeWithText(string(R.string.discard_changes_confirm)).performClick()
        composeRule.waitForIdle()

        assertTrue(viewModel.uiState.value.rotation.isOpen)
        composeRule.onNodeWithText("ex_prefix").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_pause_now_title)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_keep_active_title)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun rotateBottomSheetConfirmsAndReportsClipboardFailureWithoutMarkingCopied() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    email = "old.1@fastmail.com",
                    forDomain = "https://news.example",
                    description = "Newsletter",
                    url = "https://news.example/sub",
                    emailPrefix = "news",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        var capturedNotice: RotationNotice? = null
        setDetailScreen(
            viewModel = viewModel,
            onRotated = { capturedNotice = it },
            onCopyEmail = { false },
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_rotate_pause_now_title)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_keep_active_title)).performScrollTo().assertIsDisplayed()

        // Confirm button in sheet is the last "Rotate mask" node (after title and detail action button).
        composeRule.onAllNodesWithText(string(R.string.email_detail_rotate_confirm)).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
        }
        composeRule.waitForIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(1, repo.updateCalls)
        assertEquals("created", capturedNotice?.newEmailId)
        assertEquals(false, capturedNotice?.copied)
    }

    @Test
    fun postRotationSnackbarShowsUndoAndRestoresOldMask() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m_old", state = EmailState.DISABLED),
                mask("m_new", state = EmailState.ENABLED),
            ),
        )
        val viewModel = createViewModel(repo, emailId = "m_new")
        val notice = RotationNotice(
            newEmailId = "m_new",
            newEmailAddress = "m_new@fastmail.com",
            oldEmailId = "m_old",
            oldPreviousState = EmailState.PENDING,
            oldMaskPaused = true,
            oldMaskPauseFailed = false,
            copied = true,
        )
        var consumed = false
        setDetailScreen(
            viewModel = viewModel,
            pendingRotationNotice = notice,
            onRotationNoticeConsumed = { consumed = true },
        )
        composeRule.waitForIdle()

        assertTrue(consumed)
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_paused_copied)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).performClick()
        composeRule.waitForIdle()

        assertEquals(1, repo.updateCalls)
        assertEquals("m_old", repo.lastUpdateId)
        assertEquals(EmailState.PENDING, repo.lastUpdateParams?.state)
    }

    @Test
    fun postRotationSnackbarDoesNotClaimCopiedWhenClipboardFailed() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m_new", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo, emailId = "m_new")
        val notice = RotationNotice(
            newEmailId = "m_new",
            newEmailAddress = "m_new@fastmail.com",
            oldEmailId = "m_old",
            oldPreviousState = EmailState.ENABLED,
            oldMaskPaused = false,
            oldMaskPauseFailed = false,
            copied = false,
        )
        setDetailScreen(viewModel = viewModel, pendingRotationNotice = notice)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_rotate_kept)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_kept_copied)).assertDoesNotExist()
    }

    @Test
    fun rotateSheetSurfacesUnknownOutcomeAndDisablesRetryOnAmbiguousCreateFailure() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            createFailure = IOException("timeout after commit")
        }
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText(string(R.string.email_detail_rotate_confirm)).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
        }
        composeRule.waitForIdle()

        assertEquals(1, repo.createCalls)
        composeRule.onNodeWithText(string(R.string.email_detail_rotate_error_unknown_outcome))
            .assertExists()
        composeRule.onNodeWithText(string(R.string.error_retry)).assertDoesNotExist()
        composeRule.onAllNodesWithText(string(R.string.email_detail_rotate_confirm)).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].assertIsNotEnabled()
        }
        composeRule.onNodeWithText(string(R.string.action_close)).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertFalse(viewModel.uiState.value.rotation.isOpen)
        assertEquals(1, repo.createCalls)
    }

    @Test
    fun rotateSheetAllowsRetryOnDefinitiveRejection() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED))).apply {
            createFailure = RateLimitedException("rateLimit")
        }
        val viewModel = createViewModel(repo)
        var capturedNotice: RotationNotice? = null
        setDetailScreen(viewModel, onRotated = { capturedNotice = it }, onCopyEmail = { true })
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onAllNodesWithText(string(R.string.email_detail_rotate_confirm)).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performScrollTo().performClick()
        }
        composeRule.waitForIdle()

        assertEquals(1, repo.createCalls)
        composeRule.onNodeWithText(string(R.string.error_rate_limit)).assertExists()

        repo.createFailure = null
        composeRule.onNodeWithText(string(R.string.error_retry)).performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(2, repo.createCalls)
        assertEquals("created", capturedNotice?.newEmailId)
    }

    @Test
    fun watchedMaskShowsPausedCaptionWhenNotificationsAreOff() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to 1000L))
        val statusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(
            status = com.fastmask.domain.repository.NotificationStatus(
                canPost = false,
                notificationsEnabled = false,
                postPermissionGranted = false,
                requiresRuntimePermission = true,
                watchChannelEnabled = true,
            ),
        )
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = repo,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = watchedRepo,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(
                initial = com.fastmask.domain.model.Session.ACCOUNT,
            ),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = statusProvider,
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.watch_detail_notifications_paused_caption))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(
            ApplicationProvider.getApplicationContext<Context>().getString(
                R.string.watch_detail_cadence_caption,
                string(R.string.watch_interval_15m_short),
            ),
        ).assertDoesNotExist()
    }

    @Test
    fun watchedMaskShowsMutedChannelCaptionWhenWatchChannelIsMuted() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository(initial = mapOf("m1" to 1000L))
        val statusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(
            status = com.fastmask.domain.repository.NotificationStatus(
                canPost = true,
                notificationsEnabled = true,
                postPermissionGranted = true,
                requiresRuntimePermission = true,
                watchChannelEnabled = false,
            ),
        )
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = repo,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = watchedRepo,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(
                initial = com.fastmask.domain.model.Session.ACCOUNT,
            ),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = statusProvider,
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.watch_detail_channel_muted_caption))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun demoModeDisablesWatchButtonAndShowsAccountRequiredCaption() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = repo,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = watchedRepo,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(
                initial = com.fastmask.domain.model.Session.DEMO,
            ),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_watch))
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithText(string(R.string.watch_detail_demo_caption))
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(0, watchedRepo.toggleCalls)
    }
}
