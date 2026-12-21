package com.fastmask.ui.list

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.fastmask.R

internal class FabScrollState {
    var scrollingUp by mutableStateOf(true)
        private set

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (available.y < -SCROLL_SLOP) scrollingUp = false
            else if (available.y > SCROLL_SLOP) scrollingUp = true
            return Offset.Zero
        }
    }

    private companion object {
        const val SCROLL_SLOP = 4f
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CreateFab(
    extended: Boolean,
    onNewMask: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val createDescription = stringResource(R.string.email_list_create_description)
    val newLabel = stringResource(R.string.email_list_create_fab)

    val motion = MaterialTheme.motionScheme
    val colorScheme = MaterialTheme.colorScheme
    val labelTextDescription = if (extended) newLabel else createDescription

    Surface(
        onClick = onNewMask,
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.primaryContainer,
        contentColor = colorScheme.onPrimaryContainer,
        shadowElevation = 6.dp,
        tonalElevation = 6.dp,
        modifier = modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 56.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = labelTextDescription
            },
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
            )

            AnimatedVisibility(
                visible = extended,
                enter = expandHorizontally(
                    animationSpec = motion.defaultSpatialSpec(),
                    expandFrom = Alignment.Start,
                ) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkHorizontally(
                    animationSpec = motion.fastSpatialSpec(),
                    shrinkTowards = Alignment.Start,
                ) + fadeOut(motion.fastEffectsSpec()),
            ) {
                // Label is cleared from semantics so the button's accessible name comes
                // solely from its contentDescription (WCAG 2.5.3 Label in Name).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clearAndSetSemantics { },
                ) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = newLabel,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                    Spacer(Modifier.width(4.dp))
                }
            }
        }
    }
}
