package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.RowTapAction
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MaskRowActionsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun mask(
        email: String,
        note: String? = null,
        state: EmailState = EmailState.ENABLED,
    ): MaskedEmail {
        val now = Instant.now()
        return MaskedEmail(
            id = "1",
            email = email,
            state = state,
            forDomain = null,
            description = note,
            createdBy = null,
            url = null,
            emailPrefix = null,
            createdAt = now,
            lastMessageAt = now,
        )
    }

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(results)
        return results.first()
    }

    private fun overflowOf(node: SemanticsNode): Boolean =
        layoutOf(node).let { l -> (0 until l.lineCount).any { l.isLineEllipsized(it) } }

    private fun drawnLocal(node: SemanticsNode): String =
        layoutOf(node).layoutInput.text.text.filterNot { it == '\u2060' || it == '\u200B' }

    @Test
    fun overflowButtonOpensMenuAndInvokesToggleAndArchive() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var toggled: MaskedEmail? = null
        var archived: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = { toggled = it },
                    onRequestArchive = { archived = it },
                )
            }
        }

        val moreActions = string(R.string.list_more_actions)
        composeRule.onNodeWithContentDescription(moreActions).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(string(R.string.context_disable_mask)).assertIsDisplayed().performClick()
        assertEquals(email, toggled)

        composeRule.onNodeWithContentDescription(moreActions).performClick()
        composeRule.onNodeWithText(string(R.string.email_detail_delete)).assertIsDisplayed().performClick()
        assertEquals(email, archived)
    }

    @Test
    fun overflowButtonShowsEnableForDisabledMask() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DISABLED)
        var toggled: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = { toggled = it },
                    onRequestArchive = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        composeRule.onNodeWithText(string(R.string.context_enable_mask)).assertIsDisplayed().performClick()
        assertEquals(email, toggled)
    }

    @Test
    fun deletedRowHidesOverflowButtonWhenTapOpensDetails() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DELETED)

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    rowTapAction = RowTapAction.OPEN_DETAILS,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = {},
                    onRequestArchive = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
    }

    @Test
    fun nullMutationCallbacksHideOverflowButtonWhenTapOpensDetails() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    rowTapAction = RowTapAction.OPEN_DETAILS,
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
    }

    @Test
    fun rowSemanticsExposeCustomAccessibilityActions() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var toggled = false
        var archived = false

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = { toggled = true },
                    onRequestArchive = { archived = true },
                )
            }
        }

        val disableLabel = string(R.string.context_disable_mask)
        val archiveLabel = string(R.string.email_detail_delete)
        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()

        val disableAction = actions.firstOrNull { it.label == disableLabel }
        val archiveAction = actions.firstOrNull { it.label == archiveLabel }
        assertTrue("Expected custom action '$disableLabel' in $actions", disableAction != null)
        assertTrue("Expected custom action '$archiveLabel' in $actions", archiveAction != null)

        composeRule.runOnIdle {
            disableAction!!.action()
            archiveAction!!.action()
        }
        assertTrue(toggled)
        assertTrue(archived)
    }

    @Test
    fun narrowPhoneAddressStaysWholeWithBothTrailingButtons() {
        val address = "quiet.harbor942@fastmail.com"
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1f)) {
                FastMaskTheme {
                    Box(Modifier.width(328.dp)) {
                        MaskRow(
                            email = mask(address, note = "Amazon"),
                            index = 0,
                            count = 1,
                            nowSec = Instant.now().epochSecond,
                            highlighted = false,
                            onOpen = {},
                            onCopy = { true },
                            onToggleState = {},
                            onRequestArchive = {},
                        )
                    }
                }
            }
        }

        val node = composeRule.onNode(hasText(address), useUnmergedTree = true).fetchSemanticsNode()
        assertFalse(overflowOf(node))
        val drawn = drawnLocal(node)
        assertFalse("expected '$drawn' not to be middle-truncated", drawn.contains('…'))
    }

    @Test
    fun largeFontAddressStaysReadableWithBothTrailingButtons() {
        val address = "sharp.flame138@fastmask.com"
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                FastMaskTheme {
                    Box(Modifier.width(360.dp)) {
                        MaskRow(
                            email = mask(address, note = "Quick test"),
                            index = 0,
                            count = 1,
                            nowSec = Instant.now().epochSecond,
                            highlighted = false,
                            onOpen = {},
                            onCopy = { true },
                            onToggleState = {},
                            onRequestArchive = {},
                        )
                    }
                }
            }
        }

        val node = composeRule.onNode(hasText(address), useUnmergedTree = true).fetchSemanticsNode()
        assertFalse(overflowOf(node))
        val drawn = drawnLocal(node)
        assertFalse("expected '$drawn' not to be middle-truncated", drawn.contains('…'))
    }

    @Test
    fun overflowMenuShowsPinAndUnpinAndInvokesCallback() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var toggledPin: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    isPinned = false,
                    onOpen = {},
                    onCopy = { true },
                    onTogglePin = { toggledPin = it },
                )
            }
        }

        val moreActions = string(R.string.list_more_actions)
        composeRule.onNodeWithContentDescription(moreActions).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(string(R.string.action_pin)).assertIsDisplayed().performClick()
        assertEquals(email, toggledPin)
    }

    @Test
    fun pinnedRowExposesUnpinActionAndPinnedStateDescription() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var toggledPin = false

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    isPinned = true,
                    onOpen = {},
                    onCopy = { true },
                    onTogglePin = { toggledPin = true },
                )
            }
        }

        val unpinLabel = string(R.string.action_unpin)
        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        assertEquals(
            "${string(R.string.filter_pinned)}, ${string(R.string.state_enabled)}",
            rowNode.config.getOrNull(SemanticsProperties.StateDescription),
        )

        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        val unpinAction = actions.firstOrNull { it.label == unpinLabel }
        assertTrue("Expected custom action '$unpinLabel' in $actions", unpinAction != null)

        composeRule.runOnIdle { unpinAction!!.action() }
        assertTrue(toggledPin)
    }

    @Test
    fun deletedRowHidesOverflowEvenWhenOnTogglePinProvidedInOpenDetailsMode() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DELETED)

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    isPinned = true,
                    rowTapAction = RowTapAction.OPEN_DETAILS,
                    onOpen = {},
                    onCopy = { true },
                    onTogglePin = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertTrue("Deleted row should not expose pin action: $actions", actions.none { it.label == string(R.string.action_unpin) || it.label == string(R.string.action_pin) })
    }

    @Test
    fun overflowMenuShowsFullScreenActionAndInvokesOnPresent() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var presented: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onPresent = { presented = it },
                )
            }
        }

        val moreActions = string(R.string.list_more_actions)
        composeRule.onNodeWithContentDescription(moreActions).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(string(R.string.action_show_full_screen)).assertIsDisplayed().performClick()
        assertEquals(email, presented)
    }

    @Test
    fun rowSemanticsExposeShowFullScreenCustomAction() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var presented = false

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                    onPresent = { presented = true },
                )
            }
        }

        val presentLabel = string(R.string.action_show_full_screen)
        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        val presentAction = actions.firstOrNull { it.label == presentLabel }
        assertTrue("Expected custom action '$presentLabel' in $actions", presentAction != null)

        composeRule.runOnIdle { presentAction!!.action() }
        assertTrue(presented)
    }

    @Test
    fun pendingRowShowsInlineIndicatorKeepsStableHeightAnnouncesWorkingAndDisablesToggleAndArchive() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var pending by mutableStateOf(false)
        var toggled = false
        var archived = false

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    isPending = pending,
                    onOpen = {},
                    onCopy = { true },
                    onToggleState = { toggled = true },
                    onRequestArchive = { archived = true },
                )
            }
        }

        val restingHeight = composeRule.onNode(hasText(email.email)).getUnclippedBoundsInRoot().run { bottom - top }
        composeRule.onNodeWithTag("mask_row_pending_${email.id}", useUnmergedTree = true).assertDoesNotExist()

        pending = true
        composeRule.waitForIdle()

        val pendingHeight = composeRule.onNode(hasText(email.email)).getUnclippedBoundsInRoot().run { bottom - top }
        assertEquals("Row height must not shift when showing pending indicator", restingHeight, pendingHeight)
        composeRule.onNodeWithTag("mask_row_pending_${email.id}", useUnmergedTree = true).assertIsDisplayed()

        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        assertEquals(
            string(R.string.state_working),
            rowNode.config.getOrNull(SemanticsProperties.StateDescription),
        )
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        assertTrue(
            "Pending row should omit toggle custom action: $actions",
            actions.none { it.label == string(R.string.context_disable_mask) },
        )
        assertTrue(
            "Pending row should omit archive custom action: $actions",
            actions.none { it.label == string(R.string.email_detail_delete) },
        )

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        composeRule.onNodeWithText(string(R.string.context_disable_mask))
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        composeRule.onNodeWithText(string(R.string.email_detail_delete))
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertFalse(toggled)
        assertFalse(archived)
    }

    @Test
    fun rowTapCopiesAddressWhenConfiguredAndOverflowOpensDetails() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var copied: MaskedEmail? = null
        var opened: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    rowTapAction = RowTapAction.COPY_EMAIL,
                    onOpen = { opened = it },
                    onCopy = { copied = it; true },
                )
            }
        }

        composeRule.onNode(hasText(email.email)).performClick()
        assertEquals(email, copied)
        assertEquals(null, opened)

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(string(R.string.row_action_open_details))
            .assertIsDisplayed()
            .performClick()
        assertEquals(email, opened)
    }

    @Test
    fun rowTapOpensDetailsByDefault() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var copied: MaskedEmail? = null
        var opened: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = { opened = it },
                    onCopy = { copied = it; true },
                )
            }
        }

        composeRule.onNode(hasText(email.email)).performClick()
        assertEquals(email, opened)
        assertEquals(null, copied)
    }

    @Test
    fun deletedRowExposesOpenDetailsInOverflowAndCustomActionsWhenTapCopies() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DELETED)
        var openedCount = 0

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    rowTapAction = RowTapAction.COPY_EMAIL,
                    onOpen = { openedCount++ },
                    onCopy = { true },
                    onToggleState = {},
                    onRequestArchive = {},
                )
            }
        }

        val openDetailsLabel = string(R.string.row_action_open_details)
        val rowNode = composeRule.onNode(hasText(email.email)).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
        val openAction = actions.firstOrNull { it.label == openDetailsLabel }
        assertTrue("Expected custom action '$openDetailsLabel' in $actions", openAction != null)
        composeRule.runOnIdle { openAction!!.action() }
        assertEquals(1, openedCount)

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithText(openDetailsLabel).assertIsDisplayed().performClick()
        assertEquals(2, openedCount)
    }

    @Test
    fun overflowSelectStartsMultiSelectWithoutLongPress() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var selected: MaskedEmail? = null

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    rowTapAction = RowTapAction.COPY_EMAIL,
                    onOpen = {},
                    onCopy = { true },
                    onLongClick = { selected = it },
                )
            }
        }

        composeRule.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        composeRule.onNodeWithText(string(R.string.list_selection_select)).assertIsDisplayed().performClick()
        assertEquals(email, selected)
    }
}
