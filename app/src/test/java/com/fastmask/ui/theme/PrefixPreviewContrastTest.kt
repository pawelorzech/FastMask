package com.fastmask.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class PrefixPreviewContrastTest {

    private val allPalettes: List<Pair<String, ColorScheme>> = listOf(
        "AmberLight" to AmberLight,
        "AmberDark" to AmberDark,
        "InkLight" to InkLight,
        "InkDark" to InkDark,
        "SageLight" to SageLight,
        "SageDark" to SageDark,
        "PlumLight" to PlumLight,
        "PlumDark" to PlumDark,
        "CobaltLight" to CobaltLight,
        "CobaltDark" to CobaltDark,
    )

    @Test
    fun defaultPrefixDialogPreviewMeetsWcagAaAcrossAllPalettes() {
        for ((name, scheme) in allPalettes) {
            // DefaultPrefixDialog renders primaryContainer at 0.45f alpha over AlertDialogDefaults.containerColor (surfaceContainerHigh).
            val previewBackground = scheme.primaryContainer.copy(alpha = 0.45f)
                .compositeOver(scheme.surfaceContainerHigh)

            val placeholderRatio = contrastRatio(scheme.onSurfaceVariant, previewBackground)
            assertTrue(
                "$name: DefaultPrefixDialog placeholder/suffix (onSurfaceVariant) contrast was $placeholderRatio, expected >= $WCAG_AA_NORMAL_TEXT",
                placeholderRatio >= WCAG_AA_NORMAL_TEXT,
            )

            val typedPrefixRatio = contrastRatio(scheme.onPrimaryContainer, previewBackground)
            assertTrue(
                "$name: DefaultPrefixDialog typed prefix (onPrimaryContainer) contrast was $typedPrefixRatio, expected >= $WCAG_AA_NORMAL_TEXT",
                typedPrefixRatio >= WCAG_AA_NORMAL_TEXT,
            )

            val labelRatio = contrastRatio(scheme.primary, previewBackground)
            assertTrue(
                "$name: DefaultPrefixDialog Preview label (primary) contrast was $labelRatio, expected >= $WCAG_AA_NORMAL_TEXT",
                labelRatio >= WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    @Test
    fun createPreviewCardMeetsWcagAaAcrossAllPalettes() {
        for ((name, scheme) in allPalettes) {
            val previewBackground = scheme.primaryContainer

            val foregroundRatio = contrastRatio(scheme.onPrimaryContainer, previewBackground)
            assertTrue(
                "$name: PreviewCard label/placeholder/prefix (onPrimaryContainer) contrast was $foregroundRatio, expected >= $WCAG_AA_NORMAL_TEXT",
                foregroundRatio >= WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val compositedForeground = foreground.compositeOver(background)
        val l1 = compositedForeground.luminance().toDouble()
        val l2 = background.luminance().toDouble()
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private companion object {
        const val WCAG_AA_NORMAL_TEXT = 4.5
    }
}
