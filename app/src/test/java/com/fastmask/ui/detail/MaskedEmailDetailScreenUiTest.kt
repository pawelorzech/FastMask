package com.fastmask.ui.detail

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.data.api.JmapException
import com.fastmask.domain.error.RateLimitedException
import com.fastmask.domain.model.EmailState
import com.fastmask.testutil.FakeMaskedEmailRepository
import com.fastmask.testutil.FakePinnedMasksRepository
import com.fastmask.testutil.mask
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskedEmailDetailScreenUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun openMoreActionsMenu() {
        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
    }

    private fun createViewModel(
        repo: FakeMaskedEmailRepository,
        emailId: String = "m1",
        pinnedRepo: FakePinnedMasksRepository = FakePinnedMasksRepository(),
        watchedRepo: com.fastmask.testutil.FakeWatchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
        confirmDisableSetting: com.fastmask.testutil.FakeConfirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
    ) =
        MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to emailId)),
            maskedEmailRepository = repo,
            pinnedMasksRepository = pinnedRepo,
            watchedMasksRepository = watchedRepo,
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            confirmDisableSetting = confirmDisableSetting,
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(initial = com.fastmask.domain.model.Session.ACCOUNT),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )

    private fun setDetailScreen(
        viewModel: MaskedEmailDetailViewModel,
        onArchived: (String, EmailState) -> Unit = { _, _ -> },
        onPermanentlyDeleted: (String) -> Unit = {},
        onNavigateToSettings: () -> Unit = {},
        onRotated: (RotationNotice) -> Unit = {},
        pendingRotationNotice: RotationNotice? = null,
        onRotationNoticeConsumed: (RotationNotice) -> Unit = {},
        onCopyEmail: ((String) -> Boolean)? = null,
        onOpenExternalIntent: ((Intent) -> Boolean)? = null,
        isOffline: Boolean = false,
        isMutationLocked: Boolean = false,
    ) {
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailScreen(
                    onNavigateBack = {},
                    onArchived = { id, previousState, _ -> onArchived(id, previousState) },
                    onPermanentlyDeleted = onPermanentlyDeleted,
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    onNavigateToSettings = onNavigateToSettings,
                    showDemoBanner = false,
                    onRotated = onRotated,
                    pendingRotationNotice = pendingRotationNotice,
                    onRotationNoticeConsumed = onRotationNoticeConsumed,
                    onCopyEmail = onCopyEmail,
                    onOpenExternalIntent = onOpenExternalIntent,
                    isOffline = isOffline,
                    isMutationLocked = isMutationLocked,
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
            emails = listOf(mask("m1", description = "Original", forDomain = "example.com", state = EmailState.ENABLED)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val copyNode = composeRule.onNodeWithText(string(R.string.email_detail_copy_email))
        val pinNode = composeRule.onNodeWithContentDescription(string(R.string.action_pin))
        val moreActionsNode = composeRule.onNodeWithContentDescription(string(R.string.list_more_actions))
        val watchNode = composeRule.onNodeWithText(string(R.string.action_watch))
        val rotateNode = composeRule.onNodeWithText(string(R.string.action_rotate_mask))

        copyNode.assertIsDisplayed()
        pinNode.assertIsDisplayed()
        moreActionsNode.assertIsDisplayed()
        watchNode.assertIsDisplayed()
        rotateNode.assertIsDisplayed()

        // Show full screen and Share stay inside the overflow menu; Pin stays in the top bar.
        composeRule.onNodeWithText(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_share)).assertDoesNotExist()

        // Top-bar Pin and More actions sit side by side in the top bar.
        val pinBounds = pinNode.getUnclippedBoundsInRoot()
        val moreBounds = moreActionsNode.getUnclippedBoundsInRoot()
        assertTrue("Pin and More actions should share top-bar row", kotlin.math.abs(pinBounds.top.value - moreBounds.top.value) < 8f)
        assertTrue("More actions should sit to the right of Pin", moreBounds.left >= pinBounds.right)

        // Watch and Rotate mask sit side by side in the detail body.
        val watchBounds = watchNode.getUnclippedBoundsInRoot()
        val rotateBounds = rotateNode.getUnclippedBoundsInRoot()
        assertTrue("Watch and Rotate should share a row", kotlin.math.abs(watchBounds.top.value - rotateBounds.top.value) < 8f)
        assertTrue("Rotate should sit to the right of Watch", rotateBounds.left >= watchBounds.right)

        // Minimum 48dp touch target on Copy, Pin, More actions, Watch, and Rotate.
        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        val minTouchPx = 48f * density
        val copyTouch = copyNode.fetchSemanticsNode().touchBoundsInRoot
        val pinTouch = pinNode.fetchSemanticsNode().touchBoundsInRoot
        val moreTouch = moreActionsNode.fetchSemanticsNode().touchBoundsInRoot
        val watchTouch = watchNode.fetchSemanticsNode().touchBoundsInRoot
        val rotateTouch = rotateNode.fetchSemanticsNode().touchBoundsInRoot
        assertTrue("Copy touch height >= 48dp", copyTouch.height >= minTouchPx - 1f)
        assertTrue("Copy touch width >= 48dp", copyTouch.width >= minTouchPx - 1f)
        assertTrue("Pin touch height >= 48dp", pinTouch.height >= minTouchPx - 1f)
        assertTrue("Pin touch width >= 48dp", pinTouch.width >= minTouchPx - 1f)
        assertTrue("More actions touch height >= 48dp", moreTouch.height >= minTouchPx - 1f)
        assertTrue("More actions touch width >= 48dp", moreTouch.width >= minTouchPx - 1f)
        assertTrue("Watch touch height >= 48dp", watchTouch.height >= minTouchPx - 1f)
        assertTrue("Watch touch width >= 48dp", watchTouch.width >= minTouchPx - 1f)
        assertTrue("Rotate touch height >= 48dp", rotateTouch.height >= minTouchPx - 1f)
        assertTrue("Rotate touch width >= 48dp", rotateTouch.width >= minTouchPx - 1f)

        // Details section, Note, and Domain fields are visible above the fold with zero scrolling.
        composeRule.onNodeWithText(string(R.string.email_detail_edit_title)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_description_label)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_domain_label)).assertIsDisplayed()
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

        composeRule.onNodeWithContentDescription(string(R.string.action_pin))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .performClick()
        composeRule.waitForIdle()
        assertTrue("m1" in pinnedRepo.state.value)
        composeRule.onNodeWithContentDescription(string(R.string.action_unpin))
            .assertIsDisplayed()
            .assert(hasStateDescription(string(R.string.filter_pinned)))
            .performClick()
        composeRule.waitForIdle()
        assertFalse("m1" in pinnedRepo.state.value)
        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertIsDisplayed()
    }

    @Test
    fun pinButtonIsHiddenForDeletedMask() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.action_unpin)).assertDoesNotExist()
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

        openMoreActionsMenu()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.presentation_mode_phonetic)).performClick()
        // The sample address contains four occurrences of 'a'; each renders an Alfa token.
        val alfaTokens = composeRule.onAllNodesWithText("Alfa")
        alfaTokens.assertCountEquals(4)
        alfaTokens[0].assertIsDisplayed()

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

        openMoreActionsMenu()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.presentation_mode_large)).assertIsDisplayed()
    }

    @Test
    fun rotateButtonShownForNonDeletedMaskAndNotDuplicatedInOverflowMenu() {
        val activeRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val activeVm = createViewModel(activeRepo)
        setDetailScreen(activeVm)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_watch)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().assertIsDisplayed()

        // Overflow menu keeps only Show full screen and Share (no duplicate Watch or Rotate items).
        openMoreActionsMenu()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_share)).assertIsDisplayed()
        composeRule.onAllNodesWithText(string(R.string.action_rotate_mask)).assertCountEquals(1)
        composeRule.onAllNodesWithText(string(R.string.action_watch)).assertCountEquals(1)
    }

    @Test
    fun rotateButtonHiddenForDeletedMask() {
        val deletedRepo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.DELETED)))
        val deletedVm = createViewModel(deletedRepo)
        setDetailScreen(deletedVm)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_watch)).assertDoesNotExist()

        openMoreActionsMenu()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_share)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_watch)).assertDoesNotExist()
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
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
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
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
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
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(),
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

    @Test
    fun overflowMenuRemainsClosedUntilExpandedAndDismissesAfterAction() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val shareLabel = string(R.string.action_share)
        composeRule.onNodeWithText(shareLabel).assertDoesNotExist()

        openMoreActionsMenu()
        composeRule.onNodeWithText(shareLabel).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(shareLabel).assertDoesNotExist()

        openMoreActionsMenu()
        composeRule.onNodeWithText(shareLabel).assertIsDisplayed()
    }

    @Test
    fun heroSiteDomainOpensResolvedUrlViaExternalIntentWhenValid() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "https://figma.com",
                    url = "https://www.figma.com/login",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val heroLink = composeRule.onNodeWithContentDescription(
            ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.email_detail_open_site_cd, "figma.com"),
        )
        heroLink.assertIsDisplayed().assertHasClickAction().performClick()
        composeRule.waitForIdle()

        val started = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals("https://www.figma.com/login", started?.dataString)
    }

    @Test
    fun heroSiteDomainLabelsAndAnnouncesDestinationHostWhenUrlHostDiffersFromDomain() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "https://bank.example",
                    url = "https://WWW.Other.Example/login",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.onNodeWithContentDescription(
            context.getString(R.string.email_detail_open_site_cd, "bank.example"),
        ).assertDoesNotExist()
        composeRule.onNodeWithText("other.example").assertIsDisplayed()

        val heroLink = composeRule.onNodeWithContentDescription(
            context.getString(R.string.email_detail_open_site_cd, "other.example"),
        )
        heroLink.assertIsDisplayed().assertHasClickAction().performClick()
        composeRule.waitForIdle()

        val started = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals("https://WWW.Other.Example/login", started?.dataString)
    }

    @Test
    fun heroSiteDomainFallsBackToDomainHostWhenUrlIsInvalid() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "https://bank.example",
                    url = "javascript:alert(1)",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        val heroLink = composeRule.onNodeWithContentDescription(
            ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.email_detail_open_site_cd, "bank.example"),
        )
        heroLink.assertIsDisplayed().assertHasClickAction().performClick()
        composeRule.waitForIdle()

        val started = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, started?.action)
        assertEquals("https://bank.example", started?.dataString)
    }

    @Test
    fun heroSiteDomainIsNonClickableWhenAbsentOrInvalid() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "javascript:alert(1)",
                    url = "file:///etc/passwd",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        // Both Hero and MaskDomainField display the raw string; the first node is Hero's static Text.
        val heroNodes = composeRule.onAllNodesWithText("javascript:alert(1)")
        heroNodes[0].assertIsDisplayed().assertHasNoClickAction()
        assertNull(shadowOf(composeRule.activity).nextStartedActivity)
    }

    @Test
    fun heroSiteDomainIsNonClickableWhenAbsent() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = null,
                    url = null,
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_no_domain))
            .assertIsDisplayed()
            .assertHasNoClickAction()
    }

    @Test
    fun editFieldsShowTrailingOpenSiteButtonsOnlyForValidWebTargets() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "figma.com",
                    url = "https://www.figma.com/settings",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        val launched = mutableListOf<Intent>()
        setDetailScreen(viewModel, onOpenExternalIntent = { launched += it; true })
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_open_domain))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_open_url))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, launched.size)
        assertEquals(Intent.ACTION_VIEW, launched[0].action)
        assertEquals("https://figma.com", launched[0].dataString)
        assertEquals(Intent.ACTION_VIEW, launched[1].action)
        assertEquals("https://www.figma.com/settings", launched[1].dataString)

        // Replace with invalid/unsafe values -> trailing launch icons disappear.
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_domain_label))
            .performScrollTo()
            .performTextReplacement("javascript:alert(1)")
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_url_label))
            .performScrollTo()
            .performTextReplacement("https://user:pass@example.com")
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.email_detail_open_domain)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.email_detail_open_url)).assertDoesNotExist()
    }

    @Test
    fun shareButtonLaunchesTextPlainChooserWithEmailAddressOnly() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    email = "share.me@fastmail.com",
                    description = "Private secret note",
                    forDomain = "https://bank.example",
                    url = "https://bank.example/account",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        openMoreActionsMenu()
        composeRule.onNodeWithText(string(R.string.action_share))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        val chooser = shadowOf(composeRule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser?.action)
        @Suppress("DEPRECATION")
        val target = chooser?.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_SEND, target?.action)
        assertEquals("text/plain", target?.type)
        assertEquals("share.me@fastmail.com", target?.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(target?.getStringExtra(Intent.EXTRA_SUBJECT))
    }

    @Test
    fun postRotationKeepActiveSnackbarOffersOpenSiteActionAndLaunchesSite() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m_new",
                    forDomain = "https://example.com",
                    url = "https://example.com/security",
                    state = EmailState.ENABLED,
                ),
            ),
        )
        val viewModel = createViewModel(repo, emailId = "m_new")
        val notice = RotationNotice(
            newEmailId = "m_new",
            newEmailAddress = "m_new@fastmail.com",
            oldEmailId = "m_old",
            oldPreviousState = EmailState.ENABLED,
            oldMaskPaused = false,
            oldMaskPauseFailed = false,
            copied = true,
        )
        val launched = mutableListOf<Intent>()
        setDetailScreen(
            viewModel = viewModel,
            pendingRotationNotice = notice,
            onOpenExternalIntent = { launched += it; true },
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_rotate_kept_copied)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_open_site)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, launched.size)
        assertEquals(Intent.ACTION_VIEW, launched[0].action)
        assertEquals("https://example.com/security", launched[0].dataString)
    }

    @Test
    fun postRotationAlreadyDisabledOldMaskSnackbarOffersOpenSiteAction() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m_new",
                    forDomain = "example.com",
                    state = EmailState.ENABLED,
                ),
            ),
        )
        val viewModel = createViewModel(repo, emailId = "m_new")
        val notice = RotationNotice(
            newEmailId = "m_new",
            newEmailAddress = "m_new@fastmail.com",
            oldEmailId = "m_old",
            oldPreviousState = EmailState.DISABLED,
            oldMaskPaused = true,
            oldMaskPauseFailed = false,
            copied = true,
        )
        val launched = mutableListOf<Intent>()
        setDetailScreen(
            viewModel = viewModel,
            pendingRotationNotice = notice,
            onOpenExternalIntent = { launched += it; true },
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_rotate_paused_copied)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.list_undo)).assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.email_detail_open_site)).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, launched.size)
        assertEquals("https://example.com", launched[0].dataString)
    }

    @Test
    fun failedExternalIntentShowsNoAppForLinkSnackbarWithoutCrashing() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    forDomain = "https://example.com",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel, onOpenExternalIntent = { false })
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(
            ApplicationProvider.getApplicationContext<Context>()
                .getString(R.string.email_detail_open_site_cd, "example.com"),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.error_no_app_for_link)).assertIsDisplayed()
    }

    @Test
    fun rotateSheetBlocksCancelWhileRotatingRetainsContentDuringExitAndAnimatesError() {
        val email = mask("m1", email = "rotate.me@fastmail.com", forDomain = "https://example.com")
        var visible by mutableStateOf(true)
        var rotationState by mutableStateOf(
            RotateMaskUiState(
                isOpen = true,
                isRotating = true,
            ),
        )
        var dismissCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                RotateMaskBottomSheet(
                    visible = visible,
                    email = if (visible) email else null,
                    rotationState = rotationState,
                    onSelectMode = {},
                    onConfirm = {},
                    onDismiss = {
                        dismissCalls++
                        visible = false
                    },
                    onDismissError = {
                        rotationState = rotationState.copy(error = null)
                    },
                    onReauthenticate = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("rotate.me@fastmail.com").assertIsDisplayed()

        // While rotating, Cancel is disabled and cannot dismiss.
        composeRule.onNodeWithText(string(R.string.action_cancel)).assertIsNotEnabled()
        assertEquals(0, dismissCalls)

        // Show error then dismiss it via AnimatedVisibility.
        composeRule.runOnIdle {
            rotationState = rotationState.copy(
                isRotating = false,
                error = UiError(R.string.error_rate_limit, UiErrorAction.RETRY),
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.error_rate_limit)).assertExists()

        composeRule.runOnIdle {
            rotationState = rotationState.copy(error = null)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.error_rate_limit)).assertDoesNotExist()

        // Completing rotation sets visible=false and email=null; sheet retains content while sliding out.
        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                rotationState = rotationState.copy(isOpen = false, isRotating = false)
                visible = false
            }
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithText("rotate.me@fastmail.com").assertExists()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithText("rotate.me@fastmail.com").assertDoesNotExist()
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun rotateSheetPausedCancelThenStaleConfirmDoesNotCreateMask() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask(
                    id = "m1",
                    email = "old.1@fastmail.com",
                    forDomain = "https://news.example",
                    description = "Newsletter",
                ),
            ),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel = viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.rotation.isOpen)
        composeRule.onNodeWithText(string(R.string.action_cancel)).performScrollTo()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-hide animation: sheet is still mounted, but Confirm is disabled and ignores stale taps.
            composeRule.onAllNodesWithText(string(R.string.email_detail_rotate_confirm)).let { nodes ->
                val confirmButton = nodes[nodes.fetchSemanticsNodes().lastIndex]
                confirmButton.assertIsNotEnabled()
                confirmButton.performClick()
            }
            composeRule.mainClock.advanceTimeByFrame()

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            assertFalse(viewModel.uiState.value.rotation.isOpen)
            assertEquals(0, repo.createCalls)
            assertEquals(0, repo.updateCalls)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun deletePermanentlyShowsConfirmDialogAndInvokesDestroyOnConfirm() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.PENDING, lastMessageAt = null)),
        )
        val viewModel = createViewModel(repo)
        var deletedId: String? = null
        setDetailScreen(viewModel, onPermanentlyDeleted = { deletedId = it })
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()

        // Confirmation dialog appears; dismissing keeps the mask.
        composeRule.onNodeWithText(string(R.string.email_detail_destroy_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_cancel)).performClick()
        composeRule.waitForIdle()
        assertEquals(0, repo.destroyCalls)

        // Confirming destroys permanently and invokes onPermanentlyDeleted.
        composeRule.onNodeWithTag("detail_delete_permanently").performScrollTo().performClick()
        composeRule.onNode(
            hasText(string(R.string.email_detail_destroy_confirm)) and hasAnyAncestor(isDialog()),
        ).performClick()
        composeRule.waitForIdle()

        assertEquals(1, repo.destroyCalls)
        assertEquals("m1", deletedId)
    }

    @Test
    fun deletePermanentlyVisibilityAndDisabledStatesRespectMailReceivedOfflineAndLock() {
        // Active mask with received mail hides Delete permanently (Archive remains primary) and both captions.
        val receivedActiveRepo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, lastMessageAt = Instant.parse("2026-06-01T00:00:00Z"))),
        )
        setDetailScreen(createViewModel(receivedActiveRepo))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_permanently").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_offline_caption").assertDoesNotExist()
    }

    @Test
    fun deletePermanentlyIsHiddenWithCaptionForArchivedMaskWithMail() {
        val archivedWithMailRepo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED, lastMessageAt = Instant.parse("2026-06-01T00:00:00Z"))),
        )
        setDetailScreen(createViewModel(archivedWithMailRepo))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_permanently").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_offline_caption").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasText(string(R.string.email_detail_destroy_archived_has_mail_caption)))
    }

    @Test
    fun deletePermanentlyIsDisabledWithPoliteOfflineCaptionWhenOffline() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, lastMessageAt = null)),
        )
        setDetailScreen(createViewModel(repo), isOffline = true, isMutationLocked = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_delete_offline_caption")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasText(string(R.string.email_detail_destroy_offline_caption)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption").assertDoesNotExist()
        // Neighboring controls remain enabled so inline error retry flows stay intact.
        composeRule.onNodeWithText(string(R.string.email_detail_delete)).performScrollTo().assertIsEnabled()
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().assertIsEnabled()
    }

    @Test
    fun deletePermanentlyIsEnabledOnlineWithNoCaptionsAndDisabledWhenMutationLocked() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.PENDING, lastMessageAt = null)),
        )
        val viewModel = createViewModel(repo)
        var locked by mutableStateOf(false)
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailScreen(
                    onNavigateBack = {},
                    onArchived = { _, _, _ -> },
                    onPermanentlyDeleted = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    showDemoBanner = false,
                    viewModel = viewModel,
                    isOffline = false,
                    isMutationLocked = locked,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithTag("detail_delete_offline_caption").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption").assertDoesNotExist()

        locked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("detail_delete_permanently")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithTag("detail_delete_offline_caption").assertDoesNotExist()
    }

    @Test
    fun archivingAndRestoringMaskAnimatesStateDependentControls() {
        val receivedMailAt = Instant.parse("2026-06-01T00:00:00Z")
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.DELETED, lastMessageAt = receivedMailAt)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        // Archived with mail: Pin, Rotate, Watch, and Delete permanently are hidden; archived caption is shown.
        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_permanently").assertDoesNotExist()
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption")
            .performScrollTo()
            .assertIsDisplayed()

        // Restoring the mask brings back Pin, Rotate, Watch, and hides the archived caption.
        composeRule.onNodeWithText(string(R.string.email_detail_enable)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertIsDisplayed()
        composeRule.onNodeWithTag("detail_delete_archived_has_mail_caption").assertDoesNotExist()
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.action_watch)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun deletePermanentlyServerRejectionShowsInlineArchiveFallbackAction() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", state = EmailState.ENABLED, lastMessageAt = null)),
        ).apply {
            destroyFailure = JmapException("forbidden", "Mask has received mail")
        }
        val viewModel = createViewModel(repo)
        var archivedId: String? = null
        setDetailScreen(viewModel, onArchived = { id, _ -> archivedId = id })
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("detail_delete_permanently").performScrollTo().performClick()
        composeRule.onNode(
            hasText(string(R.string.email_detail_destroy_confirm)) and hasAnyAncestor(isDialog()),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_error_destroy_has_mail))
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_delete_confirm))
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(1, repo.archiveCalls)
        assertEquals("m1", archivedId)
    }

    @Test
    fun exitingPinWatchRotateActionsAreDisabledAndPreserveDirtyEditsWhenDeleted() {
        val pinnedRepo = FakePinnedMasksRepository()
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "Original", state = EmailState.ENABLED)),
        )
        val viewModel = createViewModel(repo, pinnedRepo = pinnedRepo, watchedRepo = watchedRepo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.onDescriptionChange("Unsaved draft")
        }
        composeRule.waitForIdle()
        assertTrue(viewModel.uiState.value.hasChanges)

        // Ensure actions are initially mounted and enabled before pausing the clock.
        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertIsEnabled()
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().assertIsEnabled()
        composeRule.onNodeWithText(string(R.string.action_watch)).performScrollTo().assertIsEnabled()

        try {
            composeRule.mainClock.autoAdvance = false
            composeRule.runOnIdle {
                repo.emails = listOf(mask("m1", description = "Original", state = EmailState.DELETED))
                viewModel.loadEmail(resetEdits = false)
            }
            composeRule.mainClock.advanceTimeByFrame()

            // Mid-exit animation: Pin, Watch, and Rotate are still in the tree, but immediately disabled and ignore taps.
            val pinNode = composeRule.onNodeWithContentDescription(string(R.string.action_pin))
            pinNode.assertExists().assertIsNotEnabled()
            pinNode.performClick()

            val watchNode = composeRule.onNodeWithText(string(R.string.action_watch))
            watchNode.assertExists().assertIsNotEnabled()
            watchNode.performClick()

            val rotateNode = composeRule.onNodeWithText(string(R.string.action_rotate_mask))
            rotateNode.assertExists().assertIsNotEnabled()
            rotateNode.performClick()

            composeRule.mainClock.advanceTimeByFrame()

            composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
            assertFalse("m1" in pinnedRepo.state.value)
            assertEquals(0, watchedRepo.toggleCalls)
            assertFalse(viewModel.uiState.value.rotation.isOpen)
            assertTrue(viewModel.uiState.value.hasChanges)
            assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

            composeRule.mainClock.autoAdvance = true
            composeRule.waitForIdle()

            composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertDoesNotExist()
            composeRule.onNodeWithText(string(R.string.action_watch)).assertDoesNotExist()
            composeRule.onNodeWithText(string(R.string.action_rotate_mask)).assertDoesNotExist()
            composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
            assertTrue(viewModel.uiState.value.hasChanges)
            assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun staleRotateDiscardConfirmationDismissesWhenMaskIsArchived() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(mask("m1", description = "Original", state = EmailState.ENABLED)),
        )
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            viewModel.onDescriptionChange("Unsaved draft")
        }
        composeRule.waitForIdle()

        // Open the rotate discard confirmation while the mask is active with dirty edits.
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()

        // Archiving the mask (Deleted event) dismisses the stale rotate confirmation without losing dirty edits.
        composeRule.runOnIdle {
            viewModel.delete()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertFalse(viewModel.uiState.value.rotation.isOpen)
        assertTrue(viewModel.uiState.value.hasChanges)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Re-open and transition the mask state to DELETED: stale rotate confirmation is dismissed and stays dismissed on restore.
        composeRule.onNodeWithText(string(R.string.action_rotate_mask)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertIsDisplayed()

        composeRule.runOnIdle {
            repo.emails = listOf(mask("m1", description = "Original", state = EmailState.DELETED))
            viewModel.loadEmail(resetEdits = false)
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
        assertFalse(viewModel.uiState.value.rotation.isOpen)
        assertTrue(viewModel.uiState.value.hasChanges)
        assertEquals("Unsaved draft", viewModel.uiState.value.editedDescription)

        // Restoring later must not resurrect the stale rotate confirmation.
        composeRule.runOnIdle {
            repo.emails = listOf(mask("m1", description = "Original", state = EmailState.ENABLED))
            viewModel.loadEmail(resetEdits = false)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.discard_changes_title)).assertDoesNotExist()
    }

    @Test
    fun topBarHidesMaskActionsDuringLoadingAndErrorStates() {
        val gate = CompletableDeferred<Unit>()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1"))).apply {
            beforeGetSingle = { gate.await() }
        }
        val viewModel = createViewModel(repo)
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        // Loading state: no Pin or More actions in top bar.
        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()

        // Error state: still no Pin or More actions in top bar.
        repo.failure = IOException("network error")
        gate.complete(Unit)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(string(R.string.action_pin)).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
    }

    @Test
    fun watchBodyButtonTogglesBetweenWatchAndStopWatchingAndCaptionOpensSettings() {
        val watchedRepo = com.fastmask.testutil.FakeWatchedMasksRepository()
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(repo, watchedRepo = watchedRepo)
        var settingsOpened = false
        setDetailScreen(viewModel, onNavigateToSettings = { settingsOpened = true })
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.action_watch))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .performClick()
        composeRule.waitForIdle()

        assertTrue(viewModel.uiState.value.isWatched)
        assertEquals(1, watchedRepo.toggleCalls)
        val cadenceCaption = ApplicationProvider.getApplicationContext<Context>().getString(
            R.string.watch_detail_cadence_caption,
            string(R.string.watch_interval_15m_short),
        )
        composeRule.onNodeWithText(cadenceCaption).performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(settingsOpened)

        composeRule.onNodeWithText(string(R.string.action_stop_watching))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasStateDescription(string(R.string.filter_watched)))
            .performClick()
        composeRule.waitForIdle()

        assertFalse(viewModel.uiState.value.isWatched)
        assertEquals(2, watchedRepo.toggleCalls)
        composeRule.onNodeWithText(cadenceCaption).assertDoesNotExist()
    }

    @Test
    fun tappingOffDisablesImmediatelyWhenConfirmPreferenceIsOff() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(
            repo,
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = false),
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }

    @Test
    fun tappingOffOpensConfirmationDialogWhenPreferenceIsOnAndRespectsCancelAndConfirm() {
        val repo = FakeMaskedEmailRepository(emails = listOf(mask("m1", state = EmailState.ENABLED)))
        val viewModel = createViewModel(
            repo,
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_message)).assertIsDisplayed()
        assertEquals(0, repo.updateCalls)

        // Cancelling keeps the mask active.
        composeRule.onNode(
            hasAnyAncestor(isDialog()) and hasText(string(R.string.action_cancel)),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(0, repo.updateCalls)
        assertEquals(EmailState.ENABLED, viewModel.uiState.value.email?.state)

        // Re-opening and confirming disables the mask.
        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasAnyAncestor(isDialog()) and hasText(string(R.string.email_detail_disable_confirm)),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }

    @Test
    fun confirmDisableDialogDismissesWhenSwitchingMasksOrGoingOffline() {
        val repo = FakeMaskedEmailRepository(
            emails = listOf(
                mask("m1", state = EmailState.ENABLED),
                mask("m2", state = EmailState.ENABLED),
            ),
        )
        val viewModel = createViewModel(
            repo,
            emailId = "m1",
            confirmDisableSetting = com.fastmask.testutil.FakeConfirmDisableSetting(initial = true),
        )
        var offline by mutableStateOf(false)
        composeRule.setContent {
            FastMaskTheme {
                MaskedEmailDetailScreen(
                    onNavigateBack = {},
                    onArchived = { _, _, _ -> },
                    onPermanentlyDeleted = {},
                    onSignInFromBanner = {},
                    onReauthenticate = {},
                    onNavigateToSettings = {},
                    showDemoBanner = false,
                    isOffline = offline,
                    viewModel = viewModel,
                )
            }
        }
        composeRule.waitForIdle()

        // Open dialog for m1, then switch to m2: dialog must dismiss without disabling either mask.
        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertIsDisplayed()

        composeRule.runOnIdle { viewModel.openEmail("m2") }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(0, repo.updateCalls)

        // Open dialog for m2, then go offline: dialog must dismiss.
        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertIsDisplayed()

        composeRule.runOnIdle { offline = true }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(0, repo.updateCalls)
    }

    @Test
    fun cachedActiveMaskWithStalledPreferenceFlowPromptsSafelyBeforeEmittingTrue() {
        val activeMask = mask("m1", state = EmailState.ENABLED)
        val repo = FakeMaskedEmailRepository(emails = listOf(activeMask)).apply {
            peeked = activeMask
        }
        val stalledFlow = kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(replay = 1, extraBufferCapacity = 1)
        val stalledSetting = object : com.fastmask.domain.repository.ConfirmDisableSetting {
            override val confirmBeforeDisable: kotlinx.coroutines.flow.Flow<Boolean> = stalledFlow
            override suspend fun setConfirmBeforeDisable(confirm: Boolean) = Unit
        }
        val viewModel = MaskedEmailDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf("emailId" to "m1")),
            maskedEmailRepository = repo,
            pinnedMasksRepository = FakePinnedMasksRepository(),
            watchedMasksRepository = com.fastmask.testutil.FakeWatchedMasksRepository(),
            watchSettings = com.fastmask.testutil.FakeWatchSettings(),
            confirmDisableSetting = stalledSetting,
            sessionRepository = com.fastmask.testutil.FakeSessionRepository(
                initial = com.fastmask.domain.model.Session.ACCOUNT,
            ),
            notificationPromptSetting = com.fastmask.testutil.FakeNotificationPromptSetting(),
            notificationStatusProvider = com.fastmask.testutil.FakeNotificationStatusProvider(),
        )
        setDetailScreen(viewModel)
        composeRule.waitForIdle()

        assertNull(viewModel.uiState.value.confirmBeforeDisable)

        // Tapping Off while preference is still unknown must prompt safely instead of disabling.
        composeRule.onNodeWithText(string(R.string.state_disabled)).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertIsDisplayed()
        assertEquals(0, repo.updateCalls)

        // Emit true on the stalled preference flow; dialog remains open and mask stays active.
        composeRule.runOnIdle { assertTrue(stalledFlow.tryEmit(true)) }
        composeRule.waitForIdle()

        assertEquals(true, viewModel.uiState.value.confirmBeforeDisable)
        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertIsDisplayed()
        assertEquals(0, repo.updateCalls)

        // Confirming in the dialog disables the mask.
        composeRule.onNode(
            hasAnyAncestor(isDialog()) and hasText(string(R.string.email_detail_disable_confirm)),
        ).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(string(R.string.email_detail_disable_dialog_title)).assertDoesNotExist()
        assertEquals(1, repo.updateCalls)
        assertEquals(EmailState.DISABLED, repo.lastUpdateParams?.state)
    }
}
