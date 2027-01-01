package com.fastmask.ui.list

import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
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
import com.fastmask.domain.model.RowMetadataField
import com.fastmask.domain.model.RowTapAction
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.adaptive.maskAddressDragSource
import com.fastmask.ui.adaptive.onSecondaryClick
import com.fastmask.ui.components.expressive.MaskAvatar
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.segmentedShape
import com.fastmask.ui.components.expressive.labelRes
import com.fastmask.ui.util.RelativeTime
import com.fastmask.ui.util.RelativeTimeBucket
import com.fastmask.ui.util.RelativeTimeBuckets

private const val CompactRowFontScale = 1.3f

internal const val HIGHLIGHT_HOLD_MS = 1_600L

private const val CopiedCheckMs = 1_200L

private enum class MaskRowLeadingState {
    CHECKED,
    UNCHECKED,
    PENDING,
    AVATAR,
}

@Composable
internal fun MaskRow(
    email: MaskedEmail,
    index: Int,
    count: Int,
    nowSec: Long,
    highlighted: Boolean,
    onOpen: (MaskedEmail) -> Unit,
    onCopy: (MaskedEmail) -> Boolean,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    isChecked: Boolean = false,
    isPinned: Boolean = false,
    isPending: Boolean = false,
    rowTapAction: RowTapAction = RowTapAction.DEFAULT,
    visibleRowMetadata: Set<RowMetadataField> = RowMetadataField.DEFAULT,
    onLongClick: ((MaskedEmail) -> Unit)? = null,
    onToggleSelection: ((MaskedEmail) -> Unit)? = null,
    onTogglePin: ((MaskedEmail) -> Unit)? = null,
    onToggleState: ((MaskedEmail) -> Unit)? = null,
    onRequestArchive: ((MaskedEmail) -> Unit)? = null,
    onPresent: ((MaskedEmail) -> Unit)? = null,
) {
    // Key on the coarse bucket, not raw nowSec: a refresh must not re-run ICU formatting for rows whose bucket did not change.
    val timeBucket = remember(email.lastActivityAt, nowSec) {
        RelativeTimeBuckets.of(email.lastActivityAt?.epochSecond, nowSec)
    }
    MaskRow(
        email = email,
        index = index,
        count = count,
        timeBucket = timeBucket,
        highlighted = highlighted,
        onOpen = onOpen,
        onCopy = onCopy,
        modifier = modifier,
        selected = selected,
        selectionMode = selectionMode,
        isChecked = isChecked,
        isPinned = isPinned,
        isPending = isPending,
        rowTapAction = rowTapAction,
        visibleRowMetadata = visibleRowMetadata,
        onLongClick = onLongClick,
        onToggleSelection = onToggleSelection,
        onTogglePin = onTogglePin,
        onToggleState = onToggleState,
        onRequestArchive = onRequestArchive,
        onPresent = onPresent,
    )
}

