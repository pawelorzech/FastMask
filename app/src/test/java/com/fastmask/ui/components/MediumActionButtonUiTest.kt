package com.fastmask.ui.components

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MediumActionButtonUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun string(@StringRes id: Int): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id)

    @Test
    fun mediumActionButtonSupportsAllStylesAndEnabledState() {
        val clicks = mutableListOf<String>()

        composeRule.setContent {
            FastMaskTheme {
                Column {
                    MediumActionButton(
                        text = "Filled action",
                        icon = Icons.Filled.Fullscreen,
                        onClick = { clicks += "filled" },
                        style = MediumActionButtonStyle.Filled,
                    )
                    MediumActionButton(
                        text = "Tonal action",
                        icon = Icons.Filled.PushPin,
                        onClick = { clicks += "tonal" },
                        style = MediumActionButtonStyle.Tonal,
                    )
                    MediumActionButton(
                        text = "Outlined action",
                        icon = Icons.Outlined.PushPin,
                        onClick = { clicks += "outlined" },
                        style = MediumActionButtonStyle.Outlined,
                    )
                    MediumActionButton(
                        text = "Disabled action",
                        icon = Icons.Outlined.PushPin,
                        onClick = { clicks += "disabled" },
                        style = MediumActionButtonStyle.Outlined,
                        enabled = false,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Filled action").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Tonal action").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Outlined action").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Disabled action").assertIsDisplayed().assertIsNotEnabled()

        assertEquals(listOf("filled", "tonal", "outlined"), clicks)
    }

    @Test
    fun copyEmailButtonTogglesLabelAndExposesPoliteLiveRegion() {
        var copied by mutableStateOf(false)

        composeRule.setContent {
            FastMaskTheme {
                CopyEmailButton(
                    copied = copied,
                    onClick = { copied = true },
                )
            }
        }

        val hasPoliteLiveRegion = SemanticsMatcher.expectValue(
            SemanticsProperties.LiveRegion,
            LiveRegionMode.Polite,
        )

        composeRule.onNodeWithText(string(R.string.email_detail_copy_email))
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion)
            .performClick()

        composeRule.onNodeWithText(string(R.string.email_detail_copied))
            .assertIsDisplayed()
            .assert(hasPoliteLiveRegion)
    }
}
