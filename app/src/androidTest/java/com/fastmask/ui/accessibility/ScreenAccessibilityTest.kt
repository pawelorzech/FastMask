package com.fastmask.ui.accessibility

import android.content.Context
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskSort
import com.fastmask.testutil.hasRole
import com.fastmask.testutil.isHeadingNode
import com.fastmask.testutil.isPoliteBusyIndicator
import com.fastmask.testutil.isPoliteLiveRegion
import com.fastmask.testutil.isSelectableGroup
import com.fastmask.testutil.mask
import com.fastmask.testutil.string
import com.fastmask.ui.auth.LoginContent
import com.fastmask.ui.auth.LoginError
import com.fastmask.ui.auth.LoginUiState
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.components.EnabledDisabledToggle
import com.fastmask.ui.create.CreateMaskedEmailContent
import com.fastmask.ui.create.CreateMaskedEmailUiState
import com.fastmask.ui.detail.Hero
import com.fastmask.ui.detail.MaskedEmailDetailContent
import com.fastmask.ui.detail.MaskedEmailDetailUiState
import com.fastmask.ui.list.BulkActionBar
import com.fastmask.ui.list.MaskedEmailListContent
import com.fastmask.ui.list.MaskedEmailListUiState
import com.fastmask.ui.list.SortMasksSheetContent
import com.fastmask.ui.lock.LockContent
import com.fastmask.ui.settings.ColorSwatchRow
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.welcome.WelcomeContent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The accessibility promises of whole screens, checked on the real composables rather
 * than on their source text: every screen title is a heading, the two option groups are
 * selectable groups, and every state that changes under the user's finger has a polite
 * announcement path.
 *
 * Replaces the source-grep `AccessibilitySemanticsWiringTest` (unit). The modifier wrappers
 * (`screenHeading`, `politeLiveRegion`) are exercised here through the screens that use them.
 */