@Composable
internal fun MaskRow(
    email: MaskedEmail,
    index: Int,
    count: Int,
    timeBucket: RelativeTimeBucket,
    highlighted: Boolean,
    onOpen: (MaskedEmail) -> Unit,
    onCopy: (MaskedEmail) -> Boolean,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    isChecked: Boolean = false,
    isPinned: Boolean = false,
    isPending: Boolean = false,
    rowTapAction: RowTapAction = RowTapAction.DEFAULT,
    visibleRowMetadata: Set<RowMetadataField> = RowMetadataField.DEFAULT,
    onLongClick: ((MaskedEmail) -> Unit)? = null,
    onToggleSelection: ((MaskedEmail) -> Unit)? = null,
    onTogglePin: ((MaskedEmail) -> Unit)? = null,
    onToggleState: ((MaskedEmail) -> Unit)? = null,
    onRequestArchive: ((MaskedEmail) -> Unit)? = null,
    onPresent: ((MaskedEmail) -> Unit)? = null,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val copyLabel = stringResource(R.string.list_copy_action)
    val openDetailsLabel = stringResource(R.string.row_action_open_details)
    val selectLabel = stringResource(R.string.list_selection_select)
    val moreActionsLabel = stringResource(R.string.list_more_actions)
    val stateLabel = stringResource(email.state.labelRes)
    val workingLabel = stringResource(R.string.state_working)
    val effectivePinned = isPinned && email.state != EmailState.DELETED
    val pinnedStateLabel = stringResource(R.string.filter_pinned)
    val maskStateDescription = when {
        isPending -> workingLabel
        effectivePinned -> "$pinnedStateLabel, $stateLabel"
        else -> stateLabel
    }
    val showOverflowMenu = rowTapAction == RowTapAction.COPY_EMAIL ||
        (email.state != EmailState.DELETED &&
            (onPresent != null || onTogglePin != null || onToggleState != null || onRequestArchive != null))
    val presentActionLabel = if (email.state != EmailState.DELETED && onPresent != null) {
        stringResource(R.string.action_show_full_screen)
    } else {
        null
    }
    val pinActionLabel = if (email.state != EmailState.DELETED && onTogglePin != null) {
        stringResource(if (effectivePinned) R.string.action_unpin else R.string.action_pin)
    } else {
        null
    }
    val toggleActionLabel = if (email.state != EmailState.DELETED && onToggleState != null) {
        stringResource(
            if (email.state.isActive) R.string.context_disable_mask else R.string.context_enable_mask,
        )
    } else {
        null
    }
    val archiveActionLabel = if (email.state != EmailState.DELETED && onRequestArchive != null) {
        stringResource(R.string.email_detail_delete)
    } else {
        null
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

    val containerColor = if (isChecked || selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    var contextMenuExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(selectionMode) {
        if (selectionMode) {
            contextMenuExpanded = false
        }
    }
    // The copy button says "done": a check for a moment after a copy that the clipboard accepted.
    var justCopied by remember { mutableStateOf(false) }
    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(CopiedCheckMs)
            justCopied = false
        }
    }

    Box(modifier = modifier) {
    // State and time always sit under the address, never beside it: a trailing slot that is a time on one row and a
    // chip of another width on the next made the same address wrap differently from row to row. The domain comes
    // first: it says more about the mask than a free-text note, and a long note is the part that gets cut.
    val supporting = listOfNotNull(
        domain.takeIf { RowMetadataField.DOMAIN in visibleRowMetadata },
        stateLabel.takeIf { RowMetadataField.STATE in visibleRowMetadata && email.state != EmailState.ENABLED },
        // A mask that never received mail has no "last message": the time shown is its creation, and says so.
        if (RowMetadataField.TIME in visibleRowMetadata) {
            if (email.lastMessageAt == null) stringResource(R.string.create_email_created, timeLabel) else timeLabel
        } else {
            null
        },
        note.takeIf { RowMetadataField.NOTE in visibleRowMetadata },
    ).joinToString(" · ")
    SegmentedRow(
        index = index,
        count = count,
        onClick = if (!selectionMode) {
            {
                when (rowTapAction) {
                    RowTapAction.COPY_EMAIL -> if (onCopy(email)) justCopied = true
                    RowTapAction.OPEN_DETAILS -> onOpen(email)
                }
            }
        } else {
            null
        },
        onLongClick = if (!selectionMode && onLongClick != null) {
            {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick(email)
            }
        } else {
            null
        },
        onLongClickLabel = if (!selectionMode && onLongClick != null) selectLabel else null,
        checked = isChecked,
        onCheckedChange = if (selectionMode) {
            { onToggleSelection?.invoke(email) }
        } else {
            null
        },
        toggleRole = Role.Checkbox,
        containerColor = containerColor,
        modifier = Modifier
            .then(
                if (!selectionMode) {
                    Modifier
                        .onSecondaryClick { contextMenuExpanded = true }
                        .maskAddressDragSource(email.email)
                } else {
                    Modifier
                },
            )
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
            // The avatar's color is the only visual cue for the state; say it in normal mode.
            // In selection mode, SegmentedRow's Role.Checkbox toggleable semantics announce checked state,
            // while maskStateDescription is merged as accessible text in headline so pinned/state remain
            // announced without forcing a non-null supporting slot (which changes minHeight).
            .then(
                if (!selectionMode) {
                    Modifier.semantics {
                        stateDescription = maskStateDescription
                        if (selected) semanticsSelected = true
                        val actions = buildList {
                            add(
                                CustomAccessibilityAction(openDetailsLabel) {
                                    onOpen(email)
                                    true
                                },
                            )
                            if (presentActionLabel != null && onPresent != null) {
                                add(
                                    CustomAccessibilityAction(presentActionLabel) {
                                        onPresent(email)
                                        true
                                    },
                                )
                            }
                            if (pinActionLabel != null && onTogglePin != null) {
                                add(
                                    CustomAccessibilityAction(pinActionLabel) {
                                        onTogglePin(email)
                                        true
                                    },
                                )
                            }
                            if (!isPending && toggleActionLabel != null && onToggleState != null) {
                                add(
                                    CustomAccessibilityAction(toggleActionLabel) {
                                        onToggleState(email)
                                        true
                                    },
                                )
                            }
                            if (!isPending && archiveActionLabel != null && onRequestArchive != null) {
                                add(
                                    CustomAccessibilityAction(archiveActionLabel) {
                                        onRequestArchive(email)
                                        true
                                    },
                                )
                            }
                        }
                        if (actions.isNotEmpty()) {
                            customActions = actions
                        }
                    }
                } else {
                    Modifier
                },
            ),
        leading = {
            val leadingState = when {
                selectionMode && isChecked -> MaskRowLeadingState.CHECKED
                selectionMode -> MaskRowLeadingState.UNCHECKED
                isPending -> MaskRowLeadingState.PENDING
                else -> MaskRowLeadingState.AVATAR
            }
            val motion = MaterialTheme.motionScheme
            val leadingEffects = motion.fastEffectsSpec<Float>()
            val leadingSpatial = motion.fastSpatialSpec<Float>()

            // Keep the exact 40 dp footprint clipped so toggling selection or pending never shifts row height or wrapping.
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = leadingState,
                    transitionSpec = {
                        (fadeIn(leadingEffects) + scaleIn(leadingSpatial, initialScale = 0.8f)) togetherWith
                            (fadeOut(leadingEffects) + scaleOut(leadingSpatial, targetScale = 0.8f)) using
                            SizeTransform(clip = true)
                    },
                    contentAlignment = Alignment.Center,
                    label = "maskRowLeading",
                ) { state ->
                    when (state) {
                        MaskRowLeadingState.CHECKED -> {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clearAndSetSemantics {}
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                        }

                        MaskRowLeadingState.UNCHECKED -> {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clearAndSetSemantics {},
                                contentAlignment = Alignment.Center,
                            ) {
                                Checkbox(
                                    checked = false,
                                    onCheckedChange = null,
                                )
                            }
                        }

                        MaskRowLeadingState.PENDING -> {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("mask_row_pending_${email.id}"),
                                contentAlignment = Alignment.Center,
                            ) {
                                LoadingIndicator(
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }

                        MaskRowLeadingState.AVATAR -> {
                            MaskAvatar(
                                seedText = email.avatarSeed,
                                state = email.state,
                                size = 40.dp,
                            )
                        }
                    }
                }
            }
        },
        supporting = if (supporting.isNotEmpty()) {
            {
                Text(
                    text = supporting,
                    maxLines = if (largeFont) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            null
        },
        trailing = if (selectionMode) {
            null
        } else {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    if (effectivePinned) {
                        Icon(
                            imageVector = Icons.Filled.PushPin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(end = 2.dp)
                                .size(16.dp),
                        )
                    }
                    ActionTooltip(label = copyLabel) {
                        IconButton(onClick = { if (onCopy(email)) justCopied = true }) {
                            val effects = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
                            val spatial = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
                            AnimatedContent(
                                targetState = justCopied,
                                transitionSpec = {
                                    (fadeIn(effects) + scaleIn(spatial, initialScale = 0.9f)) togetherWith
                                        (fadeOut(effects) + scaleOut(spatial, targetScale = 0.9f))
                                },
                                label = "copyCheck",
                            ) { copied ->
                                Icon(
                                    imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                                    contentDescription = copyLabel,
                                )
                            }
                        }
                    }
                    if (showOverflowMenu) {
                        Box {
                            ActionTooltip(label = moreActionsLabel) {
                                IconButton(onClick = { contextMenuExpanded = true }) {
                                    Icon(
                                        imageVector = Icons.Filled.MoreVert,
                                        contentDescription = moreActionsLabel,
                                    )
                                }
                            }
                            MaskRowContextMenu(
                                expanded = contextMenuExpanded,
                                onDismissRequest = { contextMenuExpanded = false },
                                email = email,
                                isPinned = effectivePinned,
                                isPending = isPending,
                                openDetailsLabel = openDetailsLabel,
                                onOpen = onOpen,
                                selectLabel = selectLabel,
                                onSelect = onLongClick,
                                onCopy = onCopy,
                                presentActionLabel = presentActionLabel,
                                onPresent = onPresent,
                                pinActionLabel = pinActionLabel,
                                onTogglePin = onTogglePin,
                                toggleActionLabel = toggleActionLabel,
                                onToggleState = onToggleState,
                                archiveActionLabel = archiveActionLabel,
                                onRequestArchive = onRequestArchive,
                            )
                        }
                    }
                }
            }
        },
        headline = {
            // The address is the row's identity. Masks sharing a long prefix differ at the end of
            // the local part, so a local part that does not fit is cut in the middle, never at the
            // end, and the @domain keeps its own line. Semantics carry the plain address (the drawn
            // text has wrap hints and maybe an ellipsis) and expose the real layout for tests.
            val addressLayoutRef = remember { arrayOfNulls<TextLayoutResult>(1) }
            Column(
                modifier = Modifier.clearAndSetSemantics {
                    text = AnnotatedString(email.email)
                    getTextLayoutResult { results ->
                        addressLayoutRef[0]?.let { results.add(it); true } ?: false
                    }
                },
            ) {
                MiddleTruncatedText(
                    text = email.localPart,
                    maxLines = if (largeFont) 3 else 1,
                    display = ::joinedLocal,
                    onTextLayout = { addressLayoutRef[0] = it },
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
            if (selectionMode) {
                Spacer(
                    modifier = Modifier.semantics {
                        text = AnnotatedString(maskStateDescription)
                    },
                )
            }
        },
    )

    if (!selectionMode && !showOverflowMenu) {
        MaskRowContextMenu(
            expanded = contextMenuExpanded,
            onDismissRequest = { contextMenuExpanded = false },
            email = email,
            isPinned = effectivePinned,
            isPending = isPending,
            openDetailsLabel = openDetailsLabel,
            onOpen = onOpen,
            selectLabel = selectLabel,
            onSelect = onLongClick,
            onCopy = onCopy,
            presentActionLabel = presentActionLabel,
            onPresent = onPresent,
            pinActionLabel = pinActionLabel,
            onTogglePin = onTogglePin,
            toggleActionLabel = toggleActionLabel,
            onToggleState = onToggleState,
            archiveActionLabel = archiveActionLabel,
            onRequestArchive = onRequestArchive,
        )
    }
    }
}

