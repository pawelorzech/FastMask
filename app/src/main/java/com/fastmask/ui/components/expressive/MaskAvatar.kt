package com.fastmask.ui.components.expressive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.theme.FastMaskTheme

private class RoundedPolygonShape(private val polygon: RoundedPolygon) : Shape {
    private var cachedSize: Size = Size.Unspecified
    private var cachedOutline: Outline.Generic? = null

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline = synchronized(this) {
        val existing = cachedOutline
        if (existing != null && size == cachedSize) {
            existing
        } else {
            val path = polygon.toPath().asComposePath()
            val matrix = Matrix().apply { scale(size.width, size.height) }
            path.transform(matrix)
            Outline.Generic(path).also {
                cachedSize = size
                cachedOutline = it
            }
        }
    }
}

private val MaskAvatarPolygons: List<RoundedPolygon> = listOf(
    MaterialShapes.Cookie4Sided,
    MaterialShapes.Clover4Leaf,
    MaterialShapes.Cookie9Sided,
    MaterialShapes.Pentagon,
    MaterialShapes.Gem,
    MaterialShapes.Flower,
    MaterialShapes.Cookie6Sided,
    MaterialShapes.Triangle,
)

internal val MaskAvatarShapes: List<Shape> = MaskAvatarPolygons.map(::RoundedPolygonShape)

internal fun maskAvatarShapeIndex(seedText: String, shapeCount: Int): Int =
    Math.floorMod(seedText.hashCode(), shapeCount)

internal fun maskAvatarInitial(seedText: String): String =
    seedText.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "?"

/** Decorative, no semantics of its own: pair it with a [StateChip] or text for the state. */
@Composable
fun MaskAvatar(
    seedText: String,
    state: EmailState,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
) {
    val shape = MaskAvatarShapes[maskAvatarShapeIndex(seedText, MaskAvatarShapes.size)]
    val pair = state.statusColors()
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(pair.container)
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = maskAvatarInitial(seedText),
            color = pair.content,
            style = MaterialTheme.typography.titleMediumEmphasized,
            // The initial lives in a fixed 40 dp shape: sized in dp, so the system font scale does not outgrow it.
            fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun MaskAvatarPreview() {
    FastMaskTheme {
        Row(Modifier.padding(8.dp)) {
            listOf("github.com", "amazon.pl", "news.ycombinator.com", "x.com", "nib.app").forEach {
                MaskAvatar(it, EmailState.ENABLED, Modifier.padding(4.dp))
            }
        }
    }
}
