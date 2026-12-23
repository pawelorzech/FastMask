package com.fastmask.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.common.ContentWidth
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.ui.list.MiddleTruncatedText
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.CopyEmailButton
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.DiscardChangesDialog
import com.fastmask.ui.components.ErrorState
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.components.ScrollRaisedTopBar
import com.fastmask.ui.components.expressive.SectionHeader
import com.fastmask.ui.components.rememberDiscardChangesGuard
import kotlinx.coroutines.delay

private const val COPIED_FEEDBACK_MS = 1800L

private const val TITLE_REVEAL_SCROLL_DP = 120

@Composable
fun MaskedEmailDetailScreen(
    onNavigateBack: () -> Unit,
    onArchived: (String, EmailState) -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    showBackButton: Boolean = true,
    showDemoBanner: Boolean = true,
    viewModel: MaskedEmailDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val shownEmailId = viewModel.emailId
    val snackbarHostState = remember { SnackbarHostState() }

    val isDirty = uiState.hasChanges
    val busy = uiState.isUpdating || uiState.isDeleting
    val onBack = rememberDiscardChangesGuard(isDirty, onLeave = onNavigateBack, isBusy = busy)
    // Cancel drops the draft, so confirm like Back does.
    // Tied to the mask it was opened for, since this screen outlives selection changes.
    var discardEditsForId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(shownEmailId, isDirty) {
        if (discardEditsForId != null && (discardEditsForId != shownEmailId || !isDirty)) discardEditsForId = null
    }
    if (discardEditsForId != null && discardEditsForId == shownEmailId && isDirty) {
        DiscardChangesDialog(
            onConfirm = {
                discardEditsForId = null
                focusManager.clearFocus()
                keyboardController?.hide()
                viewModel.discardEdits()
            },
            onDismiss = { discardEditsForId = null },
        )
    }

    val updatedMessage = stringResource(R.string.email_detail_updated)
    val currentOnArchived by rememberUpdatedState(onArchived)

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MaskedEmailDetailEvent.Updated -> {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    snackbarHostState.showSnackbar(updatedMessage, duration = SnackbarDuration.Short)
                }
                is MaskedEmailDetailEvent.Deleted -> {
                    // The list hosts the archived/undo snackbar, where the mask reappears.
                    currentOnArchived(event.id, event.previousState)
                }
            }
        }
    }

    MaskedEmailDetailContent(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        banner = {
            if (showDemoBanner) {
                DemoBanner(onSignInClick = onSignInFromBanner, modifier = Modifier.padding(horizontal = 16.dp))
            }
        },
        showBackButton = showBackButton,
        onBack = onBack,
        onRetry = viewModel::retryError,
        onDismissError = viewModel::dismissError,
        onReauthenticate = onReauthenticate,
        onDescriptionChange = viewModel::onDescriptionChange,
        onForDomainChange = viewModel::onForDomainChange,
        onUrlChange = viewModel::onUrlChange,
        onEnable = viewModel::enable,
        onDisable = viewModel::disable,
        onTogglePin = viewModel::togglePin,
        onSaveChanges = viewModel::saveChanges,
        onCancelEdits = {
            if (isDirty) discardEditsForId = viewModel.emailId else viewModel.discardEdits()
        },
        onCopyEmail = { addr -> copyToClipboard(context, addr) },
        onArchiveClick = viewModel::delete,
    )
}