@Composable
private fun MaskRowContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    email: MaskedEmail,
    isPinned: Boolean,
    isPending: Boolean,
    openDetailsLabel: String,
    onOpen: (MaskedEmail) -> Unit,
    selectLabel: String,
    onSelect: ((MaskedEmail) -> Unit)?,
    onCopy: (MaskedEmail) -> Boolean,
    presentActionLabel: String?,
    onPresent: ((MaskedEmail) -> Unit)?,
    pinActionLabel: String?,
    onTogglePin: ((MaskedEmail) -> Unit)?,
    toggleActionLabel: String?,
    onToggleState: ((MaskedEmail) -> Unit)?,
    archiveActionLabel: String?,
    onRequestArchive: ((MaskedEmail) -> Unit)?,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        DropdownMenuItem(
            text = { Text(openDetailsLabel) },
            leadingIcon = { Icon(Icons.Outlined.Info, contentDescription = null) },
            onClick = {
                onDismissRequest()
                onOpen(email)
            },
        )
        // The way into multi-select for keyboard and mouse; touch and TalkBack also have long-press.
        if (onSelect != null) {
            DropdownMenuItem(
                text = { Text(selectLabel) },
                leadingIcon = { Icon(Icons.Filled.Checklist, contentDescription = null) },
                onClick = {
                    onDismissRequest()
                    onSelect(email)
                },
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.email_detail_copy_email)) },
            leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
            onClick = {
                onDismissRequest()
                onCopy(email)
            },
        )
        if (presentActionLabel != null && onPresent != null) {
            DropdownMenuItem(
                text = { Text(presentActionLabel) },
                leadingIcon = { Icon(Icons.Filled.Fullscreen, contentDescription = null) },
                onClick = {
                    onDismissRequest()
                    onPresent(email)
                },
            )
        }
        if (pinActionLabel != null && onTogglePin != null) {
            DropdownMenuItem(
                text = { Text(pinActionLabel) },
                leadingIcon = {
                    Icon(
                        imageVector = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onTogglePin(email)
                },
            )
        }
        if (toggleActionLabel != null && onToggleState != null) {
            val isActive = email.state.isActive
            DropdownMenuItem(
                text = { Text(toggleActionLabel) },
                enabled = !isPending,
                leadingIcon = {
                    Icon(
                        imageVector = if (isActive) Icons.Filled.Block else Icons.Filled.CheckCircle,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onToggleState(email)
                },
            )
        }
        if (archiveActionLabel != null && onRequestArchive != null) {
            DropdownMenuItem(
                text = { Text(archiveActionLabel) },
                enabled = !isPending,
                leadingIcon = { Icon(Icons.Filled.Archive, contentDescription = null) },
                onClick = {
                    onDismissRequest()
                    onRequestArchive(email)
                },
            )
        }
    }
}
