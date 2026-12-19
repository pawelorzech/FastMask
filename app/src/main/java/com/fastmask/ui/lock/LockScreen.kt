package com.fastmask.ui.lock

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.isCompactHeight
import com.fastmask.ui.components.expressive.MorphingShape
import com.fastmask.ui.components.expressive.rememberMotionReduced
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.delay

// Just long enough for the Confirm haptic to land before the gate opens; unlocking is a
// several-times-a-day action, so the success moment is the haptic, not a pause.
internal const val UnlockSuccessMillis = 120L

@Composable
fun LockScreen(
    onUnlockClick: () -> Unit,
    promptActive: Boolean,
    unlocked: Boolean,
    onUnlockedAnimationFinished: () -> Unit,
    // False when the gate opens without an authentication (no device lock left): the exit still
    // plays, but a Confirm buzz would signal a success that never happened.
    confirmHaptic: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val reduced = rememberMotionReduced()

    LaunchedEffect(unlocked, reduced) {
        if (unlocked) {
            if (confirmHaptic) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            if (!reduced) delay(UnlockSuccessMillis)
            onUnlockedAnimationFinished()
        }
    }

    LockContent(
        onUnlockClick = onUnlockClick,
        promptActive = promptActive,
        unlocked = unlocked,
    )
}

@Composable
internal fun LockContent(
    onUnlockClick: () -> Unit,
    promptActive: Boolean,
    unlocked: Boolean,
) {
    val idle = remember { listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Cookie6Sided) }
    val success = remember { listOf(MaterialShapes.Burst) }

    val motion = MaterialTheme.motionScheme
    val container by animateColorAsState(
        targetValue = if (unlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
        animationSpec = motion.defaultEffectsSpec(),
        label = "lockContainer",
    )
    val content by animateColorAsState(
        targetValue = if (unlocked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer,
        animationSpec = motion.defaultEffectsSpec(),
        label = "lockContent",
    )
    val swell by animateFloatAsState(
        targetValue = if (promptActive && !unlocked) 1.06f else 1f,
        animationSpec = motion.slowSpatialSpec(),
        label = "lockSwell",
    )

    val compactHeight = isCompactHeight()
    val heroSize = if (compactHeight) 104.dp else 168.dp
    val iconSize = if (compactHeight) 44.dp else 64.dp
    val sectionSpacing = if (compactHeight) 16.dp else 32.dp

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                // The only screen without a Scaffold, so nothing else applies the
                // system-bar insets (edge-to-edge is enforced from API 35).
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(if (compactHeight) 20.dp else 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MorphingShape(
            polygons = if (unlocked) success else idle,
            color = container,
            holdMillis = if (promptActive) 700L else 1800L,
            rotationStepDegrees = 30f,
            fast = promptActive || unlocked,
            modifier =
                Modifier
                    .size(heroSize)
                    .graphicsLayer {
                        scaleX = swell
                        scaleY = swell
                    }.clearAndSetSemantics { },
        ) {
            AnimatedContent(
                targetState = unlocked,
                transitionSpec = {
                    (
                        fadeIn(
                            motion.defaultEffectsSpec(),
                        ) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.5f)
                    ) togetherWith
                        (fadeOut(motion.fastEffectsSpec()) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.5f))
                },
                label = "lockGlyph",
            ) { done ->
                Icon(
                    imageVector = if (done) Icons.Filled.Check else Icons.Filled.Fingerprint,
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
        Spacer(Modifier.height(sectionSpacing))
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.headlineLargeEmphasized,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.screenHeading(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.app_lock_locked_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(sectionSpacing))
        val height = ButtonDefaults.MediumContainerHeight
        Button(
            onClick = { if (!unlocked) onUnlockClick() },
            shapes = ButtonDefaults.shapesFor(height),
            contentPadding = ButtonDefaults.contentPaddingFor(height, hasStartIcon = true),
            modifier = Modifier.heightIn(min = height),
        ) {
            Icon(
                imageVector = Icons.Filled.LockOpen,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
            )
            Spacer(Modifier.size(ButtonDefaults.iconSpacingFor(height)))
            Text(stringResource(R.string.app_lock_unlock))
        }
    }
}

@Preview(name = "Lock idle light", showBackground = true, widthDp = 360, heightDp = 720)
@Composable
private fun LockIdleLightPreview() {
    FastMaskTheme(darkTheme = false) { LockContent({}, promptActive = false, unlocked = false) }
}

@Preview(name = "Lock prompt dark", showBackground = true, widthDp = 360, heightDp = 720)
@Composable
private fun LockPromptDarkPreview() {
    FastMaskTheme(darkTheme = true) { LockContent({}, promptActive = true, unlocked = false) }
}

@Preview(name = "Lock success light", showBackground = true, widthDp = 360, heightDp = 720)
@Composable
private fun LockSuccessLightPreview() {
    FastMaskTheme(darkTheme = false) { LockContent({}, promptActive = false, unlocked = true) }
}
