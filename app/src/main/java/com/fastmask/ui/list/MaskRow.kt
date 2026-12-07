package com.fastmask.ui.list

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.adaptive.maskAddressDragSource
import com.fastmask.ui.adaptive.onSecondaryClick
import com.fastmask.ui.components.expressive.MaskAvatar
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.StateChip
import com.fastmask.ui.components.expressive.segmentedShape
import com.fastmask.ui.components.expressive.labelRes
import com.fastmask.ui.util.RelativeTime
import com.fastmask.ui.util.RelativeTimeBuckets

private const val CompactRowFontScale = 1.3f

/** Below this row width the trailing time / chip moves under the address (a 411 dp phone's row is ~379 dp). */
private val NarrowRowWidth = 360.dp

internal const val HIGHLIGHT_HOLD_MS = 1_600L

@Composable
internal fun MaskRow(
    email: MaskedEmail,
    index: Int,
    count: Int,
    nowSec: Long,
    highlighted: Boolean,
    onOpen: (MaskedEmail) -> Unit,
    onCopy: (MaskedEmail) -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onToggleState: ((MaskedEmail) -> Unit)? = null,
    onRequestArchive: ((MaskedEmail) -> Unit)? = null,
) {
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.list_copy_action)
    val stateLabel = stringResource(email.state.labelRes)
    // Key on the coarse bucket, not raw nowSec: a refresh must not re-run ICU formatting for rows whose bucket did not change.
    val timeBucket = remember(email.lastActivityAt, nowSec) {
        RelativeTimeBuckets.of(email.lastActivityAt?.epochSecond, nowSec)
    }
    val timeLabel = remember(timeBucket, context) {
        RelativeTime.format(context, timeBucket)
    }
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val domain = email.siteHost
    val note = email.description?.takeIf { it.isNotBlank() }
    val largeFont = LocalDensity.current.fontScale >= CompactRowFontScale

    val highlightAlpha by animateFloatAsState(
        targetValue = if (highlighted) 0.55f else 0f,
        animationSpec = MaterialTheme.motionScheme.slowEffectsSpec(),
        label = "justCreated",
    )
    val highlightColor = MaterialTheme.colorScheme.primaryContainer
    val restingShape = segmentedShape(index, count)

    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    var contextMenuExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier) {
    // The timestamp / state chip beside the address leave it a few characters on a narrow row
    // (a 360 dp phone, the foldable's list pane) or at a large font ("sha…"). Then they move
    // under the address and the address gets the row's full width.
    val compact = largeFont || maxWidth < NarrowRowWidth
    val supporting = listOfNotNull(
        note,
        domain,
        stateLabel.takeIf { compact && email.state != EmailState.ENABLED },
        timeLabel.takeIf { compact },
    ).joinToString(" · ")
    SegmentedRow(
        index = index,
        count = count,
        onClick = { onOpen(email) },
        containerColor = containerColor,
        modifier = Modifier
            .onSecondaryClick { contextMenuExpanded = true }
            .maskAddressDragSource(email.email)
            .drawWithContent {
                drawContent()
                if (highlightAlpha > 0.001f) {
                    drawOutline(
                        outline = restingShape.createOutline(size, layoutDirection, this),
                        color = highlightColor,
                        alpha = highlightAlpha,
                    )
                }
            }
            // The avatar's color is the only visual cue for the state; say it.
            .semantics {
                stateDescription = stateLabel
                if (selected) semanticsSelected = true
            },
        leading = {
            MaskAvatar(
                seedText = email.avatarSeed,
                state = email.state,
                size = 40.dp,
            )
        },
        supporting = if (supporting.isNotEmpty()) {
            {
                Text(
                    text = supporting,
                    maxLines = when {
                        largeFont -> 3
                        compact -> 2
                        else -> 1
                    },
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            null
        },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!compact && email.state == EmailState.ENABLED) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = mutedColor,
                    )
                } else if (!compact) {
                    // The row already announces its state; the chip is the
                    // sighted user's non-colour cue only.
                    Box(Modifier.clearAndSetSemantics { }) { StateChip(email.state) }
                }
                ActionTooltip(label = copyLabel) {
                    IconButton(onClick = { onCopy(email) }) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = copyLabel,
                        )
                    }
                }
            }
        },
        headline = {
            // The address is the row's identity. Masks sharing a long prefix differ at the end of
            // the local part, so a local part that does not fit is cut in the middle, never at the
            // end, and the @domain keeps its own line. Semantics carry the plain address (the drawn
            // text has wrap hints and maybe an ellipsis) and expose the real layout for tests.
            var addressLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
            Column(
                modifier = Modifier.clearAndSetSemantics {
                    text = AnnotatedString(email.email)
                    getTextLayoutResult { results ->
                        addressLayout?.let { results.add(it); true } ?: false
                    }
                },
            ) {
                MiddleTruncatedText(
                    text = email.localPart,
                    maxLines = if (largeFont) 3 else 1,
                    display = ::joinedLocal,
                    onTextLayout = { addressLayout = it },
                )
                if (email.domainPart.isNotEmpty()) {
                    Text(
                        text = "@" + email.domainPart,
                        color = mutedColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
    )

    DropdownMenu(
        expanded = contextMenuExpanded,
        onDismissRequest = { contextMenuExpanded = false },
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.email_detail_copy_email)) },
            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
            onClick = {
                contextMenuExpanded = false
                onCopy(email)
            },
        )
        if (email.state != EmailState.DELETED && onToggleState != null) {
            val isActive = email.state.isActive
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (isActive) R.string.context_disable_mask else R.string.context_enable_mask,
                        ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (isActive) Icons.Filled.Block else Icons.Filled.CheckCircle,
                        contentDescription = null,
                    )
                },
                onClick = {
                    contextMenuExpanded = false
                    onToggleState(email)
                },
            )
        }
        if (email.state != EmailState.DELETED && onRequestArchive != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.email_detail_delete)) },
                leadingIcon = { Icon(Icons.Filled.Archive, contentDescription = null) },
                onClick = {
                    contextMenuExpanded = false
                    onRequestArchive(email)
                },
            )
        }
    }
    }
}
