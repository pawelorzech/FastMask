package com.fastmask.ui.components

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal const val PRESENTATION_MIN_FONT_SP = 30f
internal const val PRESENTATION_MAX_FONT_SP = 60f
internal const val PRESENTATION_DEFAULT_FONT_SP = 48f
private const val PRESENTATION_COPIED_FEEDBACK_MS = 1_800L
private const val PRESENTATION_SHORT_HEIGHT_DP = 480
private val PRESENTATION_SHORT_STAGE_HEIGHT = 260.dp

/** Light modules around the symbol that the QR spec requires for a reliable scan. */
private const val QR_QUIET_ZONE_MODULES = 4

enum class PresentationMode {
    LARGE,
    PHONETIC,
    QR,
}

@Composable
fun MaskPresentationDialog(
    email: MaskedEmail,
    onCopyEmail: (String) -> Boolean,
    onDismiss: () -> Unit,
    initialMode: PresentationMode = PresentationMode.LARGE,
) {
    var mode by rememberSaveable(email.id) { mutableStateOf(initialMode) }
    var fontSizeSp by rememberSaveable(email.id) { mutableFloatStateOf(PRESENTATION_DEFAULT_FONT_SP) }
    var includeMailto by rememberSaveable(email.id) { mutableStateOf(false) }

    val haptic = LocalHapticFeedback.current
    var copyNonce by remember(email.id) { mutableIntStateOf(0) }
    var copied by remember(email.id) { mutableStateOf(false) }
    LaunchedEffect(email.id, copyNonce) {
        if (copyNonce > 0) {
            copied = true
            delay(PRESENTATION_COPIED_FEEDBACK_MS)
            copied = false
        }
    }

    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Phone landscape: the fixed controls leave the stage no height, so the whole page scrolls.
    val isShort = LocalConfiguration.current.screenHeightDp < PRESENTATION_SHORT_HEIGHT_DP
    val pageScroll = rememberScrollState()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .then(if (isShort) Modifier.verticalScroll(pageScroll) else Modifier)
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PresentationTopBar(
                    subtitle = email.siteHost ?: email.domainPart.ifEmpty { email.email },
                    onDismiss = onDismiss,
                    modifier = if (isLandscape) Modifier.fillMaxWidth() else Modifier.readableWidth(ContentWidth.Form),
                )

                Spacer(modifier = Modifier.height(8.dp))

                PresentationModeSwitcher(
                    selectedMode = mode,
                    onSelectMode = { mode = it },
                )

                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .then(if (isShort) Modifier.height(PRESENTATION_SHORT_STAGE_HEIGHT) else Modifier.weight(1f))
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = { fadeIn() togetherWith fadeOut() },
                        label = "presentationMode",
                        modifier = Modifier.fillMaxSize(),
                    ) { activeMode ->
                        when (activeMode) {
                            PresentationMode.LARGE -> LargeAddressStage(
                                email = email,
                                fontSizeSp = fontSizeSp,
                                isLandscape = isLandscape,
                            )

                            PresentationMode.PHONETIC -> PhoneticStage(
                                address = email.email,
                            )

                            PresentationMode.QR -> QrStage(
                                address = email.email,
                                includeMailto = includeMailto,
                                onToggleMailto = { includeMailto = it },
                            )
                        }
                    }
                }

                if (mode == PresentationMode.LARGE) {
                    Spacer(modifier = Modifier.height(12.dp))
                    TextSizeSliderCard(
                        fontSizeSp = fontSizeSp,
                        onFontSizeChange = { fontSizeSp = it.coerceIn(PRESENTATION_MIN_FONT_SP, PRESENTATION_MAX_FONT_SP) },
                        modifier = if (isLandscape) Modifier.fillMaxWidth() else Modifier.readableWidth(ContentWidth.Form),
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                PresentationCopyButton(
                    copied = copied,
                    onClick = {
                        if (onCopyEmail(email.email)) {
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            copyNonce++
                        }
                    },
                    modifier = if (isLandscape) Modifier.fillMaxWidth() else Modifier.readableWidth(ContentWidth.Form),
                )
            }
        }
    }
}

@Composable
private fun PresentationTopBar(
    subtitle: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onDismiss,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.action_close),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun PresentationModeSwitcher(
    selectedMode: PresentationMode,
    onSelectMode: (PresentationMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val switcherDesc = stringResource(R.string.presentation_mode_label)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.semantics { contentDescription = switcherDesc },
    ) {
        Row(
            modifier = Modifier
                .padding(4.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PresentationModeTab(
                label = stringResource(R.string.presentation_mode_large),
                selected = selectedMode == PresentationMode.LARGE,
                onClick = { onSelectMode(PresentationMode.LARGE) },
            )
            PresentationModeTab(
                label = stringResource(R.string.presentation_mode_phonetic),
                selected = selectedMode == PresentationMode.PHONETIC,
                onClick = { onSelectMode(PresentationMode.PHONETIC) },
            )
            PresentationModeTab(
                label = stringResource(R.string.presentation_mode_qr),
                selected = selectedMode == PresentationMode.QR,
                onClick = { onSelectMode(PresentationMode.QR) },
            )
        }
    }
}

@Composable
private fun PresentationModeTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(containerColor)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
        )
    }
}

