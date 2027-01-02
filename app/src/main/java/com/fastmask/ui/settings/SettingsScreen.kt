package com.fastmask.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.quickmask.QuickAccessPinning
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.routes.SettingsSectionFocus
import com.fastmask.ui.theme.LocalReducedMotion
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onLogout: () -> Unit,
    onSignInFromDemo: () -> Unit,
    onNavigateToPro: (String) -> Unit,
    onOpenMaskHygiene: () -> Unit = {},
    focusSection: SettingsSectionFocus? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val exportWriteFailedMessage = stringResource(R.string.settings_export_failed_write)
    val exportChooserTitle = stringResource(R.string.settings_export_title)
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)
    val canRequestAddTile = remember { QuickAccessPinning.canRequestAddTile() }
    var canPinShortcut by remember(context) {
        mutableStateOf(QuickAccessPinning.isPinShortcutSupported(context))
    }
    var canPinWidget by remember(context) {
        mutableStateOf(QuickAccessPinning.isPinWidgetSupported(context))
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { viewModel.onAction(SettingsAction.NotificationPermissionResult) }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE),
    ) { uri ->
        if (uri == null) {
            viewModel.onAction(SettingsAction.BackupDestinationCancelled)
        } else {
            val appContext = context.applicationContext
            viewModel.onAction(
                SettingsAction.BackupDestinationSelected(
                    discard = { onlyIfEmpty -> deleteBackupDocument(appContext, uri, onlyIfEmpty) },
                    writeBytes = { bytes -> writeBackupBytesToUri(appContext, uri, bytes) },
                ),
            )
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val appContext = context.applicationContext
            viewModel.onAction(
                SettingsAction.RestoreFileSelected { readBackupFromUri(appContext, uri) },
            )
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.onAction(SettingsAction.RefreshNotifications)
                canPinShortcut = QuickAccessPinning.isPinShortcutSupported(context)
                canPinWidget = QuickAccessPinning.isPinWidgetSupported(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is SettingsEvent.LoggedOut -> onLogout()
                is SettingsEvent.GoToSignIn -> onSignInFromDemo()
                is SettingsEvent.OpenPro -> onNavigateToPro(event.source)
                // Snackbars are launched, not awaited: showSnackbar suspends until dismissed.
                is SettingsEvent.ExportFailed ->
                    launch { snackbarHostState.showSnackbar(resources.getString(event.messageRes)) }
                is SettingsEvent.ShareCsv -> shareExportedCsv(
                    context, event.file, exportChooserTitle, exportWriteFailedMessage, this, snackbarHostState,
                )
                is SettingsEvent.RequestNotificationPermission -> requestNotificationPermissionOrOpenSettings(
                    context, notificationPermissionLauncher, noAppForLinkMessage, this, snackbarHostState,
                ) { viewModel.onAction(SettingsAction.NotificationPermissionLaunched) }
                is SettingsEvent.OpenNotificationSettings -> {
                    if (!openSettingsNotificationSettings(context)) {
                        launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                }
                is SettingsEvent.LaunchCreateBackupFile -> {
                    runCatching { createBackupLauncher.launch(event.suggestedFileName) }
                        .onFailure {
                            viewModel.onAction(SettingsAction.BackupDestinationCancelled)
                            launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.backup_failed_snackbar))
                            }
                        }
                }
                is SettingsEvent.LaunchOpenBackupFile -> {
                    runCatching { openBackupLauncher.launch(BACKUP_OPEN_MIME_TYPES) }
                        .onFailure {
                            launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.restore_error_read_failed))
                            }
                        }
                }
                is SettingsEvent.ShowSnackbar -> launch {
                    val actionLabel = event.retryAction?.let { resources.getString(R.string.error_retry) }
                    val result = snackbarHostState.showSnackbar(
                        message = resources.getString(event.messageRes),
                        actionLabel = actionLabel,
                    )
                    if (result == SnackbarResult.ActionPerformed && event.retryAction != null) {
                        viewModel.onAction(event.retryAction)
                    }
                }
            }
        }
    }

    SettingsContent(
        state = uiState,
        snackbarHostState = snackbarHostState,
        pinningCapabilities = QuickAccessPinningCapabilities(canRequestAddTile, canPinShortcut, canPinWidget),
        monetizationEnabled = BuildConfig.MONETIZATION_ENABLED,
        versionName = BuildConfig.VERSION_NAME,
        focusSection = focusSection,
        onOpenMaskHygiene = onOpenMaskHygiene,
        onAction = { action ->
            dispatchSettingsAction(
                action, context, scope, snackbarHostState, onNavigateBack, viewModel::onAction,
            )
        },
    )
}

