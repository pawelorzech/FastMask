package com.fastmask.ui.components

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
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
import androidx.compose.material.icons.outlined.Shield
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isFinite
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.fastmask.R
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

internal const val PRESENTATION_MIN_FONT_SP = 30f
internal const val PRESENTATION_MAX_FONT_SP = 60f
internal const val PRESENTATION_DEFAULT_FONT_SP = 48f
private const val PRESENTATION_COPIED_FEEDBACK_MS = 1_800L
private const val PRESENTATION_SHORT_HEIGHT_DP = 480
private const val PRESENTATION_LARGE_FONT_SCALE = 1.3f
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

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isLargeFont = LocalDensity.current.fontScale >= PRESENTATION_LARGE_FONT_SCALE
    // Short viewports (any orientation, e.g. phone landscape or portrait split-screen) and large
    // font scales leave the weighted stage too little height, so the whole page scrolls.
    val usePageScroll = configuration.screenHeightDp < PRESENTATION_SHORT_HEIGHT_DP || isLargeFont
    val pageScroll = rememberScrollState()
    val motion = MaterialTheme.motionScheme
    val stageEnterEffects = motion.defaultEffectsSpec<Float>()
    val stageExitEffects = motion.fastEffectsSpec<Float>()
    val stageEnterSpatial = motion.defaultSpatialSpec<IntOffset>()
    val stageExitSpatial = motion.fastSpatialSpec<IntOffset>()
    val stageSizeSpec = motion.defaultSpatialSpec<IntSize>()
    val sliderExpandSpatial = motion.defaultSpatialSpec<IntSize>()
    val sliderShrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val sliderEnterEffects = motion.defaultEffectsSpec<Float>()
    val sliderExitEffects = motion.fastEffectsSpec<Float>()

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
                    .then(if (usePageScroll) Modifier.verticalScroll(pageScroll) else Modifier)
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
                        .then(
                            if (usePageScroll) {
                                Modifier.heightIn(min = PRESENTATION_SHORT_STAGE_HEIGHT)
                            } else {
                                Modifier.weight(1f)
                            },
                        )
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = mode,
                        transitionSpec = {
                            val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                            val enter = fadeIn(stageEnterEffects) + slideInHorizontally(stageEnterSpatial) { width ->
                                direction * (width / 10)
                            }
                            val exit = fadeOut(stageExitEffects) + slideOutHorizontally(stageExitSpatial) { width ->
                                -direction * (width / 10)
                            }
                            (enter togetherWith exit).using(
                                SizeTransform(clip = false) { _, _ -> stageSizeSpec },
                            )
                        },
                        label = "presentationMode",
                        modifier = if (usePageScroll) Modifier.fillMaxWidth() else Modifier.fillMaxSize(),
                    ) { activeMode ->
                        when (activeMode) {
                            PresentationMode.LARGE -> LargeAddressStage(
                                email = email,
                                fontSizeSp = fontSizeSp,
                                isLandscape = isLandscape,
                                scrollInternally = !usePageScroll,
                            )

                            PresentationMode.PHONETIC -> PhoneticStage(
                                address = email.email,
                                scrollInternally = !usePageScroll,
                            )

                            PresentationMode.QR -> QrStage(
                                address = email.email,
                                includeMailto = includeMailto,
                                onToggleMailto = { includeMailto = it },
                                scrollInternally = !usePageScroll,
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = mode == PresentationMode.LARGE,
                    enter = expandVertically(sliderExpandSpatial) + fadeIn(sliderEnterEffects),
                    exit = shrinkVertically(sliderShrinkSpatial) + fadeOut(sliderExitEffects),
                    label = "presentationTextSizeSlider",
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        TextSizeSliderCard(
                            fontSizeSp = fontSizeSp,
                            onFontSizeChange = { fontSizeSp = it.coerceIn(PRESENTATION_MIN_FONT_SP, PRESENTATION_MAX_FONT_SP) },
                            modifier = if (isLandscape) Modifier.fillMaxWidth() else Modifier.readableWidth(ContentWidth.Form),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                CopyEmailButton(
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
                modifier = Modifier.screenHeading(),
            )
        }
        IconButton(
            onClick = onDismiss,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.action_close),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresentationModeSwitcher(
    selectedMode: PresentationMode,
    onSelectMode: (PresentationMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val switcherDesc = stringResource(R.string.presentation_mode_label)
    Surface(
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier
            .testTag("presentation_mode_switcher")
            .semantics { contentDescription = switcherDesc },
    ) {
        FlowRow(
            modifier = Modifier
                .padding(4.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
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
    val motion = MaterialTheme.motionScheme
    val colorSpec = motion.fastEffectsSpec<Color>()
    val iconSpatial = motion.fastSpatialSpec<IntSize>()
    val iconEffects = motion.fastEffectsSpec<Float>()
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Transparent
        },
        animationSpec = colorSpec,
        label = "presentationTabContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = colorSpec,
        label = "presentationTabContent",
    )

    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(containerColor)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = selected,
            enter = expandHorizontally(iconSpatial) + fadeIn(iconEffects),
            exit = shrinkHorizontally(iconSpatial) + fadeOut(iconEffects),
            label = "presentationTabCheck",
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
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
    scrollInternally: Boolean,
) {
    val scrollState = rememberScrollState()
    val widthModifier = if (isLandscape) {
        Modifier.fillMaxWidth()
    } else {
        Modifier.readableWidth(ContentWidth.Form)
    }
    val baseStyle = MaterialTheme.typography.displaySmallEmphasized

    Box(
        modifier = if (scrollInternally) {
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
        } else {
            Modifier.fillMaxWidth()
        },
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
private fun PhoneticStage(
    address: String,
    scrollInternally: Boolean,
) {
    val tokens = remember(address) { NatoPhonetic.spell(address) }

    if (scrollInternally) {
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
                PhoneticTokenRow(token = token)
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .readableWidth(ContentWidth.Form)
                .padding(vertical = 8.dp)
                .testTag("presentation_phonetic_list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tokens.forEach { token ->
                PhoneticTokenRow(token = token)
            }
        }
    }
}

@Composable
private fun PhoneticTokenRow(token: PhoneticToken) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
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

@Composable
private fun QrStage(
    address: String,
    includeMailto: Boolean,
    onToggleMailto: (Boolean) -> Unit,
    scrollInternally: Boolean,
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
        modifier = (if (scrollInternally) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
            .readableWidth(ContentWidth.Form),
        contentAlignment = Alignment.Center,
    ) {
        val compact = !scrollInternally || maxHeight < 340.dp
        val cardPadding = if (compact) 14.dp else 20.dp
        val maxHeightQr = if (scrollInternally && maxHeight.isFinite) {
            (maxHeight - 136.dp).coerceAtLeast(120.dp)
        } else {
            200.dp
        }
        val qrSize = minOf(
            220.dp,
            (maxWidth - cardPadding * 2 - 16.dp).coerceAtLeast(120.dp),
            maxHeightQr,
        )

        Column(
            modifier = (if (scrollInternally) Modifier.fillMaxSize().verticalScroll(scrollState) else Modifier.fillMaxWidth())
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
                    .testTag("presentation_qr_payload")
                    .politeLiveRegion(),
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .testTag("presentation_qr_mailto_row")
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
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.presentation_qr_mailto_toggle),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = includeMailto,
                        onCheckedChange = null,
                        modifier = Modifier.testTag("presentation_qr_mailto_switch"),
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
    val fontSizeText = stringResource(R.string.presentation_text_size_sp, fontSizeSp.roundToInt())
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
                    text = fontSizeText,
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
                    modifier = Modifier.clearAndSetSemantics {},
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
                        .semantics {
                            contentDescription = sliderLabel
                            stateDescription = fontSizeText
                        },
                )
                Text(
                    text = "A",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
    }
}