@Composable
internal fun MaskedEmailDetailContent(
    uiState: MaskedEmailDetailUiState,
    snackbarHostState: SnackbarHostState,
    banner: @Composable () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onReauthenticate: () -> Unit,
    onDescriptionChange: (String) -> Unit,
    onForDomainChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onSaveChanges: () -> Unit,
    onCancelEdits: () -> Unit,
    onCopyEmail: (String) -> Boolean,
    onArchiveClick: () -> Unit,
    showBackButton: Boolean = true,
    onTogglePin: () -> Unit = {},
) {
    val scrollState = rememberScrollState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val revealPx = with(LocalDensity.current) { TITLE_REVEAL_SCROLL_DP.dp.toPx() }
    val titleVisible by remember(revealPx) { derivedStateOf { scrollState.value > revealPx } }
    val barRaised by remember { derivedStateOf { scrollState.value > 0 } }
    val motion = rememberMotion()

    // One scroll state serves every mask the pane shows; start each at the top and clear focus.
    LaunchedEffect(uiState.email?.id) {
        scrollState.scrollTo(0)
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    val titleAlpha by animateFloatAsState(
        targetValue = if (titleVisible) 1f else 0f,
        animationSpec = motion.defaultEffects,
        label = "titleAlpha",
    )
    val titleLiftOffsetPx = with(LocalDensity.current) { 8.dp.toPx() }
    val titleLiftPx by animateFloatAsState(
        targetValue = if (titleVisible) 0f else titleLiftOffsetPx,
        animationSpec = motion.defaultSpatial,
        label = "titleLift",
    )

    val email = uiState.email
    val backDesc = stringResource(R.string.navigate_back)
    var presentedEmailId by rememberSaveable { mutableStateOf<String?>(null) }

    if (presentedEmailId != null && email != null && email.id == presentedEmailId) {
        MaskPresentationDialog(
            email = email,
            onCopyEmail = onCopyEmail,
            onDismiss = { presentedEmailId = null },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            ScrollRaisedTopBar(
                raised = barRaised,
                title = {
                    // Cut in the middle, never at the end: two masks with a long shared prefix must differ here too.
                    MiddleTruncatedText(
                        text = email?.localPart.orEmpty(),
                        maxLines = 1,
                        // The hero already carries the heading, so this faded
                        // duplicate stays out of the accessibility tree.
                        modifier = Modifier
                            .graphicsLayer {
                                alpha = titleAlpha
                                translationY = titleLiftPx
                            }
                            .clearAndSetSemantics { },
                    )
                },
                navigationIcon = {
                    if (showBackButton) {
                        ActionTooltip(label = backDesc) {
                            IconButton(onClick = onBack, shapes = IconButtonDefaults.shapes()) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = backDesc,
                                )
                            }
                        }
                    }
                },
                banner = banner,
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues),
        ) {
            val loadMode = when {
                uiState.isLoading && email == null -> DetailLoadMode.LOADING
                uiState.error != null && email == null -> DetailLoadMode.ERROR
                email != null -> DetailLoadMode.READY
                else -> DetailLoadMode.LOADING
            }
            var lastFullError by remember { mutableStateOf(uiState.error) }
            if (uiState.error != null) lastFullError = uiState.error
            var lastEmail by remember { mutableStateOf(email) }
            if (email != null) lastEmail = email

            AnimatedContent(
                targetState = loadMode,
                transitionSpec = {
                    (fadeIn(motion.defaultEffects) +
                        slideInVertically(motion.defaultSpatialOffset) { it / 16 } +
                        scaleIn(motion.defaultSpatial, initialScale = 0.96f)) togetherWith
                        (fadeOut(motion.fastEffects) +
                            scaleOut(motion.fastSpatial, targetScale = 0.96f))
                },
                label = "detailLoadState",
                modifier = Modifier.fillMaxSize(),
            ) { mode ->
                when (mode) {
                    DetailLoadMode.LOADING -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) { LoadingIndicator() }

                    DetailLoadMode.ERROR -> lastFullError?.let { error ->
                        ErrorState(
                            title = R.string.email_detail_error_load,
                            error = error,
                            onRetry = onRetry,
                            onReauthenticate = onReauthenticate,
                            heroShape = MaterialShapes.SoftBurst.toShape(),
                            icon = Icons.Filled.ErrorOutline,
                        )
                    }

                    DetailLoadMode.READY -> lastEmail?.let { readyEmail ->
                        DetailBody(
                            uiState = uiState,
                            email = readyEmail,
                            scrollState = scrollState,
                            onDescriptionChange = onDescriptionChange,
                            onForDomainChange = onForDomainChange,
                            onUrlChange = onUrlChange,
                            onEnable = onEnable,
                            onDisable = onDisable,
                            onTogglePin = onTogglePin,
                            onSaveChanges = onSaveChanges,
                            onRetry = onRetry,
                            onDismissError = onDismissError,
                            onReauthenticate = onReauthenticate,
                            onCancelEdits = onCancelEdits,
                            onCopyEmail = onCopyEmail,
                            onPresent = { presentedEmailId = readyEmail.id },
                            onArchiveClick = onArchiveClick,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailBody(
    uiState: MaskedEmailDetailUiState,
    email: MaskedEmail,
    scrollState: ScrollState,
    onDescriptionChange: (String) -> Unit,
    onForDomainChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onEnable: () -> Unit,
    onDisable: () -> Unit,
    onTogglePin: () -> Unit,
    onSaveChanges: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onReauthenticate: () -> Unit,
    onCancelEdits: () -> Unit,
    onCopyEmail: (String) -> Boolean,
    onPresent: () -> Unit,
    onArchiveClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val motion = rememberMotion()
    val saving = uiState.updateOperation == MaskedEmailDetailUpdate.SAVE_CHANGES
    val busy = uiState.isUpdating || uiState.isDeleting

    // Keyed by mask: the pane keeps this composable alive across selection changes, and "Copied"
    // (and its timer) must not carry over to the next mask.
    var copyNonce by remember(email.id) { mutableIntStateOf(0) }
    var copied by remember(email.id) { mutableStateOf(false) }
    LaunchedEffect(email.id, copyNonce) {
        if (copyNonce > 0) {
            copied = true
            delay(COPIED_FEEDBACK_MS)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scrollState)
            .readableWidth(ContentWidth.Form)
            .padding(bottom = 32.dp),
    ) {
        Hero(email = email)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CopyEmailButton(
                    copied = copied,
                    onClick = {
                        // Confirm only a copy that happened: a refusing clipboard must not look like success.
                        if (onCopyEmail(email.email)) {
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                            copyNonce++
                        }
                    },
                    modifier = Modifier.weight(1f),
                    fillMaxWidth = false,
                )
                if (email.state != EmailState.DELETED) {
                    PinButton(
                        pinned = uiState.isPinned,
                        enabled = !uiState.isDeleting,
                        onClick = {
                            haptic.performHapticFeedback(
                                if (uiState.isPinned) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                            )
                            onTogglePin()
                        },
                    )
                }
            }
            StatusControl(
                state = email.state,
                toggling = uiState.updateOperation == MaskedEmailDetailUpdate.TOGGLE_STATE,
                busy = busy,
                onEnable = onEnable,
                onDisable = onDisable,
            )
            PresentButton(onClick = onPresent)
        }

        SectionHeader(
            text = stringResource(R.string.email_detail_edit_title),
        )

        EditFields(
            uiState = uiState,
            onDescriptionChange = onDescriptionChange,
            onForDomainChange = onForDomainChange,
            onUrlChange = onUrlChange,
            onSaveChanges = onSaveChanges,
            modifier = Modifier.padding(horizontal = 16.dp),
        )

        var lastInlineError by remember { mutableStateOf(uiState.error) }
        if (uiState.error != null) lastInlineError = uiState.error
        AnimatedVisibility(
            visible = uiState.error != null,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            lastInlineError?.let { error ->
                InlineErrorBanner(
                    error = error,
                    // The banner stays on screen while it fades out and while a save or delete runs:
                    // taps then must not start a second request.
                    onRetry = { if (uiState.error != null && !busy) onRetry() },
                    onReauthenticate = { if (uiState.error != null) onReauthenticate() },
                    onDismiss = { if (uiState.error != null) onDismissError() },
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .padding(top = 12.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = uiState.hasChanges || saving,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            EditActions(
                saving = saving,
                busy = busy,
                canSave = uiState.hasChanges,
                onCancel = onCancelEdits,
                onSave = onSaveChanges,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp),
            )
        }

        DetailMetadata(
            email = email,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )

        AnimatedVisibility(
            visible = email.state != EmailState.DELETED,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            ArchiveButton(
                deleting = uiState.isDeleting,
                enabled = !busy,
                onClick = onArchiveClick,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp),
            )
        }
    }
}

private enum class DetailLoadMode { LOADING, ERROR, READY }






