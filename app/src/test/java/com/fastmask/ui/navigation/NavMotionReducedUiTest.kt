package com.fastmask.ui.navigation

import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.fastmask.ui.components.expressive.LocalReducedMotion
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NavMotionReducedUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun navTransitionsResolveToNoneWhenReducedMotionIsTrueAndAnimateWhenFalse() {
        var reduced by mutableStateOf(false)
        var capturedSpecs: NavMotionSpecs? = null
        val observedEnter = mutableMapOf<NavTransitionStyle, EnterTransition>()
        val observedExit = mutableMapOf<NavTransitionStyle, ExitTransition>()
        var triggerRoute by mutableStateOf("start")

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    val navController = rememberNavController()
                    val specs = rememberNavMotionSpecs()
                    capturedSpecs = specs

                    NavHost(
                        navController = navController,
                        startDestination = "start",
                        enterTransition = {
                            NavTransitionStyle.entries.forEach { style ->
                                observedEnter[style] = enterTransitionFor(style, specs)
                                observedExit[style] = exitTransitionFor(style, specs)
                            }
                            enterTransitionFor(NavTransitionStyle.HIERARCHY_FORWARD, specs)
                        },
                        exitTransition = {
                            exitTransitionFor(NavTransitionStyle.HIERARCHY_FORWARD, specs)
                        },
                    ) {
                        composable("start") { Text("Start", modifier = Modifier.testTag("start_screen")) }
                        composable("second") { Text("Second", modifier = Modifier.testTag("second_screen")) }
                        composable("third") { Text("Third", modifier = Modifier.testTag("third_screen")) }
                    }

                    androidx.compose.runtime.LaunchedEffect(triggerRoute) {
                        if (triggerRoute != "start") {
                            navController.navigate(triggerRoute)
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(capturedSpecs!!.reducedMotion)

        // Trigger a navigation transition while reducedMotion = false.
        composeRule.runOnIdle { triggerRoute = "second" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("second_screen").assertIsDisplayed()

        assertEquals(NavTransitionStyle.entries.size, observedEnter.size)
        NavTransitionStyle.entries.forEach { style ->
            assertNotEquals("enterTransitionFor($style) should animate when reduced=false", EnterTransition.None, observedEnter[style])
            assertNotEquals("exitTransitionFor($style) should animate when reduced=false", ExitTransition.None, observedExit[style])
        }

        // Enable reducedMotion and trigger another transition.
        observedEnter.clear()
        observedExit.clear()
        composeRule.runOnIdle { reduced = true }
        composeRule.waitForIdle()
        assertTrue(capturedSpecs!!.reducedMotion)

        composeRule.runOnIdle { triggerRoute = "third" }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("third_screen").assertIsDisplayed()

        assertEquals(NavTransitionStyle.entries.size, observedEnter.size)
        NavTransitionStyle.entries.forEach { style ->
            assertEquals("enterTransitionFor($style) should be None when reduced=true", EnterTransition.None, observedEnter[style])
            assertEquals("exitTransitionFor($style) should be None when reduced=true", ExitTransition.None, observedExit[style])
        }
    }

    @Test
    fun screenTransitionLayerSkipsOverlayEffectsWhenReducedAndPreservesContentStateOnLiveToggle() {
        var reduced by mutableStateOf(true)
        var roleQueries = 0
        var counterRef: (() -> Unit)? = null

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    AnimatedContent(targetState = "screen", label = "testLayer") { id ->
                        ScreenTransitionLayer(
                            entryId = id,
                            layerRole = {
                                roleQueries++
                                TransitionLayerRole.TOP_MODAL
                            },
                        ) {
                            var count by remember { mutableIntStateOf(0) }
                            counterRef = { count++ }
                            Text(
                                text = "count=$count",
                                modifier = Modifier.testTag("layer_content"),
                            )
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_content").assertTextEquals("count=0")
        assertEquals(
            "ScreenTransitionLayer must not query layerRole or attach scrim/shadow/corner modifiers under reduced motion",
            0,
            roleQueries,
        )

        // Mutate remembered state inside content, then toggle reduced motion live.
        composeRule.runOnIdle { counterRef?.invoke() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_content").assertTextEquals("count=1")

        composeRule.runOnIdle { reduced = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_content").assertTextEquals("count=1")
        assertTrue(
            "ScreenTransitionLayer should query layerRole when reduced motion is disabled",
            roleQueries > 0,
        )

        val queriesBeforeReEnable = roleQueries
        composeRule.runOnIdle { reduced = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("layer_content").assertTextEquals("count=1")
        assertEquals(
            "ScreenTransitionLayer should stop querying layerRole once reduced motion is re-enabled",
            queriesBeforeReEnable,
            roleQueries,
        )
    }
}