@RunWith(AndroidJUnit4::class)
class ScreenAccessibilityTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    // --- screen titles are headings ------------------------------------------------

    @Test
    fun loginTitleIsAHeading() {
        compose.setContent { FastMaskTheme { loginContent(LoginUiState()) } }

        compose.onAllNodes(isHeadingNode and hasText(string(R.string.login_hero_accent), substring = true))
            .onFirst().assertExists()
    }

    @Test
    fun welcomeTitleIsAHeading() {
        compose.setContent {
            FastMaskTheme {
                WelcomeContent(isLoading = false, errorRes = null, onSignIn = {}, onEnterDemo = {})
            }
        }

        compose.onAllNodes(isHeadingNode and hasText(string(R.string.app_name))).onFirst().assertExists()
    }

    @Test
    fun detailHeroAddressIsAHeading() {
        val address = "hero.title@example.com"
        compose.setContent { FastMaskTheme { Hero(mask(address)) } }

        compose.onAllNodes(isHeadingNode and hasText(address)).onFirst().assertExists()
    }

    @Test
    fun lockTitleIsAHeading() {
        compose.setContent {
            FastMaskTheme { LockContent(onUnlockClick = {}, promptActive = false, unlocked = false) }
        }

        compose.onAllNodes(isHeadingNode and hasText(string(R.string.app_name))).onFirst().assertExists()
    }

    // --- option groups are selectable groups ---------------------------------------

    @Test
    fun enabledDisabledToggleIsOneSelectableGroupOfBothOptions() {
        compose.setContent {
            FastMaskTheme {
                EnabledDisabledToggle(activeSelected = true, onEnable = {}, onDisable = {})
            }
        }

        compose.onAllNodes(
            isSelectableGroup and
                hasAnyDescendant(hasText(string(R.string.state_enabled))) and
                hasAnyDescendant(hasText(string(R.string.state_disabled))),
        ).onFirst().assertExists()
    }

    @Test
    fun colourSwatchesAreASelectableGroup() {
        compose.setContent {
            FastMaskTheme {
                ColorSwatchRow(selected = Accent.DYNAMIC, isPro = true, onSelect = {}, onLockedTap = {})
            }
        }

        compose.onAllNodes(isSelectableGroup).onFirst().assertExists()
    }

    // --- dynamic state has a polite announcement path ------------------------------

    @Test
    fun loginWarningIsAnnouncedPolitely() {
        val warning = string(R.string.login_token_warning_shape)
        compose.setContent {
            FastMaskTheme {
                loginContent(LoginUiState(token = "not-a-token", warningRes = R.string.login_token_warning_shape))
            }
        }

        compose.onAllNodes(hasText(warning) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
    }

    @Test
    fun loginFieldErrorIsAnnouncedPolitely() {
        val error = string(R.string.error_auth)
        compose.setContent {
            FastMaskTheme { loginContent(LoginUiState(token = "x", error = LoginError.Message(R.string.error_auth))) }
        }

        compose.onAllNodes(hasText(error) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
    }

    @Test
    fun loginBrowserFailureHintIsAnnouncedPolitely() {
        val hint = string(R.string.login_open_browser_failed)
        compose.setContent {
            FastMaskTheme { loginContent(LoginUiState(), settingsOpenFailed = true, initiallyExpanded = true) }
        }

        compose.onAllNodes(hasText(hint) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
    }

    @Test
    fun listLoadingStateIsAnnouncedPolitely() {
        compose.setContent {
            FastMaskTheme { listContent(MaskedEmailListUiState(isLoading = true)) }
        }

        compose.onAllNodes(
            hasContentDescription(string(R.string.state_working)) and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    fun listErrorStateIsAnnouncedPolitely() {
        compose.setContent {
            FastMaskTheme {
                listContent(
                    MaskedEmailListUiState(error = UiError(R.string.error_network, UiErrorAction.RETRY)),
                )
            }
        }

        compose.onAllNodes(
            hasAnyDescendant(hasText(string(R.string.error_network))) and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    @Test
    fun searchResultCountShowsFilteredOverTotalAndIsAnnouncedPolitely() {
        val emails = listOf(
            mask("alpha.one@example.com"),
            mask("beta.two@example.com").copy(id = "2"),
            mask("gamma.three@example.com").copy(id = "3"),
        )
        // One of the three matches the query: the text must read "1/3", not "3/3" or "1/1".
        val expected = context.getString(R.string.email_list_result_count, 1, 3)
        compose.setContent {
            FastMaskTheme {
                listContent(MaskedEmailListUiState(emails = emails, appliedSearchQuery = "alpha"))
            }
        }

        compose.onAllNodes(hasText(expected) and isPoliteLiveRegion, useUnmergedTree = true)
            .onFirst().assertExists()
    }

    // --- expandable controls announce expanded / collapsed state -------------------

    @Test
    fun createMoreOptionsToggleAnnouncesCollapsedAndExpandedState() {
        compose.setContent {
            FastMaskTheme {
                CreateMaskedEmailContent(
                    uiState = CreateMaskedEmailUiState(),
                    banner = {},
                    onClose = {},
                    onPrefixChange = {},
                    onDomainChange = {},
                    onDescriptionChange = {},
                    onUrlChange = {},
                    onStateChange = {},
                    onCreate = {},
                    onReauthenticate = {},
                )
            }
        }

        val toggle = compose.onNodeWithTag("more_options_toggle")
        toggle.performScrollTo()
            .assert(hasStateDescription(string(R.string.state_collapsed)))
            .performClick()
        toggle.assert(hasStateDescription(string(R.string.state_expanded)))
    }

    @Test
    fun loginHowToCardAnnouncesCollapsedAndExpandedState() {
        compose.setContent { FastMaskTheme { loginContent(LoginUiState(), initiallyExpanded = false) } }

        val header = compose.onNodeWithText(string(R.string.login_instructions_title))
        header.performScrollTo()
            .assert(hasStateDescription(string(R.string.state_collapsed)))
            .performClick()
        header.assert(hasStateDescription(string(R.string.state_expanded)))
    }

    // --- sort sheet title is a heading --------------------------------------------

    @Test
    fun sortMasksSheetTitleIsAHeading() {
        compose.setContent {
            FastMaskTheme {
                SortMasksSheetContent(
                    sort = MaskSort.DEFAULT,
                    onSelectField = {},
                    onSelectDirection = {},
                )
            }
        }

        compose.onAllNodes(isHeadingNode and hasText(string(R.string.list_sort_title)))
            .onFirst().assertExists()
    }

    // --- pin button announces politely without swapping button node ---------------

    @Test
    fun pinButtonAnnouncesPolitelyAndKeepsStableButtonNode() {
        val email = mask("pin.test@example.com", state = EmailState.ENABLED)
        compose.setContent {
            FastMaskTheme {
                var pinned by remember { mutableStateOf(false) }
                MaskedEmailDetailContent(
                    uiState = MaskedEmailDetailUiState(
                        email = email,
                        isPinned = pinned,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    banner = {},
                    onBack = {},
                    onRetry = {},
                    onDismissError = {},
                    onReauthenticate = {},
                    onDescriptionChange = {},
                    onForDomainChange = {},
                    onUrlChange = {},
                    onEnable = {},
                    onDisable = {},
                    onSaveChanges = {},
                    onCancelEdits = {},
                    onCopyEmail = { true },
                    onArchiveClick = {},
                    onTogglePin = { pinned = !pinned },
                )
            }
        }

        val pinLabel = string(R.string.action_pin)
        val unpinLabel = string(R.string.action_unpin)
        val pinnedStateLabel = string(R.string.filter_pinned)

        val initialButton = compose.onNode(hasContentDescription(pinLabel) and isPoliteLiveRegion)
        initialButton.assertExists()
        val initialButtonId = initialButton.fetchSemanticsNode().id

        compose.onNodeWithContentDescription(pinLabel).performClick()

        val updatedButton = compose.onNode(
            hasContentDescription(unpinLabel) and
                isPoliteLiveRegion and
                hasStateDescription(pinnedStateLabel),
        )
        updatedButton.assertExists()
        val updatedButtonId = updatedButton.fetchSemanticsNode().id
        assertEquals(initialButtonId, updatedButtonId)
    }

    // --- bulk action bar announces progress and offline hint politely -------------

    @Test
    fun bulkActionBarAnnouncesBusyAndOfflineHintPolitely() {
        compose.setContent {
            FastMaskTheme {
                BulkActionBar(
                    hasSelection = true,
                    canPin = true,
                    canUnpin = false,
                    canEnable = true,
                    canDisable = true,
                    canArchive = true,
                    isUpdating = true,
                    isOffline = true,
                    onPin = {},
                    onUnpin = {},
                    onEnable = {},
                    onDisable = {},
                    onArchive = {},
                )
            }
        }

        compose.onAllNodes(
            isPoliteBusyIndicator(string(R.string.state_working)),
            useUnmergedTree = true,
        ).onFirst().assertExists()
        compose.onAllNodes(
            hasTestTag("bulk_offline_hint") and isPoliteLiveRegion,
            useUnmergedTree = true,
        ).onFirst().assertExists()
    }

    // --- mask rows in selection mode expose checkbox semantics without duplicates -

    @Test
    fun maskRowSelectionModeExposesCheckboxRoleAndToggleableStateWithoutDuplicates() {
        val checkedPinnedMask = mask("alpha.checked@example.com").copy(id = "1")
        val uncheckedMask = mask("beta.unchecked@example.com").copy(id = "2")
        compose.setContent {
            FastMaskTheme {
                listContent(
                    MaskedEmailListUiState(
                        emails = listOf(checkedPinnedMask, uncheckedMask),
                        isSelectionMode = true,
                        selectedIds = setOf("1"),
                        pinnedIds = setOf("1"),
                    ),
                )
            }
        }

        val pinnedActiveText = "${string(R.string.filter_pinned)}, ${string(R.string.state_enabled)}"
        val activeText = string(R.string.state_enabled)

        compose.onNodeWithText(checkedPinnedMask.email)
            .assert(hasRole(Role.Checkbox) and isOn() and hasText(pinnedActiveText))
        compose.onNodeWithText(uncheckedMask.email)
            .assert(hasRole(Role.Checkbox) and isOff() and hasText(activeText))
        compose.onAllNodes(hasRole(Role.Checkbox), useUnmergedTree = true)
            .assertCountEquals(2)
    }

    // --- helpers -------------------------------------------------------------------

    @androidx.compose.runtime.Composable
    private fun loginContent(
        state: LoginUiState,
        settingsOpenFailed: Boolean = false,
        initiallyExpanded: Boolean = false,
    ) = LoginContent(
        uiState = state,
        showToken = false,
        settingsOpenFailed = settingsOpenFailed,
        onTokenChange = {},
        onToggleShowToken = {},
        onPaste = {},
        onLogin = {},
        onOpenTokenSettings = {},
        onEnterDemo = {},
        onBack = {},
        initiallyExpanded = initiallyExpanded,
    )

    @androidx.compose.runtime.Composable
    private fun listContent(state: MaskedEmailListUiState) = MaskedEmailListContent(
        uiState = state,
    )
}
