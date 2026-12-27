package com.fastmask.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.fastmask.R
import com.fastmask.domain.model.SystemSearchIndexStatus
import com.fastmask.ui.theme.FastMaskTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class SettingsSystemSearchUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun string(@StringRes id: Int): String = context().getString(id)

    @Test
    fun systemSearchToggleIsDisabledWithAppLockNoticeWhenAppLockEnabled() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        appLockEnabled = true,
                        systemSearchEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.ToggleSystemSearch) {
                            choices += action.enabled
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_system_search_title)
        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertTrue(choices.isEmpty())
    }

    @Test
    fun systemSearchToggleIsDisabledInDemoMode() {
        val choices = mutableListOf<Boolean>()
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isDemo = true,
                        appLockEnabled = false,
                        systemSearchEnabled = false,
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        if (action is SettingsAction.ToggleSystemSearch) {
                            choices += action.enabled
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_system_search_title)
        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .performClick()
        assertTrue(choices.isEmpty())
    }

    @Test
    fun systemSearchToggleAndStatusRowAreInteractiveWhenEnabledAndUnlocked() {
        val toggles = mutableListOf<Boolean>()
        var reindexClicks = 0
        composeRule.setContent {
            FastMaskTheme {
                SettingsContent(
                    state = SettingsUiState(
                        isDemo = false,
                        appLockEnabled = false,
                        systemSearchEnabled = true,
                        systemSearchStatus = SystemSearchIndexStatus(
                            indexedCount = 42,
                            isIndexing = false,
                            lastIndexedAt = Instant.parse("2026-12-27T12:00:00Z"),
                        ),
                    ),
                    snackbarHostState = remember { SnackbarHostState() },
                    onAction = { action ->
                        when (action) {
                            is SettingsAction.ToggleSystemSearch -> toggles += action.enabled
                            SettingsAction.ReindexSystemSearch -> reindexClicks++
                            else -> Unit
                        }
                    },
                )
            }
        }

        val title = string(R.string.settings_system_search_title)
        val countLabel = context().resources.getQuantityString(
            R.plurals.settings_system_search_indexed_count,
            42,
            42,
        )
        val reindexLabel = string(R.string.settings_system_search_reindex_action)

        composeRule.onNodeWithText(title)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(false), toggles)

        composeRule.onNodeWithText(countLabel)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText(reindexLabel)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, reindexClicks)
    }
}
