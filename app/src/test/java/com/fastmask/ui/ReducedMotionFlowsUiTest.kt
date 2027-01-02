package com.fastmask.ui

import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.fastmask.ui.components.expressive.LocalReducedMotion
import com.fastmask.ui.detail.Motion
import com.fastmask.ui.detail.rememberMotion
import com.fastmask.ui.list.ListChromeActions
import com.fastmask.ui.list.ListContentSwitcher
import com.fastmask.ui.list.ListDisplayOptions
import com.fastmask.ui.list.ListQueryActions
import com.fastmask.ui.list.ListRowActions
import com.fastmask.ui.list.ListSelectionActions
import com.fastmask.ui.list.ListTopBar
import com.fastmask.ui.list.MaskedEmailListUiState
import com.fastmask.ui.lock.LockScreen
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReducedMotionFlowsUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun detailMotionGatesAllTransitionsOnLocalReducedMotion() {
        var reduced by mutableStateOf(false)
        var captured: Motion? = null

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    captured = rememberMotion()
                }
            }
        }
        composeRule.waitForIdle()

        val animated = captured!!
        assertFalse(animated.reducedMotion)
        assertNotEquals(EnterTransition.None, animated.verticalVisibility.enter)
        assertNotEquals(ExitTransition.None, animated.verticalVisibility.exit)
        assertNotEquals(EnterTransition.None, animated.fastVerticalVisibility.enter)
        assertNotEquals(ExitTransition.None, animated.fastVerticalVisibility.exit)
        assertNotEquals(EnterTransition.None, animated.horizontalVisibility.enter)
        assertNotEquals(ExitTransition.None, animated.horizontalVisibility.exit)
        val animatedSwap = animated.transitions.screenSwapTransform()
        assertNotEquals(EnterTransition.None, animatedSwap.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedSwap.initialContentExit)

        composeRule.runOnIdle { reduced = true }
        composeRule.waitForIdle()

        val instant = captured!!
        assertTrue(instant.reducedMotion)
        assertEquals(EnterTransition.None, instant.verticalVisibility.enter)
        assertEquals(ExitTransition.None, instant.verticalVisibility.exit)
        assertEquals(EnterTransition.None, instant.fastVerticalVisibility.enter)
        assertEquals(ExitTransition.None, instant.fastVerticalVisibility.exit)
        assertEquals(EnterTransition.None, instant.horizontalVisibility.enter)
        assertEquals(ExitTransition.None, instant.horizontalVisibility.exit)
        val instantSwap = instant.transitions.screenSwapTransform()
        assertEquals(EnterTransition.None, instantSwap.targetContentEnter)
        assertEquals(ExitTransition.None, instantSwap.initialContentExit)
        assertNull(instantSwap.sizeTransform)
    }

    @Test
    fun lockScreenCompletesUnlockImmediatelyUnderReducedMotion() {
        var unlocked by mutableStateOf(false)
        var finishedCalls = 0

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    LockScreen(
                        onUnlockClick = {},
                        promptActive = true,
                        unlocked = unlocked,
                        onUnlockedAnimationFinished = { finishedCalls++ },
                        confirmHaptic = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, finishedCalls)

        composeRule.runOnIdle { unlocked = true }
        composeRule.waitForIdle()
        assertEquals(1, finishedCalls)
    }

    @Test
    fun listTopBarSwitchesSelectionModeImmediatelyUnderReducedMotion() {
        var selectionMode by mutableStateOf(false)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
                    ListTopBar(
                        uiState = MaskedEmailListUiState(
                            isSelectionMode = selectionMode,
                            selectedIds = if (selectionMode) setOf("m1") else emptySet(),
                        ),
                        showQueryControls = true,
                        compactHeight = false,
                        scrollBehavior = scrollBehavior,
                        selectionActions = ListSelectionActions(),
                        onRandomMask = {},
                        onOpenSortSheet = {},
                        onNavigateToSettings = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("random_mask_action").assertIsDisplayed()

        composeRule.runOnIdle { selectionMode = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("selection_top_bar").assertIsDisplayed()

        composeRule.runOnIdle { selectionMode = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("random_mask_action").assertIsDisplayed()
    }

    @Test
    fun listContentSwitcherTransitionsBetweenModesUnderReducedMotion() {
        var uiState by mutableStateOf(MaskedEmailListUiState(isLoading = true))
        val queryFlow = MutableStateFlow("")
        val nowFlow = MutableStateFlow(1_700_000_000L)

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides true) {
                    ListContentSwitcher(
                        uiState = uiState,
                        searchQueryFlow = queryFlow,
                        nowSecFlow = nowFlow,
                        listState = rememberLazyListState(),
                        displayOptions = ListDisplayOptions(),
                        queryActions = ListQueryActions(),
                        rowActions = ListRowActions(),
                        chromeActions = ListChromeActions(),
                        demoBanner = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            uiState = MaskedEmailListUiState(isLoading = false, emails = emptyList(), filteredEmails = emptyList())
        }
        composeRule.waitForIdle()
    }
}
