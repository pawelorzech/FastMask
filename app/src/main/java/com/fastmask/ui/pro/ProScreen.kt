package com.fastmask.ui.pro

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.fastmask.R
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.domain.model.ProFeature
import com.fastmask.domain.model.ProStatus
import com.fastmask.domain.repository.ProProduct
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.ShapeBadge
import com.fastmask.ui.theme.FastMaskTheme
import kotlinx.coroutines.launch

private const val PRIVACY_URL = "https://pawelorzech.github.io/FastMask/privacy.html"
private const val TERMS_URL = "https://pawelorzech.github.io/FastMask/terms.html"
private const val PRO_TITLE_REVEAL_SCROLL_DP = 120

@Composable
fun ProScreen(
    onNavigateBack: () -> Unit,
    viewModel: ProViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val activity = context as? Activity
    val haptic = LocalHapticFeedback.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event.haptic) {
                ProHaptic.CONFIRM -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                ProHaptic.REJECT -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
                ProHaptic.NONE -> Unit
            }
            // Own coroutine: showSnackbar suspends until dismissed and must not hold up
            // the next event; the newest outcome replaces the one still on screen.
            val message = resources.getString(event.message)
            snackbarHostState.currentSnackbarData?.dismiss()
            launch { snackbarHostState.showSnackbar(message) }
        }
    }

    // The Play sheet is another activity: coming back is the cue to release a stuck buy button.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onScreenResumed() }

    // Play requires these legal links to work; tell the user when no browser can take the intent.
    val noAppMessage = stringResource(R.string.error_no_app_for_link)
    val scope = rememberCoroutineScope()
    val openLink: (String) -> Unit = { url ->
        val opened = openExternalIntent(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        if (!opened) {
            scope.launch { snackbarHostState.showSnackbar(noAppMessage) }
        }
    }

    ProContent(
        state = uiState,
        snackbarHostState = snackbarHostState,
        celebrate = uiState.celebrate,
        onClose = onNavigateBack,
        onBuy = { activity?.let(viewModel::buy) },
        onRetry = viewModel::loadProduct,
        onRestore = viewModel::restore,
        onOpenLink = openLink,
    )
}

