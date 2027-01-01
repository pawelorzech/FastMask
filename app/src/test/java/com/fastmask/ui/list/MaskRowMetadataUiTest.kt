package com.fastmask.ui.list

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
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
    ): MaskedEmail {
        val now = Instant.ofEpochSecond(1_700_000_000L)
        return MaskedEmail(
            id = "m-1",
            email = "shop.a7k2@fastmail.com",
            state = state,
            forDomain = "https://acme.com",
            description = "Shopping account",
            createdBy = null,
            url = null,
            emailPrefix = "shop",
            createdAt = now.minusSeconds(7_200),
            lastMessageAt = now.minusSeconds(7_200),
        )
    }

    @Test
    fun allFieldsEnabledRendersDomainStatusTimeAndNote() {
        val email = sampleMask(state = EmailState.DISABLED)
        val nowSec = 1_700_000_000L

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = nowSec,
                    highlighted = false,
                    visibleRowMetadata = RowMetadataField.DEFAULT,
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNode(hasText("acme.com", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.state_disabled), substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText("Shopping account", substring = true)).assertIsDisplayed()
    }

    @Test
    fun enabledMaskOmitsStateLabelEvenWhenStateFieldIsSelected() {
        val email = sampleMask(state = EmailState.ENABLED)
        val nowSec = 1_700_000_000L

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = nowSec,
                    highlighted = false,
                    visibleRowMetadata = RowMetadataField.DEFAULT,
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNode(hasText("acme.com", substring = true)).assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.state_enabled), substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Shopping account", substring = true)).assertIsDisplayed()
    }

    @Test
    fun subsetRendersOnlySelectedFields() {
        val email = sampleMask(state = EmailState.DISABLED)
        val nowSec = 1_700_000_000L

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = nowSec,
                    highlighted = false,
                    visibleRowMetadata = setOf(RowMetadataField.DOMAIN, RowMetadataField.NOTE),
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNodeWithText("acme.com · Shopping account").assertIsDisplayed()
        composeRule.onNode(hasText(string(R.string.state_disabled), substring = true)).assertDoesNotExist()
    }

    @Test
    fun addressOnlyModeHidesSupportingMetadataWhilePreservingTalkBackStateDescription() {
        val email = sampleMask(state = EmailState.DISABLED)
        val nowSec = 1_700_000_000L

        composeRule.setContent {
            FastMaskTheme {
                MaskRow(
                    email = email,
                    index = 0,
                    count = 1,
                    nowSec = nowSec,
                    highlighted = false,
                    isPinned = true,
                    visibleRowMetadata = emptySet(),
                    onOpen = {},
                    onCopy = { true },
                )
            }
        }

        composeRule.onNode(hasText("acme.com", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText("Shopping account", substring = true)).assertDoesNotExist()
        composeRule.onNode(hasText(string(R.string.state_disabled), substring = true)).assertDoesNotExist()

        val expectedStateDesc = "${string(R.string.filter_pinned)}, ${string(R.string.state_disabled)}"
        composeRule.onNode(hasStateDescription(expectedStateDesc))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
    }
}