@Composable
private fun LargeAddressStage(
    email: MaskedEmail,
    fontSizeSp: Float,
    isLandscape: Boolean,
) {
    val scrollState = rememberScrollState()
    val widthModifier = if (isLandscape) {
        Modifier.fillMaxWidth()
    } else {
        Modifier.readableWidth(ContentWidth.Form)
    }
    val baseStyle = MaterialTheme.typography.displaySmallEmphasized

    Box(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState),
        contentAlignment = Alignment.Center,
    ) {
        SelectionContainer {
            Column(
                modifier = widthModifier
                    .padding(horizontal = 8.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = email.localPart,
                    style = baseStyle.copy(
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp * 1.15f).sp,
                        fontWeight = FontWeight.Bold,
                        lineBreak = LineBreak.Simple,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("presentation_large_local"),
                )
                if (email.domainPart.isNotEmpty()) {
                    Text(
                        text = "@${email.domainPart}",
                        style = MaterialTheme.typography.headlineSmall.copy(
                            lineBreak = LineBreak.Simple,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PhoneticStage(address: String) {
    val tokens = remember(address) { NatoPhonetic.spell(address) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .readableWidth(ContentWidth.Form)
            .testTag("presentation_phonetic_list"),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(
            items = tokens,
            key = { index, token -> "$index-${token.character}" },
        ) { _, token ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = token.character.toString(),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        text = token.word,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun QrStage(
    address: String,
    includeMailto: Boolean,
    onToggleMailto: (Boolean) -> Unit,
) {
    val payload = remember(address, includeMailto) {
        QrCodeMatrix.payload(address, includeMailto)
    }
    val matrix = remember(payload) {
        QrCodeMatrix.encode(payload, includeMailto = false)
    }
    val qrDesc = stringResource(R.string.presentation_qr_code_cd, payload)
    val scrollState = rememberScrollState()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .readableWidth(ContentWidth.Form),
        contentAlignment = Alignment.Center,
    ) {
        val compact = maxHeight < 340.dp
        val cardPadding = if (compact) 14.dp else 20.dp
        val qrSize = minOf(
            220.dp,
            (maxWidth - cardPadding * 2 - 16.dp).coerceAtLeast(120.dp),
            (maxHeight - 136.dp).coerceAtLeast(120.dp),
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(vertical = if (compact) 4.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp, Alignment.CenterVertically),
        ) {
            // Always render a high-contrast light quiet zone even in dark theme so scanners read reliably.
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color.White,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 1.dp,
                modifier = Modifier.testTag("presentation_qr_card"),
            ) {
                Box(modifier = Modifier.padding(cardPadding)) {
                    Canvas(
                        modifier = Modifier
                            .size(qrSize)
                            .testTag("presentation_qr_canvas")
                            .semantics { contentDescription = qrDesc },
                    ) {
                        drawRect(color = Color.White)
                        val cellWidth = size.width / (matrix.size + 2 * QR_QUIET_ZONE_MODULES)
                        val cellHeight = size.height / (matrix.size + 2 * QR_QUIET_ZONE_MODULES)
                        for (y in 0 until matrix.size) {
                            for (x in 0 until matrix.size) {
                                if (matrix[x, y]) {
                                    drawRect(
                                        color = Color.Black,
                                        topLeft = Offset(
                                            (x + QR_QUIET_ZONE_MODULES) * cellWidth,
                                            (y + QR_QUIET_ZONE_MODULES) * cellHeight,
                                        ),
                                        size = Size(cellWidth + 0.5f, cellHeight + 0.5f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Text(
                text = payload,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("presentation_qr_payload"),
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .toggleable(
                        value = includeMailto,
                        role = Role.Switch,
                        onValueChange = onToggleMailto,
                    ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = if (compact) 6.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.presentation_qr_mailto_toggle),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Switch(
                        checked = includeMailto,
                        onCheckedChange = null,
                    )
                }
            }
        }
    }
}

@Composable
private fun TextSizeSliderCard(
    fontSizeSp: Float,
    onFontSizeChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sliderLabel = stringResource(R.string.presentation_text_size)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = sliderLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.presentation_text_size_sp, fontSizeSp.roundToInt()),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("presentation_font_size_value"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "A",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val sliderState = rememberSliderState(
                    fontSizeSp,
                    0,
                    PRESENTATION_MIN_FONT_SP..PRESENTATION_MAX_FONT_SP,
                )
                LaunchedEffect(fontSizeSp) {
                    if (sliderState.value != fontSizeSp) {
                        sliderState.value = fontSizeSp
                    }
                }
                Slider(
                    state = sliderState,
                    onValueChange = { value ->
                        sliderState.value = value
                        onFontSizeChange(value)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("presentation_font_size_slider")
                        .semantics { contentDescription = sliderLabel },
                )
                Text(
                    text = "A",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PresentationCopyButton(
    copied: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height),
        shape = CircleShape,
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ButtonDefaults.iconSpacingFor(height)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (copied) Icons.Filled.Check else Icons.Filled.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
            )
            Text(
                text = stringResource(
                    if (copied) R.string.email_detail_copied else R.string.email_detail_copy_email,
                ),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.politeLiveRegion(),
            )
        }
    }
}