@Composable
internal fun ProContent(
    state: ProUiState,
    snackbarHostState: SnackbarHostState,
    celebrate: Boolean,
    onClose: () -> Unit,
    onBuy: () -> Unit,
    onRetry: () -> Unit,
    onRestore: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val owned = state.status == ProStatus.PRO
    val scroll = rememberScrollState()
    val closeDesc = stringResource(R.string.action_close)
    val area = state.purchaseArea

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val revealPx = with(LocalDensity.current) { PRO_TITLE_REVEAL_SCROLL_DP.dp.toPx() }
    val showBarTitle by remember(revealPx) { derivedStateOf { scroll.value > revealPx } }
    val barTitleAlpha by animateFloatAsState(
        targetValue = if (showBarTitle) 1f else 0f,
        animationSpec = motion.defaultEffectsSpec(),
        label = "proBarTitle",
    )
    val liftOffsetPx = with(LocalDensity.current) { 8.dp.toPx() }
    val barTitleLiftPx by animateFloatAsState(
        targetValue = if (showBarTitle) 0f else liftOffsetPx,
        animationSpec = motion.defaultSpatialSpec(),
        label = "proBarTitleLift",
    )
    val headlineSlideIn = motion.defaultSpatialSpec<IntOffset>()
    val headlineSlideOut = motion.fastSpatialSpec<IntOffset>()
    val sizeSpec = motion.defaultSpatialSpec<IntSize>()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.pro_title),
                        modifier =
                            Modifier
                                .graphicsLayer {
                                    alpha = barTitleAlpha
                                    translationY = barTitleLiftPx
                                }.clearAndSetSemantics { },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = closeDesc,
                        )
                    }
                },
                colors =
                    TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { paddingValues ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(scroll)
                    .readableWidth(ContentWidth.Form)
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ProHero(celebrate = celebrate)
            Spacer(Modifier.height(8.dp))

            AnimatedContent(
                targetState = owned,
                transitionSpec = {
                    (
                        slideInVertically(headlineSlideIn) { it / 8 } +
                            fadeIn(motion.defaultEffectsSpec())
                    ) togetherWith
                        (
                            slideOutVertically(headlineSlideOut) { -it / 8 } +
                                fadeOut(motion.fastEffectsSpec())
                        ) using
                        SizeTransform(clip = false) { _, _ -> sizeSpec }
                },
                label = "proHeadline",
            ) { isOwned ->
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(if (isOwned) R.string.pro_owned else R.string.pro_title),
                        style = MaterialTheme.typography.displaySmallEmphasized,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier =
                            Modifier
                                .screenHeading()
                                .then(if (isOwned) Modifier.politeLiveRegion() else Modifier),
                    )
                    if (!isOwned) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.pro_subtitle),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))

            val features = ProFeature.entries
            SegmentedGroup(count = features.size) { index ->
                val style = features[index].style
                SegmentedRow(
                    index = index,
                    count = features.size,
                    leading = { ShapeBadge(style.shape, style.icon) },
                    supporting = { Text(stringResource(style.bodyRes)) },
                    headline = { Text(stringResource(style.titleRes)) },
                )
            }

            Spacer(Modifier.height(24.dp))

            AnimatedContent(
                targetState = area,
                transitionSpec = {
                    (
                        fadeIn(
                            motion.defaultEffectsSpec(),
                        ) + scaleIn(motion.defaultSpatialSpec(), initialScale = 0.92f)
                    ) togetherWith
                        (
                            fadeOut(
                                motion.fastEffectsSpec(),
                            ) + scaleOut(motion.fastSpatialSpec(), targetScale = 0.92f)
                        ) using
                        SizeTransform(clip = false) { _, _ -> sizeSpec }
                },
                label = "proPurchaseArea",
            ) { current ->
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    when (current) {
                        PurchaseArea.OWNED ->
                            FilledTonalButton(
                                onClick = onClose,
                                shapes = ButtonDefaults.shapes(),
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = ButtonDefaults.LargeContainerHeight),
                                contentPadding = ButtonDefaults.LargeContentPadding,
                            ) {
                                Icon(imageVector = Icons.Filled.Check, contentDescription = null)
                                Spacer(Modifier.size(8.dp))
                                Text(
                                    text = stringResource(R.string.pro_done),
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                )
                            }

                        PurchaseArea.PENDING ->
                            InlineNotice(
                                text = stringResource(R.string.pro_purchase_pending),
                                container = MaterialTheme.colorScheme.tertiaryContainer,
                                content = MaterialTheme.colorScheme.onTertiaryContainer,
                                busy = true,
                            )

                        PurchaseArea.LOADING ->
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(ButtonDefaults.LargeContainerHeight),
                                contentAlignment = Alignment.Center,
                            ) {
                                ContainedLoadingIndicator()
                            }

                        PurchaseArea.UNAVAILABLE -> {
                            InlineNotice(
                                text = stringResource(R.string.pro_billing_unavailable),
                                container = MaterialTheme.colorScheme.errorContainer,
                                content = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(12.dp))
                            FilledTonalButton(
                                onClick = onRetry,
                                shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.pro_retry))
                            }
                        }

                        PurchaseArea.READY -> {
                            BuyButton(
                                price = state.product?.formattedPrice.orEmpty(),
                                inFlight = state.purchaseInFlight,
                                onClick = onBuy,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = stringResource(R.string.pro_one_time_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !owned,
                enter = expandVertically(sizeSpec) + fadeIn(motion.defaultEffectsSpec()),
                exit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(8.dp))
                    RestoreButton(inFlight = state.restoreInFlight, onClick = onRestore)
                }
            }

            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                TextButton(onClick = { onOpenLink(PRIVACY_URL) }, shapes = ButtonDefaults.shapes()) {
                    Text(
                        text = stringResource(R.string.pro_privacy_policy),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { onOpenLink(TERMS_URL) }, shapes = ButtonDefaults.shapes()) {
                    Text(
                        text = stringResource(R.string.pro_terms),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InFlightButton(
    inFlight: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier,
    button: @Composable (onClick: () -> Unit, modifier: Modifier, content: @Composable RowScope.() -> Unit) -> Unit,
    busy: @Composable () -> Unit,
    idle: @Composable () -> Unit,
) {
    val working = stringResource(R.string.state_working)
    val motion = MaterialTheme.motionScheme
    val fastEffects = motion.fastEffectsSpec<Float>()
    val fastSpatial = motion.fastSpatialSpec<Float>()
    button(
        { if (!inFlight) onClick() },
        modifier.then(
            if (inFlight) {
                Modifier.politeLiveRegion().semantics { stateDescription = working }
            } else {
                Modifier
            },
        ),
    ) {
        AnimatedContent(
            targetState = inFlight,
            transitionSpec = {
                (fadeIn(fastEffects) + scaleIn(fastSpatial, initialScale = 0.9f)) togetherWith
                    (fadeOut(fastEffects) + scaleOut(fastSpatial, targetScale = 0.9f))
            },
            label = label,
        ) { isBusy ->
            if (isBusy) busy() else idle()
        }
    }
}

@Composable
private fun BuyButton(
    price: String,
    inFlight: Boolean,
    onClick: () -> Unit,
) {
    InFlightButton(
        inFlight = inFlight,
        onClick = onClick,
        label = "buyButtonContent",
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ButtonDefaults.LargeContainerHeight),
        button = { click, modifier, content ->
            Button(
                onClick = click,
                shapes = ButtonDefaults.shapes(),
                modifier = modifier,
                contentPadding = ButtonDefaults.LargeContentPadding,
                content = content,
            )
        },
        busy = {
            LoadingIndicator(
                modifier = Modifier.size(32.dp),
                color = MaterialTheme.colorScheme.onPrimary,
            )
        },
        idle = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = Icons.Filled.LockOpen, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.pro_buy_cta, price),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                )
            }
        },
    )
}