@Composable
internal fun SettingsContent(
    state: SettingsUiState,
    snackbarHostState: SnackbarHostState,
    onAction: (SettingsAction) -> Unit,
    pinningCapabilities: QuickAccessPinningCapabilities = QuickAccessPinningCapabilities(),
    monetizationEnabled: Boolean = true,
    versionName: String = "1.0.0",
    focusSection: SettingsSectionFocus? = null,
    onOpenMaskHygiene: () -> Unit = {},
) {
    val context = LocalContext.current
    var activeDialog by rememberSaveable { mutableStateOf<SettingsDialog?>(null) }
    val moreApps = remember(context.packageName) { MoreApps.otherThan(context.packageName) }
    val backDesc = stringResource(R.string.navigate_back)
    val scrollState = rememberScrollState()
    val sectionOffsets = remember { mutableStateMapOf<SettingsSectionFocus, Int>() }
    var scrolledToFocus by rememberSaveable(focusSection) { mutableStateOf(false) }
    val targetOffset = focusSection?.let { sectionOffsets[it] }
    val reducedMotion = LocalReducedMotion.current
    val focusScrollSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(focusSection, targetOffset, scrolledToFocus) {
        if (focusSection != null && !scrolledToFocus && targetOffset != null) {
            if (reducedMotion) {
                scrollState.scrollTo(targetOffset)
            } else {
                scrollState.animateScrollTo(targetOffset, focusScrollSpec)
            }
            scrolledToFocus = true
        }
    }

    SettingsDialogHost(
        activeDialog = activeDialog,
        state = state,
        moreApps = moreApps,
        snackbarHostState = snackbarHostState,
        onDismissDialog = { activeDialog = null },
        onAction = onAction,
    )

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_title),
                        modifier = Modifier.screenHeading(),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { onAction(SettingsAction.NavigateBack) },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backDesc,
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(scrollState)
                .readableWidth(ContentWidth.Form)
                .padding(bottom = 32.dp),
        ) {
            SettingsAccountProSection(
                isDemo = state.isDemo,
                isPro = state.isPro,
                monetizationEnabled = monetizationEnabled,
                onAction = onAction,
                onOpenDialog = { activeDialog = it },
            )
            Column(
                modifier = Modifier.onGloballyPositioned { coords ->
                    sectionOffsets[SettingsSectionFocus.APPEARANCE] = coords.positionInParent().y.roundToInt()
                },
            ) {
                SettingsAppearanceSection(
                    monetizationEnabled = monetizationEnabled,
                    isPro = state.isPro,
                    accent = state.accent,
                    themeMode = state.themeMode,
                    selectedLanguage = state.selectedLanguage,
                    rowTapAction = state.rowTapAction,
                    swipeStartToEnd = state.swipeStartToEnd,
                    swipeEndToStart = state.swipeEndToStart,
                    confirmBeforeDisable = state.confirmBeforeDisable,
                    snackbarHostState = snackbarHostState,
                    onAction = onAction,
                    onOpenDialog = { activeDialog = it },
                )
            }
            Column(
                modifier = Modifier.onGloballyPositioned { coords ->
                    sectionOffsets[SettingsSectionFocus.QUICK_ACCESS] = coords.positionInParent().y.roundToInt()
                },
            ) {
                SettingsQuickAccessSection(
                    isDemo = state.isDemo,
                    defaultPrefix = state.defaultPrefix,
                    pinningCapabilities = pinningCapabilities,
                    appLockEnabled = state.appLockEnabled,
                    widgetShowAddresses = state.widgetShowAddresses,
                    autoOpenPinningSheet = focusSection == SettingsSectionFocus.QUICK_ACCESS &&
                        scrolledToFocus &&
                        !state.isDemo &&
                        state.isSignedIn,
                    onAction = onAction,
                    onOpenDialog = { activeDialog = it },
                )
            }
            Column(
                modifier = Modifier.onGloballyPositioned { coords ->
                    sectionOffsets[SettingsSectionFocus.WATCH_ALERTS] = coords.positionInParent().y.roundToInt()
                },
            ) {
                SettingsNotificationsSection(
                    isDemo = state.isDemo,
                    notificationStatus = state.notificationStatus,
                    watchInterval = state.watchInterval,
                    watchedCount = state.watchedCount,
                    onAction = onAction,
                    onOpenDialog = { activeDialog = it },
                )
            }
            SettingsPrivacyDataSection(
                isDemo = state.isDemo,
                monetizationEnabled = monetizationEnabled,
                isPro = state.isPro,
                appLockEnabled = state.appLockEnabled,
                appLockTimeout = state.appLockTimeout,
                crashReportingEnabled = state.crashReportingEnabled,
                hasRecentSearches = state.hasRecentSearches,
                exportInFlight = state.exportInFlight,
                backupInFlight = state.backupRestore.backupInFlight,
                restoreInFlight = state.backupRestore.restoreInFlight,
                onAction = onAction,
                onOpenDialog = { activeDialog = it },
                onOpenMaskHygiene = onOpenMaskHygiene,
            )
            SettingsAboutSection(
                moreApps = moreApps,
                snackbarHostState = snackbarHostState,
                onOpenDialog = { activeDialog = it },
            )
            Text(
                text = stringResource(R.string.settings_footer, versionName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 28.dp),
            )
        }
    }
}
