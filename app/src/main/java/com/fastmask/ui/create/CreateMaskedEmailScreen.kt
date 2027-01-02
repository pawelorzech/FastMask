package com.fastmask.ui.create

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.domain.model.MaskPrefix
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.accessibility.politeBusyIndicator
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.adaptive.ActionTooltip
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.rememberDiscardChangesGuard
import com.fastmask.ui.components.MaskUrlField
import com.fastmask.ui.components.MaskDescriptionField
import com.fastmask.ui.components.MaskDomainField
import com.fastmask.ui.components.MaskField
import com.fastmask.domain.model.EmailState
import com.fastmask.ui.accessibility.expandableStateDescription
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.ButtonLoadingLabel
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.EnabledDisabledToggle
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.components.ScrollRaisedTopBar
import com.fastmask.ui.common.UiError
import com.fastmask.ui.common.UiErrorAction
import com.fastmask.ui.theme.FastMaskTheme

@Composable
fun CreateMaskedEmailScreen(
    onNavigateBack: () -> Unit,
    onCreated: (CreateMaskedEmailEvent.Created) -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    showDemoBanner: Boolean = true,
    expandCustom: Boolean = false,
    expandCustomRequestId: Int = if (expandCustom) 1 else 0,
    onOpenExistingMask: (String) -> Unit = {},
    viewModel: CreateMaskedEmailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedFormat = stringResource(R.string.list_copied_value)
    val copySnackbar = remember { mutableStateOf<Job?>(null) }

    val onClose = rememberDiscardChangesGuard(uiState.isDirty, onLeave = onNavigateBack, isBusy = uiState.isLoading)
    val currentOnCreated by rememberUpdatedState(onCreated)

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                // Leave immediately: awaiting showSnackbar here would block navigation
                // for its full Long duration (~10 s).
                is CreateMaskedEmailEvent.Created -> {
                    if (!viewModel.isCreatedEventStillLive(event)) return@collect
                    currentOnCreated(event)
                }
            }
        }
    }

    CreateMaskedEmailContent(
        uiState = uiState,
        banner = {
            if (showDemoBanner) {
                DemoBanner(onSignInClick = onSignInFromBanner, modifier = Modifier.padding(horizontal = 16.dp))
            }
        },
        onClose = onClose,
        onPrefixChange = viewModel::onPrefixChange,
        onDomainChange = viewModel::onDomainChange,
        onDescriptionChange = viewModel::onDescriptionChange,
        onUrlChange = viewModel::onUrlChange,
        onStateChange = viewModel::onStateChange,
        onCreate = viewModel::create,
        onReauthenticate = onReauthenticate,
        expandCustom = expandCustom,
        expandCustomRequestId = expandCustomRequestId,
        onCopyExistingMask = { email ->
            if (copyToClipboard(context, email)) {
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                copySnackbar.value?.cancel()
                copySnackbar.value = scope.launch {
                    snackbarHostState.showSnackbar(
                        copiedFormat.format(email),
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        },
        onOpenExistingMask = onOpenExistingMask,
        snackbarHostState = snackbarHostState,
    )
}

@Composable
internal fun CreateMaskedEmailContent(
    uiState: CreateMaskedEmailUiState,
    banner: @Composable () -> Unit,
    onClose: () -> Unit,
    onPrefixChange: (String) -> Unit,
    onDomainChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onStateChange: (EmailState) -> Unit,
    onCreate: () -> Unit,
    onReauthenticate: () -> Unit,
    expandCustom: Boolean = false,
    expandCustomRequestId: Int = if (expandCustom) 1 else 0,
    onCopyExistingMask: (String) -> Unit = {},
    onOpenExistingMask: (String) -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scrollState = rememberScrollState()
    val barRaised by remember { derivedStateOf { scrollState.value > 0 } }
    val closeDesc = stringResource(R.string.action_close)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            ScrollRaisedTopBar(
                raised = barRaised,
                title = {
                    Text(
                        text = stringResource(R.string.create_email_title),
                        modifier = Modifier.screenHeading(),
                    )
                },
                navigationIcon = {
                    ActionTooltip(label = closeDesc) {
                        IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes()) {
                            Icon(imageVector = Icons.Filled.Close, contentDescription = closeDesc)
                        }
                    }
                },
                banner = banner,
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
                .imePadding()
                .verticalScroll(scrollState)
                .readableWidth(ContentWidth.Form)
                .padding(horizontal = 16.dp)
                .padding(top = 4.dp, bottom = 32.dp),
        ) {
            val domainFocus = remember { FocusRequester() }
            val descriptionFocus = remember { FocusRequester() }
            val prefixFocus = remember { FocusRequester() }
            val urlFocus = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current

            var moreOptionsExpanded by rememberSaveable {
                mutableStateOf(
                    expandCustom ||
                        uiState.prefixErrorRes != null ||
                        uiState.emailPrefix.isNotEmpty() ||
                        uiState.url.isNotEmpty() ||
                        uiState.initialState != EmailState.ENABLED,
                )
            }
            var handledExpandRequestId by rememberSaveable {
                mutableIntStateOf(expandCustomRequestId)
            }
            var pendingPrefixFocus by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                runCatching {
                    if (expandCustom && moreOptionsExpanded) {
                        prefixFocus.requestFocus()
                    } else {
                        domainFocus.requestFocus()
                    }
                }
            }
            LaunchedEffect(expandCustom, expandCustomRequestId) {
                if (expandCustom) {
                    if (expandCustomRequestId != handledExpandRequestId) {
                        handledExpandRequestId = expandCustomRequestId
                        if (moreOptionsExpanded) {
                            runCatching { prefixFocus.requestFocus() }
                        } else {
                            moreOptionsExpanded = true
                            pendingPrefixFocus = true
                        }
                    }
                } else {
                    handledExpandRequestId = expandCustomRequestId
                }
            }
            LaunchedEffect(uiState.prefixErrorRes) {
                if (uiState.prefixErrorRes != null) {
                    moreOptionsExpanded = true
                }
            }
            var autoExpandedForPrefilledPrefix by rememberSaveable {
                mutableStateOf(uiState.prefilledPrefix.isNotEmpty())
            }
            LaunchedEffect(uiState.prefilledPrefix) {
                if (uiState.prefilledPrefix.isNotEmpty() && !autoExpandedForPrefilledPrefix) {
                    autoExpandedForPrefilledPrefix = true
                    moreOptionsExpanded = true
                } else if (uiState.prefilledPrefix.isEmpty()) {
                    autoExpandedForPrefilledPrefix = false
                }
            }

            val formEnabled = !uiState.isLoading && !uiState.isAccountStale

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                MaskDomainField(
                    value = uiState.forDomain,
                    onValueChange = onDomainChange,
                    label = stringResource(R.string.create_email_domain_label),
                    enabled = formEnabled,
                    onNext = { descriptionFocus.requestFocus() },
                    modifier = Modifier.focusRequester(domainFocus),
                )
                AnimatedVisibility(
                    visible = uiState.isCheckingDuplicates && uiState.forDomain.isNotBlank(),
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("create_duplicate_loading")
                            .politeBusyIndicator(stringResource(R.string.state_working)),
                    )
                }
                AnimatedVisibility(
                    visible = !uiState.isCheckingDuplicates && uiState.duplicateMasks.isNotEmpty(),
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                        expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                        shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
                ) {
                    val shownMatches = remember { mutableStateOf(uiState.duplicateMasks) }
                    if (uiState.duplicateMasks.isNotEmpty()) shownMatches.value = uiState.duplicateMasks
                    shownMatches.value.firstOrNull()?.let { topMask ->
                        DuplicateDomainBanner(
                            topMask = topMask,
                            totalMatches = shownMatches.value.size,
                            onCopy = {
                                if (!uiState.isCheckingDuplicates && uiState.duplicateMasks.isNotEmpty()) {
                                    onCopyExistingMask(topMask.email)
                                }
                            },
                            onOpen = {
                                if (!uiState.isCheckingDuplicates && uiState.duplicateMasks.isNotEmpty()) {
                                    onOpenExistingMask(topMask.id)
                                }
                            },
                        )
                    }
                }
                MaskDescriptionField(
                    value = uiState.description,
                    onValueChange = onDescriptionChange,
                    label = stringResource(R.string.create_email_description_label),
                    enabled = formEnabled,
                    imeAction = if (moreOptionsExpanded) ImeAction.Next else ImeAction.Done,
                    onNext = {
                        if (moreOptionsExpanded) {
                            runCatching { prefixFocus.requestFocus() }
                        } else {
                            focusManager.clearFocus()
                        }
                    },
                    onDone = { focusManager.clearFocus() },
                    modifier = Modifier.focusRequester(descriptionFocus),
                )
            }

            Spacer(Modifier.size(12.dp))

            val chevronRotation by animateFloatAsState(
                targetValue = if (moreOptionsExpanded) 180f else 0f,
                animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                label = "moreOptionsChevron",
            )
            val expandedLabel = stringResource(R.string.state_expanded)
            val collapsedLabel = stringResource(R.string.state_collapsed)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .testTag("more_options_toggle")
                    .clickable(role = Role.Button) {
                        moreOptionsExpanded = !moreOptionsExpanded
                    }
                    .expandableStateDescription(
                        expanded = moreOptionsExpanded,
                        expandedLabel = expandedLabel,
                        collapsedLabel = collapsedLabel,
                    )
                    .padding(horizontal = 4.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.create_email_more_options),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    imageVector = Icons.Filled.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }

            AnimatedVisibility(
                visible = moreOptionsExpanded,
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                    expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                    shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
            ) {
                LaunchedEffect(pendingPrefixFocus) {
                    if (pendingPrefixFocus) {
                        pendingPrefixFocus = false
                        runCatching { prefixFocus.requestFocus() }
                    }
                }
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PreviewCard(prefix = uiState.emailPrefix)

                    val prefixError = uiState.prefixErrorRes?.let { stringResource(it) }
                    val prefixHint = stringResource(R.string.create_email_prefix_hint)
                    MaskField(
                        value = uiState.emailPrefix,
                        onValueChange = onPrefixChange,
                        filter = { MaskPrefix.sanitize(it).take(MaskPrefix.MAX_LENGTH) },
                        label = stringResource(R.string.create_email_prefix_label),
                        placeholder = stringResource(R.string.create_email_prefix_placeholder),
                        supporting = prefixError ?: prefixHint,
                        isError = prefixError != null,
                        enabled = formEnabled,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(onNext = { urlFocus.requestFocus() }),
                        modifier = Modifier.focusRequester(prefixFocus),
                    )
                    MaskUrlField(
                        value = uiState.url,
                        onValueChange = onUrlChange,
                        label = stringResource(R.string.create_email_url_label),
                        enabled = formEnabled,
                        modifier = Modifier.focusRequester(urlFocus),
                    )

                    Column(modifier = Modifier.padding(top = 8.dp)) {
                        Text(
                            text = stringResource(R.string.create_email_initial_state),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                        )
                        EnabledDisabledToggle(
                            activeSelected = uiState.initialState.isActive,
                            onEnable = { onStateChange(EmailState.ENABLED) },
                            onDisable = { onStateChange(EmailState.DISABLED) },
                            enabled = formEnabled,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = uiState.error != null,
                enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                    expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
                    shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
            ) {
                // Keep showing the last message while the exit animation runs.
                val shownError = remember { mutableStateOf(uiState.error) }
                if (uiState.error != null) shownError.value = uiState.error
                shownError.value?.let { error ->
                    InlineErrorBanner(
                        error = error,
                        onRetry = onCreate,
                        onReauthenticate = onReauthenticate,
                        actionEnabled = formEnabled,
                        modifier = Modifier.padding(top = 18.dp),
                    )
                }
            }

            Spacer(Modifier.size(24.dp))

            val height = ButtonDefaults.MediumContainerHeight
            Button(
                onClick = onCreate,
                enabled = uiState.prefixErrorRes == null && formEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = height),
                shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.contentPaddingFor(height),
            ) {
                ButtonLoadingLabel(
                    loading = uiState.isLoading,
                    loadingDescription = stringResource(R.string.state_working),
                    label = stringResource(R.string.create_email_button),
                    icon = Icons.Filled.Add,
                    iconSize = ButtonDefaults.iconSizeFor(height),
                    iconSpacing = ButtonDefaults.iconSpacingFor(height),
                    textStyle = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}


@Composable
private fun DuplicateDomainBanner(
    topMask: MaskedEmail,
    totalMatches: Int,
    onCopy: () -> Unit,
    onOpen: () -> Unit,
) {
    val title = if (totalMatches > 1) {
        stringResource(R.string.create_duplicate_banner_title_multiple, totalMatches)
    } else {
        stringResource(R.string.create_duplicate_banner_title)
    }
    val copyCd = stringResource(R.string.create_duplicate_copy_cd, topMask.email)
    val openCd = stringResource(R.string.create_duplicate_open_cd, topMask.email)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .politeLiveRegion()
            .testTag("duplicate_domain_banner"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = topMask.email,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 26.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onCopy,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                    modifier = Modifier.semantics { contentDescription = copyCd },
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.create_email_copy_action),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
                TextButton(
                    onClick = onOpen,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                    modifier = Modifier.semantics { contentDescription = openCd },
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.create_duplicate_open_action),
                        style = MaterialTheme.typography.labelLargeEmphasized,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewCard(prefix: String) {
    val onContainer = MaterialTheme.colorScheme.onPrimaryContainer
    val label = stringResource(R.string.create_email_preview_label)
    val randomText = stringResource(R.string.create_email_preview_random)
    val suffix = stringResource(R.string.create_email_preview_suffix)

    // The address follows the prefix keystroke by keystroke, so it changes in place, with no pop.
    val address = remember(prefix, onContainer, randomText, suffix) {
        buildAnnotatedString {
            if (prefix.isEmpty()) {
                withStyle(SpanStyle(color = onContainer, fontStyle = FontStyle.Italic)) {
                    append(randomText)
                }
            } else {
                withStyle(SpanStyle(color = onContainer)) { append(prefix) }
            }
            withStyle(SpanStyle(color = onContainer.copy(alpha = 0.7f))) { append(suffix) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.primaryContainer),
    ) {
        // Decorative: no semantics. matchParentSize keeps the blob from stretching the card:
        // the card is exactly as tall as the label and address.
        Box(modifier = Modifier.matchParentSize().clearAndSetSemantics { }) {
            // Still: a loop behind a form being typed into only competes with the typing.
            val blob = MaterialShapes.Cookie9Sided.toShape()
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 40.dp, y = (-44).dp)
                    .size(112.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), blob),
            )
        }
        Column(
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = onContainer,
            )
            // The local part may break anywhere (it has no spaces); the @domain stays whole on its own line,
            // so "@fastmail / .com" is never split in the middle of the domain.
            val at = address.text.indexOf('@')
            val local = if (at >= 0) address.subSequence(0, at) else address
            val domain = if (at >= 0) address.subSequence(at, address.length) else AnnotatedString("")
            Column(modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                val addressStyle = MaterialTheme.typography.headlineSmallEmphasized
                Text(
                    text = local,
                    style = addressStyle.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Simple),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (domain.text.isNotEmpty()) {
                    Text(text = domain, style = addressStyle, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun PreviewHost(uiState: CreateMaskedEmailUiState) {
    FastMaskTheme {
        CreateMaskedEmailContent(
            uiState = uiState,
            banner = {},
            onClose = {},
            onPrefixChange = {},
            onDomainChange = {},
            onDescriptionChange = {},
            onUrlChange = {},
            onStateChange = {},
            onCreate = {},
            onReauthenticate = {},
        )
    }
}

@Preview(name = "Empty", showBackground = true, heightDp = 900)
@Composable
private fun CreateEmptyPreview() = PreviewHost(CreateMaskedEmailUiState())

@Preview(
    name = "Empty dark",
    showBackground = true,
    heightDp = 900,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun CreateEmptyDarkPreview() = PreviewHost(CreateMaskedEmailUiState())

@Preview(name = "Filled", showBackground = true, heightDp = 900)
@Composable
private fun CreateFilledPreview() = PreviewHost(
    CreateMaskedEmailUiState(
        emailPrefix = "mysite_shopping",
        forDomain = "figma.com",
        description = "Design tool account",
        url = "https://figma.com",
        initialState = EmailState.DISABLED,
    ),
)

@Preview(name = "Prefix error", showBackground = true, heightDp = 900)
@Composable
private fun CreatePrefixErrorPreview() = PreviewHost(
    CreateMaskedEmailUiState(
        emailPrefix = "bad",
        prefixErrorRes = R.string.create_email_error_prefix_chars,
    ),
)

@Preview(name = "Creating", showBackground = true, heightDp = 900)
@Composable
private fun CreateLoadingPreview() = PreviewHost(
    CreateMaskedEmailUiState(emailPrefix = "mysite", isLoading = true),
)

@Preview(name = "Create failed", showBackground = true, heightDp = 900)
@Composable
private fun CreateErrorPreview() = PreviewHost(
    CreateMaskedEmailUiState(
        emailPrefix = "mysite",
        error = UiError(R.string.error_create_mask, UiErrorAction.RETRY),
    ),
)
