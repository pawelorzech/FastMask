package com.fastmask.ui.components.expressive

import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.fastmask.LockDisplayState
import com.fastmask.lockGateTransitionSpec
import com.fastmask.ui.theme.FastMaskTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MotionReducedUiTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val animatorScaleUri
        get() = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)

    @Before
    fun resetAnimatorScaleBefore() {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @After
    fun resetAnimatorScaleAfter() {
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }

    @Test
    fun liveContentObserverUpdatesLocalReducedMotionWithoutRestart() {
        var observedLocal = false
        var observedRemember = false

        composeRule.setContent {
            FastMaskTheme {
                observedLocal = LocalReducedMotion.current
                observedRemember = rememberMotionReduced()
            }
        }
        composeRule.waitForIdle()
        assertFalse(observedLocal)
        assertFalse(observedRemember)

        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        context.contentResolver.notifyChange(animatorScaleUri, null)
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        assertTrue(observedLocal)
        assertTrue(observedRemember)

        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        context.contentResolver.notifyChange(animatorScaleUri, null)
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        assertFalse(observedLocal)
        assertFalse(observedRemember)
    }

    @Test
    fun fastMaskThemeRegistersSingleObserverForMultipleConsumersAndUnregistersOnDispose() {
        var showTheme by mutableStateOf(true)
        val shadowResolver = shadowOf(context.contentResolver)
        val baselineObservers = shadowResolver.getContentObservers(animatorScaleUri).size

        composeRule.setContent {
            if (showTheme) {
                FastMaskTheme {
                    val polygons = remember { listOf(MaterialShapes.Sunny, MaterialShapes.SoftBurst) }
                    Column {
                        rememberMotionReduced()
                        rememberMotionReduced()
                        MorphingShape(
                            polygons = polygons,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp).testTag("morph_one"),
                        )
                        MorphingShape(
                            polygons = polygons,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(32.dp).testTag("morph_two"),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("morph_one").assertIsDisplayed()
        composeRule.onNodeWithTag("morph_two").assertIsDisplayed()

        assertEquals(
            "Expected exactly one ContentObserver per FastMaskTheme root",
            baselineObservers + 1,
            shadowResolver.getContentObservers(animatorScaleUri).size,
        )

        showTheme = false
        composeRule.waitForIdle()

        assertEquals(
            "Expected ContentObserver to unregister when FastMaskTheme disposes",
            baselineObservers,
            shadowResolver.getContentObservers(animatorScaleUri).size,
        )
    }

    @Test
    fun lifecycleResumeRefreshesReducedMotionSettingChangedWhileBackgrounded() {
        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this).apply {
                currentState = Lifecycle.State.RESUMED
            }
            override val lifecycle: Lifecycle get() = registry
        }
        var observed = false

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeOwner) {
                FastMaskTheme {
                    observed = rememberMotionReduced()
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(observed)

        // Simulate backgrounding, changing the setting without delivering a ContentObserver callback, then resuming.
        composeRule.runOnIdle {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertTrue(observed)
    }

    @Test
    fun morphingShapeReactingToLiveReducedMotionStopsImmediately() {
        var reducedState = false

        composeRule.setContent {
            FastMaskTheme {
                reducedState = rememberMotionReduced()
                val polygons = remember { listOf(MaterialShapes.Sunny, MaterialShapes.SoftBurst) }
                MorphingShape(
                    polygons = polygons,
                    color = MaterialTheme.colorScheme.primary,
                    holdMillis = 100L,
                    rotationStepDegrees = 45f,
                    modifier = Modifier.size(48.dp).testTag("live_morph"),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("live_morph").assertIsDisplayed()
        assertFalse(reducedState)

        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        context.contentResolver.notifyChange(animatorScaleUri, null)
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        assertTrue(reducedState)
        composeRule.onNodeWithTag("live_morph").assertIsDisplayed()
    }

    @Test
    fun expressiveMotionHelpersGateSpecsOnLocalReducedMotion() {
        var reduced by mutableStateOf(false)
        var listMotion: ExpressiveListItemMotion? = null
        var bucketMotion: ExpressiveBucketMotion? = null
        var verticalTransitions: ExpressiveVerticalVisibilityTransitions? = null

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    listMotion = rememberExpressiveListItemMotion()
                    bucketMotion = rememberExpressiveBucketMotion()
                    verticalTransitions = rememberExpressiveVerticalVisibilityTransitions()
                }
            }
        }
        composeRule.waitForIdle()

        // Motion enabled: specs are populated and transitions are animated.
        assertNotNull(listMotion?.fadeInSpec)
        assertNotNull(listMotion?.placementSpec)
        assertNotNull(listMotion?.fadeOutSpec)
        assertFalse(bucketMotion!!.reducedMotion)
        val animatedSlide = bucketMotion!!.slideTransform(direction = 1)
        assertNotEquals(EnterTransition.None, animatedSlide.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedSlide.initialContentExit)
        assertNotNull(animatedSlide.sizeTransform)
        val animatedCrossfade = bucketMotion!!.crossfadeTransform()
        assertNotEquals(EnterTransition.None, animatedCrossfade.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedCrossfade.initialContentExit)
        assertNotEquals(EnterTransition.None, verticalTransitions?.enter)
        assertNotEquals(ExitTransition.None, verticalTransitions?.exit)

        // Reduced motion enabled: list specs become null and transitions snap immediately.
        composeRule.runOnIdle { reduced = true }
        composeRule.waitForIdle()

        assertNull(listMotion?.fadeInSpec)
        assertNull(listMotion?.placementSpec)
        assertNull(listMotion?.fadeOutSpec)
        assertTrue(bucketMotion!!.reducedMotion)
        val reducedSlide = bucketMotion!!.slideTransform(direction = 1)
        assertEquals(EnterTransition.None, reducedSlide.targetContentEnter)
        assertEquals(ExitTransition.None, reducedSlide.initialContentExit)
        assertNull(reducedSlide.sizeTransform)
        val reducedCrossfade = bucketMotion!!.crossfadeTransform()
        assertEquals(EnterTransition.None, reducedCrossfade.targetContentEnter)
        assertEquals(ExitTransition.None, reducedCrossfade.initialContentExit)
        assertNull(reducedCrossfade.sizeTransform)
        assertEquals(EnterTransition.None, verticalTransitions?.enter)
        assertEquals(ExitTransition.None, verticalTransitions?.exit)
    }

    @Test
    fun expressiveTransitionMotionAndVisibilityFactoriesGateOnLocalReducedMotion() {
        var reduced by mutableStateOf(false)
        var transitionMotion: ExpressiveTransitionMotion? = null
        var fastVertical: ExpressiveVerticalVisibilityTransitions? = null
        var horizontal: ExpressiveHorizontalVisibilityTransitions? = null

        composeRule.setContent {
            FastMaskTheme {
                CompositionLocalProvider(LocalReducedMotion provides reduced) {
                    transitionMotion = rememberExpressiveTransitionMotion()
                    fastVertical = rememberExpressiveFastVerticalVisibilityTransitions()
                    horizontal = rememberExpressiveHorizontalVisibilityTransitions()
                }
            }
        }
        composeRule.waitForIdle()

        // Motion enabled: transitions animate with M3 Expressive specs.
        val animated = transitionMotion!!
        assertFalse(animated.reducedMotion)

        val animatedScreenSwap = animated.screenSwapTransform()
        assertNotEquals(EnterTransition.None, animatedScreenSwap.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedScreenSwap.initialContentExit)

        val animatedPaneSwap = animated.paneSwapTransform()
        assertNotEquals(EnterTransition.None, animatedPaneSwap.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedPaneSwap.initialContentExit)
        assertNull(animatedPaneSwap.sizeTransform)

        val animatedBarSwitch = animated.verticalBarSwitchTransform(enterFromTop = true)
        assertNotEquals(EnterTransition.None, animatedBarSwitch.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedBarSwitch.initialContentExit)
        assertNotNull(animatedBarSwitch.sizeTransform)

        val animatedScaleFade = animated.scaleFadeTransform(initialScale = 0.5f, targetScale = 0.5f)
        assertNotEquals(EnterTransition.None, animatedScaleFade.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedScaleFade.initialContentExit)

        assertNotEquals(EnterTransition.None, fastVertical!!.enter)
        assertNotEquals(ExitTransition.None, fastVertical!!.exit)
        assertNotEquals(EnterTransition.None, horizontal!!.enter)
        assertNotEquals(ExitTransition.None, horizontal!!.exit)

        // Lock gate: unlock animates when motion enabled, while relock/checking stays instant.
        val animatedUnlock = lockGateTransitionSpec(
            initialState = LockDisplayState.LOCKED,
            targetState = LockDisplayState.UNLOCKED,
            transitionMotion = animated,
        )
        assertNotEquals(EnterTransition.None, animatedUnlock.targetContentEnter)
        assertNotEquals(ExitTransition.None, animatedUnlock.initialContentExit)
        assertEquals(-1f, animatedUnlock.targetContentZIndex, 0f)
        assertNull(animatedUnlock.sizeTransform)

        val animatedRelock = lockGateTransitionSpec(
            initialState = LockDisplayState.UNLOCKED,
            targetState = LockDisplayState.LOCKED,
            transitionMotion = animated,
        )
        assertEquals(EnterTransition.None, animatedRelock.targetContentEnter)
        assertEquals(ExitTransition.None, animatedRelock.initialContentExit)
        assertEquals(1f, animatedRelock.targetContentZIndex, 0f)
        assertNull(animatedRelock.sizeTransform)

        // Reduced motion enabled: all factories snap with None enter/exit and null sizeTransform.
        composeRule.runOnIdle { reduced = true }
        composeRule.waitForIdle()

        val instant = transitionMotion!!
        assertTrue(instant.reducedMotion)

        listOf(
            instant.screenSwapTransform(),
            instant.paneSwapTransform(),
            instant.verticalBarSwitchTransform(enterFromTop = true),
            instant.verticalBarSwitchTransform(enterFromTop = false),
            instant.scaleFadeTransform(initialScale = 0.5f, targetScale = 0.5f),
            instant.scaleFadeTransform(initialScale = 0.92f, useExpressiveSizeSpec = true),
        ).forEach { transform ->
            assertEquals(EnterTransition.None, transform.targetContentEnter)
            assertEquals(ExitTransition.None, transform.initialContentExit)
            assertNull(transform.sizeTransform)
        }

        assertEquals(EnterTransition.None, fastVertical!!.enter)
        assertEquals(ExitTransition.None, fastVertical!!.exit)
        assertEquals(EnterTransition.None, horizontal!!.enter)
        assertEquals(ExitTransition.None, horizontal!!.exit)

        val reducedUnlock = lockGateTransitionSpec(
            initialState = LockDisplayState.LOCKED,
            targetState = LockDisplayState.UNLOCKED,
            transitionMotion = instant,
        )
        assertEquals(EnterTransition.None, reducedUnlock.targetContentEnter)
        assertEquals(ExitTransition.None, reducedUnlock.initialContentExit)
        assertEquals(-1f, reducedUnlock.targetContentZIndex, 0f)
        assertNull(reducedUnlock.sizeTransform)

        val reducedChecking = lockGateTransitionSpec(
            initialState = LockDisplayState.UNLOCKED,
            targetState = LockDisplayState.CHECKING,
            transitionMotion = instant,
        )
        assertEquals(EnterTransition.None, reducedChecking.targetContentEnter)
        assertEquals(ExitTransition.None, reducedChecking.initialContentExit)
        assertEquals(1f, reducedChecking.targetContentZIndex, 0f)
        assertNull(reducedChecking.sizeTransform)
    }
}
