package com.fastmask.ui.detail

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.core.platform.openAppNotificationSettings
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.core.platform.shareEmailAddressIntent
import com.fastmask.core.platform.shouldShowNotificationRationale
import com.fastmask.core.platform.webUrlIntent
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.domain.model.SiteLinkResolver
import com.fastmask.domain.repository.WatchUndoSnapshot
import com.fastmask.watch.WATCH_ACTIVITY_CHANNEL_ID
import com.fastmask.ui.accessibility.politeBusyIndicator
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.common.shortLabelRes
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.CopyEmailButton
import com.fastmask.ui.components.DemoBanner
import com.fastmask.ui.components.DiscardChangesDialog
import com.fastmask.ui.components.ErrorState
import com.fastmask.ui.components.InlineErrorBanner
import com.fastmask.ui.components.MaskPresentationDialog
import com.fastmask.ui.components.ScrollRaisedTopBar
import com.fastmask.ui.components.expressive.SectionHeader
import com.fastmask.ui.components.rememberDiscardChangesGuard
import com.fastmask.ui.list.MiddleTruncatedText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val COPIED_FEEDBACK_MS = 1800L

private const val TITLE_REVEAL_SCROLL_DP = 120

@Composable
fun MaskedEmailDetailScreen(
    onNavigateBack: () -> Unit,
    onArchived: (String, EmailState, WatchUndoSnapshot?) -> Unit,
    onSignInFromBanner: () -> Unit,
    onReauthenticate: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    showBackButton: Boolean = true,
    showDemoBanner: Boolean = true,
    onPermanentlyDeleted: (String) -> Unit = {},
    isOffline: Boolean = false,
    isMutationLocked: Boolean = false,
    onRotated: (RotationNotice) -> Unit = {},
    pendingRotationNotice: RotationNotice? = null,
    onRotationNoticeConsumed: (RotationNotice) -> Unit = {},
    onCopyEmail: ((String) -> Boolean)? = null,
    onOpenExternalIntent: ((Intent) -> Boolean)? = null,
    viewModel: MaskedEmailDetailViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val haptic = LocalHapticFeedback.current
    val shownEmailId = viewModel.emailId
    val snackbarHostState = remember { SnackbarHostState() }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshNotificationStatus() }
    val coroutineScope = rememberCoroutineScope()
    val copyEmail: (String) -> Boolean = onCopyEmail ?: { addr -> copyToClipboard(context, addr) }
    val launchExternalIntent: (Intent) -> Boolean = onOpenExternalIntent ?: { intent ->
        openExternalIntent(context, intent)
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshNotificationStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isDirty = uiState.hasChanges
    val emailState = uiState.email?.state
    val isDeleted = emailState == EmailState.DELETED
    val busy = uiState.isUpdating || uiState.isDeleting || uiState.isDestroying || uiState.isRotating
    val effectiveOffline = isOffline || uiState.isOffline
    val onBack = rememberDiscardChangesGuard(isDirty, onLeave = onNavigateBack, isBusy = busy)
    // Cancel drops the draft, so confirm like Back does.
    // Tied to the mask it was opened for, since this screen outlives selection changes.
    var discardEditsForId by rememberSaveable { mutableStateOf<String?>(null) }
    var discardForRotateId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmDestroyForId by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingDisable = uiState.pendingDisableConfirmation
    LaunchedEffect(shownEmailId, isDirty, isDeleted, effectiveOffline, isMutationLocked, emailState, pendingDisable) {
        if (discardEditsForId != null && (discardEditsForId != shownEmailId || !isDirty)) discardEditsForId = null
        if (discardForRotateId != null && (discardForRotateId != shownEmailId || !isDirty || isDeleted)) {
            discardForRotateId = null
        }
        if (confirmDestroyForId != null && (confirmDestroyForId != shownEmailId || effectiveOffline || isMutationLocked)) {
            confirmDestroyForId = null
        }
        if (
            pendingDisable != null &&
            (pendingDisable.emailId != shownEmailId || isDeleted || effectiveOffline || isMutationLocked || emailState?.isActive != true)
        ) {
            viewModel.dismissDisableConfirmation(pendingDisable)
        }
    }
    if (confirmDestroyForId != null && confirmDestroyForId == shownEmailId) {
        ConfirmDialog(
            title = stringResource(R.string.email_detail_destroy_dialog_title),
            message = stringResource(R.string.email_detail_destroy_dialog_message),
            confirmText = stringResource(R.string.email_detail_destroy_confirm),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                confirmDestroyForId = null
                viewModel.destroyPermanently()
            },
            onDismiss = { confirmDestroyForId = null },
            destructive = true,
            icon = Icons.Filled.DeleteForever,
        )
    }
    if (
        pendingDisable != null &&
        pendingDisable.emailId == shownEmailId &&
        emailState?.isActive == true &&
        !effectiveOffline &&
        !isMutationLocked
    ) {
        ConfirmDialog(
            title = stringResource(R.string.email_detail_disable_dialog_title),
            message = stringResource(R.string.email_detail_disable_dialog_message),
            confirmText = stringResource(R.string.email_detail_disable_confirm),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                if (!effectiveOffline && !isMutationLocked && pendingDisable.emailId == viewModel.emailId) {
                    viewModel.confirmDisable(pendingDisable)
                } else {
                    viewModel.dismissDisableConfirmation(pendingDisable)
                }
            },
            onDismiss = { viewModel.dismissDisableConfirmation(pendingDisable) },
            destructive = false,
            confirmHaptic = true,
            icon = Icons.Outlined.PauseCircle,
        )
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
    if (discardForRotateId != null && discardForRotateId == shownEmailId && isDirty && !isDeleted) {
        DiscardChangesDialog(
            onConfirm = {
                discardForRotateId = null
                if (!isDeleted && !busy) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    viewModel.discardEdits()
                    viewModel.openRotateSheet()
                }
            },
            onDismiss = { discardForRotateId = null },
        )
    }

    if (uiState.pendingNotificationRationale != null) {
        ConfirmDialog(
            title = stringResource(R.string.watch_notification_rationale_title),
            message = stringResource(R.string.watch_notification_rationale_message),
            confirmText = stringResource(R.string.quick_mask_notification_rationale_confirm),
            dismissText = stringResource(R.string.quick_mask_notification_rationale_dismiss),
            onConfirm = viewModel::onWatchNotificationRationaleConfirmed,
            onDismiss = viewModel::onWatchNotificationRationaleDismissed,
            destructive = false,
            confirmHaptic = true,
            icon = Icons.Outlined.Notifications,
        )
    }

    val updatedMessage = stringResource(R.string.email_detail_updated)
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)
    val openSiteLabel = stringResource(R.string.email_detail_open_site)
    val shareChooserTitle = stringResource(R.string.email_detail_share_chooser_title)
    val undoLabel = stringResource(R.string.list_undo)
    val pauseOldLabel = stringResource(R.string.email_detail_rotate_pause_old_action)
    val rotatePausedCopiedMsg = stringResource(R.string.email_detail_rotate_paused_copied)
    val rotatePausedMsg = stringResource(R.string.email_detail_rotate_paused)
    val rotateKeptCopiedMsg = stringResource(R.string.email_detail_rotate_kept_copied)
    val rotateKeptMsg = stringResource(R.string.email_detail_rotate_kept)
    val rotatePartialCopiedMsg = stringResource(R.string.email_detail_rotate_partial_copied)
    val rotatePartialMsg = stringResource(R.string.email_detail_rotate_partial)
    val oldMaskPausedMsg = stringResource(R.string.email_detail_rotate_old_paused)
    val oldMaskRestoredMsg = stringResource(R.string.email_detail_rotate_old_restored)
    val oldMaskRestoreFailedMsg = stringResource(R.string.email_detail_rotate_error_restore)
    val oldMaskPauseFailedMsg = stringResource(R.string.email_detail_rotate_error_pause_old)
    val currentOnArchived by rememberUpdatedState(onArchived)
    val currentOnPermanentlyDeleted by rememberUpdatedState(onPermanentlyDeleted)
    val currentOnRotated by rememberUpdatedState(onRotated)
    val currentCopyEmail by rememberUpdatedState(copyEmail)
    val currentOnRotationNoticeConsumed by rememberUpdatedState(onRotationNoticeConsumed)
    val openSite: (String) -> Unit = { rawUrl ->
        val intent = webUrlIntent(rawUrl)
        if (intent != null && !launchExternalIntent(intent)) {
            coroutineScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(noAppForLinkMessage, duration = SnackbarDuration.Short)
            }
        }
    }
    val shareEmail: (String) -> Unit = { emailAddress ->
        val intent = shareEmailAddressIntent(emailAddress, shareChooserTitle)
        if (!launchExternalIntent(intent)) {
            coroutineScope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(noAppForLinkMessage, duration = SnackbarDuration.Short)
            }
        }
    }
    val currentOpenSite by rememberUpdatedState(openSite)

    LaunchedEffect(pendingRotationNotice, shownEmailId) {
        val notice = pendingRotationNotice ?: return@LaunchedEffect
        if (notice.newEmailId != shownEmailId) return@LaunchedEffect
        currentOnRotationNoticeConsumed(notice)
        val siteUrl = SiteLinkResolver.resolvePrimaryUrl(viewModel.uiState.value.email)
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            when {
                notice.oldMaskPauseFailed -> {
                    val result = snackbarHostState.showSnackbar(
                        message = if (notice.copied) rotatePartialCopiedMsg else rotatePartialMsg,
                        actionLabel = pauseOldLabel,
                        duration = SnackbarDuration.Long,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        viewModel.retryPauseOldMask(notice.oldEmailId, notice.oldPreviousState)
                    }
                }
                notice.oldMaskPaused -> {
                    val canUndo = notice.oldPreviousState != EmailState.DISABLED
                    val offerOpenSite = !canUndo && siteUrl != null
                    val result = snackbarHostState.showSnackbar(
                        message = if (notice.copied) rotatePausedCopiedMsg else rotatePausedMsg,
                        actionLabel = when {
                            canUndo -> undoLabel
                            offerOpenSite -> openSiteLabel
                            else -> null
                        },
                        duration = if (canUndo || offerOpenSite) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                    if (result == SnackbarResult.ActionPerformed) {
                        when {
                            canUndo -> viewModel.undoRotatePause(
                                notice.oldEmailId,
                                notice.oldPreviousState,
                                restoreWatch = notice.oldWasWatched,
                            )
                            offerOpenSite -> currentOpenSite(siteUrl)
                        }
                    }
                }
                else -> {
                    val offerOpenSite = siteUrl != null
                    val result = snackbarHostState.showSnackbar(
                        message = if (notice.copied) rotateKeptCopiedMsg else rotateKeptMsg,
                        actionLabel = if (offerOpenSite) openSiteLabel else null,
                        duration = if (offerOpenSite) SnackbarDuration.Long else SnackbarDuration.Short,
                    )
                    if (offerOpenSite && result == SnackbarResult.ActionPerformed) {
                        currentOpenSite(siteUrl)
                    }
                }
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is MaskedEmailDetailEvent.Updated -> {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    snackbarHostState.showSnackbar(updatedMessage, duration = SnackbarDuration.Short)
                }
                is MaskedEmailDetailEvent.Deleted -> {
                    discardForRotateId = null
                    // The list hosts the archived/undo snackbar, where the mask reappears.
                    currentOnArchived(event.id, event.previousState, event.removedWatch)
                }
                is MaskedEmailDetailEvent.PermanentlyDeleted -> {
                    currentOnPermanentlyDeleted(event.id)
                }
                is MaskedEmailDetailEvent.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val launched = runCatching {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }.isSuccess
                        if (launched) {
                            viewModel.onNotificationPermissionLaunched()
                        }
                    } else if (!openAppNotificationSettings(context)) {
                        launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                }
                is MaskedEmailDetailEvent.OpenNotificationSettings -> {
                    if (!openAppNotificationSettings(context)) {
                        launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                }
                is MaskedEmailDetailEvent.OpenWatchChannelSettings -> {
                    if (!openDetailWatchChannelSettings(context)) {
                        launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                }
                is MaskedEmailDetailEvent.Rotated -> {
                    val copied = currentCopyEmail(event.newEmailAddress)
                    if (copied) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    currentOnRotated(
                        RotationNotice(
                            newEmailId = event.newEmailId,
                            newEmailAddress = event.newEmailAddress,
                            oldEmailId = event.oldEmailId,
                            oldPreviousState = event.oldPreviousState,
                            oldMaskPaused = event.oldMaskPaused,
                            oldMaskPauseFailed = event.oldMaskPauseFailed,
                            copied = copied,
                            oldWasWatched = event.oldWasWatched,
                        ),
                    )
                }
                is MaskedEmailDetailEvent.OldMaskRestored -> {
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(oldMaskRestoredMsg, duration = SnackbarDuration.Short)
                    }
                }
                is MaskedEmailDetailEvent.OldMaskRestoreFailed -> {
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(oldMaskRestoreFailedMsg, duration = SnackbarDuration.Short)
                    }
                }
                is MaskedEmailDetailEvent.OldMaskPaused -> {
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val canUndo = event.previousState != EmailState.DISABLED
                        val result = snackbarHostState.showSnackbar(
                            message = oldMaskPausedMsg,
                            actionLabel = if (canUndo) undoLabel else null,
                            duration = if (canUndo) SnackbarDuration.Long else SnackbarDuration.Short,
                        )
                        if (canUndo && result == SnackbarResult.ActionPerformed) {
                            viewModel.undoRotatePause(
                                event.oldEmailId,
                                event.previousState,
                                restoreWatch = event.oldWasWatched,
                            )
                        }
                    }
                }
                is MaskedEmailDetailEvent.OldMaskPauseFailed -> {
                    coroutineScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val result = snackbarHostState.showSnackbar(
                            message = oldMaskPauseFailedMsg,
                            actionLabel = pauseOldLabel,
                            duration = SnackbarDuration.Long,
                        )
                        if (result == SnackbarResult.ActionPerformed) {
                            viewModel.retryPauseOldMask(event.oldEmailId, event.previousState)
                        }
                    }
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
        onDisable = {
            if (!effectiveOffline && !isMutationLocked) {
                viewModel.requestDisable()
            } else if (uiState.confirmBeforeDisable == false) {
                viewModel.disable()
            }
        },
        onTogglePin = viewModel::togglePin,
        onToggleWatch = { viewModel.toggleWatch(shouldShowNotificationRationale(context)) },
        onOpenWatchSettings = onNavigateToSettings,
        onFixWatchNotifications = {
            viewModel.onFixWatchNotificationsClick(shouldShowNotificationRationale(context))
        },
        onSaveChanges = viewModel::saveChanges,
        onCancelEdits = {
            if (isDirty) discardEditsForId = viewModel.emailId else viewModel.discardEdits()
        },
        onCopyEmail = copyEmail,
        onOpenSite = openSite,
        onShareEmail = shareEmail,
        onRotateClick = {
            if (!isDeleted && !busy) {
                if (isDirty) discardForRotateId = viewModel.emailId else viewModel.openRotateSheet()
            }
        },
        onSelectRotateMode = viewModel::selectRotateMode,
        onConfirmRotate = viewModel::confirmRotate,
        onDismissRotate = viewModel::dismissRotateSheet,
        onDismissRotateError = viewModel::dismissRotateError,
        onArchiveClick = {
            discardForRotateId = null
            viewModel.delete()
        },
        onDeletePermanentlyClick = { confirmDestroyForId = viewModel.emailId },
        isOffline = effectiveOffline,
        isMutationLocked = isMutationLocked,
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
    onDeletePermanentlyClick: () -> Unit = {},
    isOffline: Boolean = false,
    isMutationLocked: Boolean = false,
    onOpenSite: (String) -> Unit = {},
    onShareEmail: (String) -> Unit = {},
    onTogglePin: () -> Unit = {},
    onToggleWatch: () -> Unit = {},
    onOpenWatchSettings: () -> Unit = {},
    onFixWatchNotifications: () -> Unit = {},
    onRotateClick: () -> Unit = {},
    onSelectRotateMode: (RotateOldMaskMode) -> Unit = {},
    onConfirmRotate: () -> Unit = {},
    onDismissRotate: () -> Unit = {},
    onDismissRotateError: () -> Unit = {},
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
    val haptic = LocalHapticFeedback.current
    var presentedEmailId by rememberSaveable { mutableStateOf<String?>(null) }
    var moreActionsExpanded by remember(email?.id) { mutableStateOf(false) }

    val busy = uiState.isUpdating || uiState.isDeleting || uiState.isDestroying || uiState.isRotating
    val isNotDeleted = email != null && email.state != EmailState.DELETED
    val canPin = isNotDeleted && !uiState.isDeleting && !uiState.isDestroying && !uiState.isRotating
    val canRotate = isNotDeleted && !busy
    val canWatch = isNotDeleted && !uiState.isDemo && !uiState.isDeleting && !uiState.isDestroying && !uiState.isRotating

    if (presentedEmailId != null && email != null && email.id == presentedEmailId) {
        MaskPresentationDialog(
            email = email,
            onCopyEmail = onCopyEmail,
            onDismiss = { presentedEmailId = null },
        )
    }

    RotateMaskBottomSheet(
        visible = uiState.rotation.isOpen && email != null && email.state != EmailState.DELETED,
        email = email,
        rotationState = uiState.rotation,
        onSelectMode = onSelectRotateMode,
        onConfirm = onConfirmRotate,
        onDismiss = onDismissRotate,
        onDismissError = onDismissRotateError,
        onReauthenticate = onReauthenticate,
    )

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
                actions = {
                    if (email != null) {
                        AnimatedVisibility(
                            visible = isNotDeleted,
                            enter = fadeIn(motion.defaultEffects) + expandHorizontally(motion.defaultSpatialSize),
                            exit = fadeOut(motion.fastEffects) + shrinkHorizontally(motion.fastSpatialSize),
                        ) {
                            val pinLabel = stringResource(
                                if (uiState.isPinned) R.string.action_unpin else R.string.action_pin,
                            )
                            val pinnedStateLabel = stringResource(R.string.filter_pinned)
                            ActionTooltip(label = pinLabel) {
                                IconButton(
                                    onClick = {
                                        if (canPin) {
                                            haptic.performHapticFeedback(
                                                if (uiState.isPinned) {
                                                    HapticFeedbackType.ToggleOff
                                                } else {
                                                    HapticFeedbackType.ToggleOn
                                                },
                                            )
                                            onTogglePin()
                                        }
                                    },
                                    enabled = canPin,
                                    shapes = IconButtonDefaults.shapes(),
                                    modifier = Modifier
                                        .politeLiveRegion()
                                        .semantics {
                                            contentDescription = pinLabel
                                            if (uiState.isPinned) {
                                                stateDescription = pinnedStateLabel
                                            }
                                        },
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isPinned) {
                                            Icons.Filled.PushPin
                                        } else {
                                            Icons.Outlined.PushPin
                                        },
                                        contentDescription = null,
                                        tint = if (uiState.isPinned && canPin) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            LocalContentColor.current
                                        },
                                    )
                                }
                            }
                        }

                        val moreActionsLabel = stringResource(R.string.list_more_actions)
                        Box {
                            ActionTooltip(label = moreActionsLabel) {
                                IconButton(
                                    onClick = { moreActionsExpanded = true },
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.MoreVert,
                                        contentDescription = moreActionsLabel,
                                    )
                                }
                            }
                            DetailOverflowMenu(
                                expanded = moreActionsExpanded,
                                onDismissRequest = { moreActionsExpanded = false },
                                isNotDeleted = isNotDeleted,
                                isDemo = uiState.isDemo,
                                canRotate = canRotate,
                                canWatch = canWatch,
                                watching = uiState.isWatched && !uiState.isDemo,
                                onPresent = { presentedEmailId = email.id },
                                onShare = { onShareEmail(email.email) },
                                onRotate = onRotateClick,
                                onToggleWatch = {
                                    haptic.performHapticFeedback(
                                        if (uiState.isWatched) {
                                            HapticFeedbackType.ToggleOff
                                        } else {
                                            HapticFeedbackType.ToggleOn
                                        },
                                    )
                                    onToggleWatch()
                                },
                            )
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
                        modifier = Modifier
                            .fillMaxSize()
                            .politeBusyIndicator(stringResource(R.string.state_working)),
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
                            onOpenWatchSettings = onOpenWatchSettings,
                            onFixWatchNotifications = onFixWatchNotifications,
                            onSaveChanges = onSaveChanges,
                            onRetry = onRetry,
                            onDismissError = onDismissError,
                            onReauthenticate = onReauthenticate,
                            onCancelEdits = onCancelEdits,
                            onCopyEmail = onCopyEmail,
                            onOpenSite = onOpenSite,
                            onArchiveClick = onArchiveClick,
                            onDeletePermanentlyClick = onDeletePermanentlyClick,
                            isOffline = isOffline,
                            isMutationLocked = isMutationLocked,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    isNotDeleted: Boolean,
    isDemo: Boolean,
    canRotate: Boolean,
    canWatch: Boolean,
    watching: Boolean,
    onPresent: () -> Unit,
    onShare: () -> Unit,
    onRotate: () -> Unit,
    onToggleWatch: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_show_full_screen)) },
            leadingIcon = { Icon(Icons.Filled.Fullscreen, contentDescription = null) },
            onClick = {
                onDismissRequest()
                onPresent()
            },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_share)) },
            leadingIcon = { Icon(Icons.Outlined.Share, contentDescription = null) },
            onClick = {
                onDismissRequest()
                onShare()
            },
        )
        if (isNotDeleted) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.action_rotate_mask)) },
                enabled = canRotate,
                leadingIcon = { Icon(Icons.Filled.Autorenew, contentDescription = null) },
                onClick = {
                    onDismissRequest()
                    if (canRotate) onRotate()
                },
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            stringResource(
                                if (watching) R.string.action_stop_watching else R.string.action_watch,
                            ),
                        )
                        if (isDemo) {
                            Text(
                                text = stringResource(R.string.watch_detail_demo_caption),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                enabled = canWatch,
                leadingIcon = {
                    Icon(
                        imageVector = if (watching) {
                            Icons.Filled.Notifications
                        } else {
                            Icons.Outlined.Notifications
                        },
                        contentDescription = null,
                        tint = if (watching && canWatch) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            LocalContentColor.current
                        },
                    )
                },
                onClick = {
                    onDismissRequest()
                    if (canWatch) onToggleWatch()
                },
            )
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
    onOpenWatchSettings: () -> Unit,
    onFixWatchNotifications: () -> Unit,
    onSaveChanges: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onReauthenticate: () -> Unit,
    onCancelEdits: () -> Unit,
    onCopyEmail: (String) -> Boolean,
    onOpenSite: (String) -> Unit,
    onArchiveClick: () -> Unit,
    onDeletePermanentlyClick: () -> Unit,
    isOffline: Boolean,
    isMutationLocked: Boolean,
) {
    val haptic = LocalHapticFeedback.current
    val motion = rememberMotion()
    val saving = uiState.updateOperation == MaskedEmailDetailUpdate.SAVE_CHANGES
    val busy = uiState.isUpdating || uiState.isDeleting || uiState.isDestroying || uiState.isRotating

    val isNotDeleted = email.state != EmailState.DELETED
    val canArchive = isNotDeleted && !busy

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
        Hero(
            email = email,
            onOpenSite = onOpenSite,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
            )
            StatusControl(
                state = email.state,
                toggling = uiState.updateOperation == MaskedEmailDetailUpdate.TOGGLE_STATE,
                busy = busy,
                onEnable = onEnable,
                onDisable = onDisable,
            )
            AnimatedVisibility(
                visible = isNotDeleted && uiState.isWatched && !uiState.isDemo,
                enter = fadeIn(motion.fastEffects) + expandVertically(motion.fastSpatialSize),
                exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
            ) {
                when {
                    !uiState.canPostWatchAlerts -> {
                        val pausedText = if (uiState.watchChannelMuted) {
                            stringResource(R.string.watch_detail_channel_muted_caption)
                        } else {
                            stringResource(R.string.watch_detail_notifications_paused_caption)
                        }
                        WatchCaptionButton(
                            text = pausedText,
                            color = MaterialTheme.colorScheme.error,
                            enabled = isNotDeleted,
                            onClick = { if (isNotDeleted) onFixWatchNotifications() },
                        )
                    }
                    else -> {
                        val intervalLabel = stringResource(uiState.watchInterval.shortLabelRes)
                        WatchCaptionButton(
                            text = stringResource(R.string.watch_detail_cadence_caption, intervalLabel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            enabled = isNotDeleted,
                            onClick = { if (isNotDeleted) onOpenWatchSettings() },
                        )
                    }
                }
            }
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
            onOpenSite = onOpenSite,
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
                    onArchive = { if (uiState.error != null && !busy) onArchiveClick() },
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
            visible = isNotDeleted,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            ArchiveButton(
                deleting = uiState.isDeleting,
                enabled = canArchive,
                onClick = { if (canArchive) onArchiveClick() },
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 28.dp),
            )
        }

        val showDeletePermanently = email.lastMessageAt == null
        val canDeletePermanently = !busy && !isOffline && !isMutationLocked && email.lastMessageAt == null
        val showArchivedWithMailCaption = email.state == EmailState.DELETED && email.lastMessageAt != null
        AnimatedVisibility(
            visible = showDeletePermanently,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            DeletePermanentlyButton(
                destroying = uiState.isDestroying,
                enabled = canDeletePermanently,
                onClick = onDeletePermanentlyClick,
                modifier = Modifier.padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = if (email.state != EmailState.DELETED) 12.dp else 28.dp,
                ),
            )
        }
        AnimatedVisibility(
            visible = showDeletePermanently && isOffline,
            enter = fadeIn(motion.fastEffects) + expandVertically(motion.fastSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            Text(
                text = stringResource(R.string.email_detail_destroy_offline_caption),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp)
                    .testTag("detail_delete_offline_caption")
                    .politeLiveRegion(),
            )
        }
        AnimatedVisibility(
            visible = showArchivedWithMailCaption,
            enter = fadeIn(motion.defaultEffects) + expandVertically(motion.defaultSpatialSize),
            exit = fadeOut(motion.fastEffects) + shrinkVertically(motion.fastSpatialSize),
        ) {
            Text(
                text = stringResource(R.string.email_detail_destroy_archived_has_mail_caption),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 28.dp)
                    .testTag("detail_delete_archived_has_mail_caption"),
            )
        }
    }
}

@Composable
private fun WatchCaptionButton(
    text: String,
    color: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            textAlign = TextAlign.Center,
        )
    }
}

private enum class DetailLoadMode { LOADING, ERROR, READY }

private fun openDetailWatchChannelSettings(context: Context): Boolean {
    val channelSettings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        putExtra(Settings.EXTRA_CHANNEL_ID, WATCH_ACTIVITY_CHANNEL_ID)
    }
    if (openExternalIntent(context, channelSettings)) return true
    return openAppNotificationSettings(context)
}