@Composable
private fun RestoreButton(
    inFlight: Boolean,
    onClick: () -> Unit,
) {
    InFlightButton(
        inFlight = inFlight,
        onClick = onClick,
        label = "restoreButtonContent",
        modifier = Modifier.fillMaxWidth(),
        button = { click, modifier, content ->
            TextButton(
                onClick = click,
                shapes = ButtonDefaults.shapes(),
                modifier = modifier,
                content = content,
            )
        },
        busy = { LoadingIndicator(modifier = Modifier.size(24.dp)) },
        idle = { Text(stringResource(R.string.pro_restore)) },
    )
}

@Composable
private fun InlineNotice(
    text: String,
    container: Color,
    content: Color,
    busy: Boolean = false,
) {
    val animatedContainer by animateColorAsState(
        targetValue = container,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "noticeContainer",
    )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(animatedContainer)
                .padding(16.dp)
                .politeLiveRegion(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (busy) {
            LoadingIndicator(modifier = Modifier.size(32.dp), color = content)
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = content,
            modifier = Modifier.weight(1f),
        )
    }
}

private val PreviewProduct =
    ProProduct(
        formattedPrice = "14,99 zł",
    )

@Composable
private fun ProPreviewHost(
    state: ProUiState,
    celebrate: Boolean = false,
) {
    FastMaskTheme {
        ProContent(
            state = state,
            snackbarHostState = remember { SnackbarHostState() },
            celebrate = celebrate,
            onClose = {},
            onBuy = {},
            onRetry = {},
            onRestore = {},
            onOpenLink = {},
        )
    }
}

@Preview(name = "Ready", showBackground = true, heightDp = 1100)
@Composable
private fun ProReadyPreview() =
    ProPreviewHost(
        ProUiState(product = PreviewProduct, productState = ProductState.READY),
    )

@Preview(
    name = "Ready dark",
    showBackground = true,
    heightDp = 1100,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun ProReadyDarkPreview() =
    ProPreviewHost(
        ProUiState(product = PreviewProduct, productState = ProductState.READY),
    )

@Preview(name = "Purchasing", showBackground = true, heightDp = 1100)
@Composable
private fun ProPurchasingPreview() =
    ProPreviewHost(
        ProUiState(product = PreviewProduct, productState = ProductState.READY, purchaseInFlight = true),
    )

@Preview(name = "Loading", showBackground = true, heightDp = 1100)
@Composable
private fun ProLoadingPreview() = ProPreviewHost(ProUiState())

@Preview(name = "Unavailable", showBackground = true, heightDp = 1100)
@Composable
private fun ProUnavailablePreview() =
    ProPreviewHost(
        ProUiState(productState = ProductState.UNAVAILABLE),
    )

@Preview(name = "Pending", showBackground = true, heightDp = 1100)
@Composable
private fun ProPendingPreview() =
    ProPreviewHost(
        ProUiState(status = ProStatus.PENDING, product = PreviewProduct, productState = ProductState.READY),
    )

@Preview(name = "Owned", showBackground = true, heightDp = 1100)
@Composable
private fun ProOwnedPreview() =
    ProPreviewHost(
        ProUiState(status = ProStatus.PRO, product = PreviewProduct, productState = ProductState.READY),
        celebrate = true,
    )

@Preview(
    name = "Owned dark",
    showBackground = true,
    heightDp = 1100,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun ProOwnedDarkPreview() =
    ProPreviewHost(
        ProUiState(status = ProStatus.PRO, product = PreviewProduct, productState = ProductState.READY),
        celebrate = true,
    )
