package com.fastmask.ui.list

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.testutil.WithFontScale
import com.fastmask.testutil.layoutOf
import com.fastmask.testutil.mask
import com.fastmask.testutil.overflowOf
import com.fastmask.testutil.string
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@RunWith(AndroidJUnit4::class)
class MaskRowActionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun overflowButtonOpensMenuAndInvokesToggleAndArchive() {
        val email = mask("quiet.harbor942@fastmail.com", note = "Amazon", state = EmailState.ENABLED)
        var toggled: MaskedEmail? = null
        var archived: MaskedEmail? = null

        compose.setContent {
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
        compose.onNodeWithContentDescription(moreActions).assertIsDisplayed().performClick()
        compose.onNodeWithText(string(R.string.context_disable_mask)).assertIsDisplayed().performClick()
        assertEquals(email, toggled)

        compose.onNodeWithContentDescription(moreActions).performClick()
        compose.onNodeWithText(string(R.string.email_detail_delete)).assertIsDisplayed().performClick()
        assertEquals(email, archived)
    }

    @Test
    fun overflowButtonShowsEnableForDisabledMask() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DISABLED)
        var toggled: MaskedEmail? = null

        compose.setContent {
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

        compose.onNodeWithContentDescription(string(R.string.list_more_actions)).performClick()
        compose.onNodeWithText(string(R.string.context_enable_mask)).assertIsDisplayed().performClick()
        assertEquals(email, toggled)
    }

    @Test
    fun deletedRowHidesOverflowButton() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.DELETED)

        compose.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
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

        compose.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
    }

    @Test
    fun nullMutationCallbacksHideOverflowButton() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)

        compose.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = Instant.now().epochSecond,
                    highlighted = false,
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        compose.onNodeWithContentDescription(string(R.string.list_more_actions)).assertDoesNotExist()
    }

    @Test
    fun rowSemanticsExposeCustomAccessibilityActions() {
        val email = mask("quiet.harbor942@fastmail.com", state = EmailState.ENABLED)
        var toggled = false
        var archived = false

        compose.setContent {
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
        val rowNode = compose.onNode(hasText(email.email)).fetchSemanticsNode()
        val actions = rowNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty()

        val disableAction = actions.firstOrNull { it.label == disableLabel }
        val archiveAction = actions.firstOrNull { it.label == archiveLabel }
        assertTrue("Expected custom action '$disableLabel' in $actions", disableAction != null)
        assertTrue("Expected custom action '$archiveLabel' in $actions", archiveAction != null)

        compose.runOnIdle {
            disableAction!!.action()
            archiveAction!!.action()
        }
        assertTrue(toggled)
        assertTrue(archived)
    }

    @Test
    fun narrowPhoneAddressStaysWholeWithBothTrailingButtons() {
        val address = "quiet.harbor942@fastmail.com"
        compose.setContent {
            WithFontScale(1f) {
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

        val node = compose.onNode(hasText(address), useUnmergedTree = true).fetchSemanticsNode()
        assertFalse(overflowOf(node))
        val drawn =
            layoutOf(node)
                .layoutInput.text.text
                .filterNot { it == '\u2060' || it == '\u200B' }
        assertFalse("expected '$drawn' not to be middle-truncated", drawn.contains('…'))
    }

    @Test
    fun largeFontAddressStaysReadableWithBothTrailingButtons() {
        val address = "sharp.flame138@fastmask.com"
        compose.setContent {
            WithFontScale(2f) {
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

        val node = compose.onNode(hasText(address), useUnmergedTree = true).fetchSemanticsNode()
        assertFalse(overflowOf(node))
        val drawn =
            layoutOf(node)
                .layoutInput.text.text
                .filterNot { it == '\u2060' || it == '\u200B' }
        assertFalse("expected '$drawn' not to be middle-truncated", drawn.contains('…'))
    }
}
