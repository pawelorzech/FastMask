package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class MaskRowMetadataUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    private fun sampleMask(
        state: EmailState = EmailState.DISABLED,
        forDomain: String? = "https://acme.com",
        note: String? = "Shopping",
    ): MaskedEmail {
        val now = Instant.ofEpochSecond(1_700_000_000L)
        return MaskedEmail(
            id = "m-1",
            email = "shop.a7k2@fastmail.com",
            state = state,
            forDomain = forDomain,
            description = note,
            createdBy = null,
            url = null,
            emailPrefix = null,
            createdAt = now.minusSeconds(7_200L),
            lastMessageAt = now.minusSeconds(7_200L),
        )
    }

    @Test
    fun filtersSupportingMetadataToSelectedFieldsOnly() {
        val email = sampleMask(state = EmailState.DISABLED, forDomain = "https://acme.com", note = "Shopping")
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_700_000_000L,
                    highlighted = false,
                    visibleRowMetadata = setOf(RowMetadataField.DOMAIN, RowMetadataField.NOTE),
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithText("acme.com · Shopping").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.state_disabled), substring = true).assertDoesNotExist()
    }

    @Test
    fun emptySelectionRendersAddressOnlyAndPreservesTalkBackStateDescription() {
        val email = sampleMask(state = EmailState.DISABLED, forDomain = "https://acme.com", note = "Shopping")
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_700_000_000L,
                    highlighted = false,
                    isPinned = true,
                    visibleRowMetadata = emptySet(),
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithText("acme.com", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shopping", substring = true).assertDoesNotExist()

        val rowNode = composeRule.onNodeWithText("shop.a7k2@fastmail.com").fetchSemanticsNode()
        val expectedStateDesc = "${string(R.string.filter_pinned)}, ${string(R.string.state_disabled)}"
        assertEquals(expectedStateDesc, rowNode.config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun enabledRowOmitsStatusLabelWhenAllFieldsSelected() {
        val email = sampleMask(state = EmailState.ENABLED, forDomain = "https://acme.com", note = "Shopping")
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_700_000_000L,
                    highlighted = false,
                    visibleRowMetadata = RowMetadataField.DEFAULT,
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithText("acme.com", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Shopping", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.state_enabled), substring = true).assertDoesNotExist()
    }

    @Test
    fun enabledRowWithOnlyStatusSelectedRendersNoSupportingLineAndPreservesStateDescription() {
        val email = sampleMask(state = EmailState.ENABLED, forDomain = "https://acme.com", note = "Shopping")
        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = 1_700_000_000L,
                    highlighted = false,
                    visibleRowMetadata = setOf(RowMetadataField.STATE),
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithText("shop.a7k2@fastmail.com").assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.state_enabled), substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("acme.com", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shopping", substring = true).assertDoesNotExist()

        val rowNode = composeRule.onNodeWithText("shop.a7k2@fastmail.com").fetchSemanticsNode()
        assertEquals(string(R.string.state_enabled), rowNode.config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun nonEnabledRowsWithOnlyStatusSelectedRenderStatusSupportingLine() {
        val disabled = sampleMask(state = EmailState.DISABLED, forDomain = "https://acme.com", note = "Shopping")
        val pending = sampleMask(state = EmailState.PENDING, forDomain = "https://acme.com", note = "Shopping")
            .copy(id = "m-2", email = "pending.a7k2@fastmail.com")
        composeRule.setContent {
            FastMaskTheme {
                androidx.compose.foundation.layout.Column {
                    MaskRow(
                        email = disabled,
                        index = 0,
                        count = 2,
                        nowSec = 1_700_000_000L,
                        highlighted = false,
                        visibleRowMetadata = setOf(RowMetadataField.STATE),
                        onOpen = {},
                        onCopy = { true },
                    )
                    MaskRow(
                        email = pending,
                        index = 1,
                        count = 2,
                        nowSec = 1_700_000_000L,
                        highlighted = false,
                        visibleRowMetadata = setOf(RowMetadataField.STATE),
                        onOpen = {},
                        onCopy = { true },
                    )
                }
            }
        }

        composeRule.onNodeWithText(string(R.string.state_disabled)).assertIsDisplayed()
        composeRule.onNodeWithText(string(R.string.state_pending)).assertIsDisplayed()
        composeRule.onNodeWithText("acme.com", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Shopping", substring = true).assertDoesNotExist()
    }
}
