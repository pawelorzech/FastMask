package com.fastmask.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.outlined.AddToHomeScreen
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.DashboardCustomize
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SwipeLeft
import androidx.compose.material.icons.outlined.SwipeRight
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.ui.accessibility.screenHeading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.domain.model.Accent
import com.fastmask.domain.model.Language
import com.fastmask.domain.model.ProFeature
import com.fastmask.domain.model.SwipeAction
import com.fastmask.core.platform.csvShareIntent
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.quickmask.QuickAccessPinning
import com.fastmask.quickmask.ShortcutPinResult
import com.fastmask.quickmask.TileAddResult
import com.fastmask.quickmask.WidgetPinResult
import com.fastmask.ui.adaptive.HingeAwareAlertDialog
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.DialogTextButton
import com.fastmask.ui.components.expressive.ShapeBadge
import com.fastmask.ui.lock.canUseAppLock
import com.fastmask.ui.pro.style
import com.fastmask.ui.theme.FastMaskTheme
import com.fastmask.ui.theme.style
import com.fastmask.ui.widget.FastMaskWidgetReceiver
import kotlinx.coroutines.launch

internal data class SettingsViewState(
    val isDemo: Boolean = false,
    val isPro: Boolean = false,
    val accent: Accent = Accent.DYNAMIC,
    val appLockEnabled: Boolean? = false,
    val crashReportingEnabled: Boolean? = true,
    val quickMaskNotificationsEnabled: Boolean = true,
    val canRequestAddTile: Boolean = true,
    val canPinShortcut: Boolean = true,
    val canPinWidget: Boolean = true,
    val widgetShowAddresses: Boolean? = false,
    val swipeStartToEnd: SwipeAction = SwipeAction.DEFAULT_START_TO_END,
    val swipeEndToStart: SwipeAction = SwipeAction.DEFAULT_END_TO_START,
    val showNotificationRationale: Boolean = false,
    val selectedLanguage: Language? = null,
    val exportInFlight: Boolean = false,
    val showExportConfirmation: Boolean = false,
    val monetizationEnabled: Boolean = true,
    val versionName: String = "1.0.0",
)

internal class SettingsCallbacks(
    val onBack: () -> Unit = {},
    val onSignInFromDemo: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onProRowClick: () -> Unit = {},
    val onAccentSelected: (Accent) -> Unit = {},
    val onUnlockColors: () -> Unit = {},
    val onAppLockToggled: (Boolean) -> Unit = {},
    val onCrashReportingToggled: (Boolean) -> Unit = {},
    val onExportClick: () -> Unit = {},
    val onExportConfirmed: () -> Unit = {},
    val onExportDismissed: () -> Unit = {},
    val onLanguageSelected: (Language?) -> Unit = {},
    val onAddQuickSettingsTileClick: (onFallbackToManual: () -> Unit) -> Unit = {},
    val onAddCustomMaskTileClick: (onFallbackToManual: () -> Unit) -> Unit = {},
    val onPinShortcutClick: (onFallbackToManual: () -> Unit) -> Unit = {},
    val onPinCustomMaskShortcutClick: (onFallbackToManual: () -> Unit) -> Unit = {},
    val onPinWidgetClick: (onFallbackToManual: () -> Unit) -> Unit = {},
    val onWidgetShowAddressesToggled: (Boolean) -> Unit = {},
    val onSwipeStartToEndSelected: (SwipeAction) -> Unit = {},
    val onSwipeEndToStartSelected: (SwipeAction) -> Unit = {},
    val onQuickMaskNotificationsClick: () -> Unit = {},
    val onNotificationRationaleConfirmed: () -> Unit = {},
    val onNotificationRationaleDismissed: () -> Unit = {},
)

@Composable
fun SettingsScreen(
    onNavigateBack: () -> Unit,
    onLogout: () -> Unit,
    onSignInFromDemo: () -> Unit,
    onNavigateToPro: (String) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val session by viewModel.session.collectAsStateWithLifecycle()
    val proStatus by viewModel.proStatus.collectAsStateWithLifecycle()
    val selectedAccent by viewModel.accent.collectAsStateWithLifecycle()
    val appLockEnabled by viewModel.appLockEnabled.collectAsStateWithLifecycle()
    val widgetShowAddresses by viewModel.widgetShowAddresses.collectAsStateWithLifecycle()
    val swipeStartToEnd by viewModel.swipeStartToEnd.collectAsStateWithLifecycle()
    val swipeEndToStart by viewModel.swipeEndToStart.collectAsStateWithLifecycle()
    val crashReportingEnabled by viewModel.crashReportingEnabled.collectAsStateWithLifecycle()
    val quickMaskNotificationsEnabled by viewModel.quickMaskNotificationsEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val exportWriteFailedMessage = stringResource(R.string.settings_export_failed_write)
    val exportChooserTitle = stringResource(R.string.settings_export_title)
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)
    val tileAddedMessage = stringResource(R.string.settings_quick_access_tile_added)
    val tileAlreadyAddedMessage = stringResource(R.string.settings_quick_access_tile_already_added)
    val shortcutRequestedMessage = stringResource(R.string.settings_quick_access_shortcut_requested)
    val widgetRequestedMessage = stringResource(R.string.settings_quick_access_widget_requested)
    val canRequestAddTile = remember { QuickAccessPinning.canRequestAddTile() }
    var canPinShortcut by remember(context) {
        mutableStateOf(QuickAccessPinning.isPinShortcutSupported(context))
    }
    var canPinWidget by remember(context) {
        mutableStateOf(QuickAccessPinning.isPinWidgetSupported(context))
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        viewModel.onNotificationPermissionResult()
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshQuickMaskNotifications()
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
                // Snackbars are launched, not awaited: showSnackbar suspends until the
                // snackbar is gone, which would hold up OpenPro/LoggedOut/GoToSignIn.
                is SettingsEvent.ExportFailed ->
                    launch { snackbarHostState.showSnackbar(resources.getString(event.messageRes)) }
                is SettingsEvent.ShareCsv -> {
                    runCatching {
                        val send = csvShareIntent(context, event.file)
                        context.startActivity(Intent.createChooser(send, exportChooserTitle))
                    }.onFailure {
                        launch { snackbarHostState.showSnackbar(exportWriteFailedMessage) }
                    }
                }
                is SettingsEvent.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        val launched = runCatching {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }.isSuccess
                        if (launched) {
                            viewModel.onNotificationPermissionLaunched()
                        }
                    } else {
                        if (!openAppNotificationSettings(context)) {
                            launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                        }
                    }
                }
                is SettingsEvent.OpenNotificationSettings -> {
                    if (!openAppNotificationSettings(context)) {
                        launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                    }
                }
            }
        }
    }

    SettingsContent(
        state = SettingsViewState(
            isDemo = session.isDemo,
            isPro = proStatus.isPro,
            accent = selectedAccent.shownFor(proStatus),
            appLockEnabled = appLockEnabled,
            crashReportingEnabled = crashReportingEnabled,
            quickMaskNotificationsEnabled = quickMaskNotificationsEnabled,
            canRequestAddTile = canRequestAddTile,
            canPinShortcut = canPinShortcut,
            canPinWidget = canPinWidget,
            widgetShowAddresses = widgetShowAddresses,
            swipeStartToEnd = swipeStartToEnd,
            swipeEndToStart = swipeEndToStart,
            showNotificationRationale = uiState.pendingNotificationRationale != null,
            selectedLanguage = uiState.selectedLanguage,
            exportInFlight = uiState.exportInFlight,
            showExportConfirmation = uiState.showExportConfirmation,
            monetizationEnabled = BuildConfig.MONETIZATION_ENABLED,
            versionName = BuildConfig.VERSION_NAME,
        ),
        snackbarHostState = snackbarHostState,
        callbacks = SettingsCallbacks(
            onBack = onNavigateBack,
            onSignInFromDemo = viewModel::exitDemoMode,
            onSignOut = viewModel::logout,
            onProRowClick = viewModel::onProRowClick,
            onAccentSelected = viewModel::onAccentSelected,
            onUnlockColors = viewModel::onAccentClick,
            onAppLockToggled = viewModel::onAppLockToggled,
            onCrashReportingToggled = viewModel::onCrashReportingToggled,
            onExportClick = viewModel::onExportClick,
            onExportConfirmed = viewModel::onExportConfirmed,
            onExportDismissed = viewModel::onExportConfirmationDismissed,
            onLanguageSelected = viewModel::onLanguageSelected,
            onAddQuickSettingsTileClick = { onFallbackToManual ->
                QuickAccessPinning.requestAddQuickSettingsTile(context) { result ->
                    when (result) {
                        TileAddResult.ADDED -> {
                            scope.launch { snackbarHostState.showSnackbar(tileAddedMessage) }
                            viewModel.onQuickAccessPinned(shouldShowNotificationRationale(context))
                        }
                        TileAddResult.ALREADY_ADDED -> {
                            scope.launch { snackbarHostState.showSnackbar(tileAlreadyAddedMessage) }
                            viewModel.onQuickAccessPinned(shouldShowNotificationRationale(context))
                        }
                        TileAddResult.CANCELLED -> Unit
                        TileAddResult.UNSUPPORTED,
                        TileAddResult.FAILED -> onFallbackToManual()
                    }
                }
            },
            onAddCustomMaskTileClick = { onFallbackToManual ->
                QuickAccessPinning.requestAddCustomMaskTile(context) { result ->
                    when (result) {
                        TileAddResult.ADDED -> {
                            scope.launch { snackbarHostState.showSnackbar(tileAddedMessage) }
                        }
                        TileAddResult.ALREADY_ADDED -> {
                            scope.launch { snackbarHostState.showSnackbar(tileAlreadyAddedMessage) }
                        }
                        TileAddResult.CANCELLED -> Unit
                        TileAddResult.UNSUPPORTED,
                        TileAddResult.FAILED -> onFallbackToManual()
                    }
                }
            },
            onPinShortcutClick = { onFallbackToManual ->
                when (QuickAccessPinning.requestPinQuickMaskShortcut(context)) {
                    ShortcutPinResult.REQUESTED -> {
                        scope.launch { snackbarHostState.showSnackbar(shortcutRequestedMessage) }
                        viewModel.onQuickAccessPinned(shouldShowNotificationRationale(context))
                    }
                    ShortcutPinResult.UNSUPPORTED -> onFallbackToManual()
                }
            },
            onPinCustomMaskShortcutClick = { onFallbackToManual ->
                when (QuickAccessPinning.requestPinCustomMaskShortcut(context)) {
                    ShortcutPinResult.REQUESTED -> {
                        scope.launch { snackbarHostState.showSnackbar(shortcutRequestedMessage) }
                    }
                    ShortcutPinResult.UNSUPPORTED -> onFallbackToManual()
                }
            },
            onPinWidgetClick = { onFallbackToManual ->
                val provider = ComponentName(context, FastMaskWidgetReceiver::class.java)
                when (QuickAccessPinning.requestPinWidget(context, provider)) {
                    WidgetPinResult.REQUESTED -> {
                        scope.launch { snackbarHostState.showSnackbar(widgetRequestedMessage) }
                        viewModel.onQuickAccessPinned(shouldShowNotificationRationale(context))
                    }
                    WidgetPinResult.UNSUPPORTED -> onFallbackToManual()
                }
            },
            onWidgetShowAddressesToggled = viewModel::onWidgetShowAddressesToggled,
            onSwipeStartToEndSelected = viewModel::onSwipeStartToEndSelected,
            onSwipeEndToStartSelected = viewModel::onSwipeEndToStartSelected,
            onQuickMaskNotificationsClick = {
                viewModel.onQuickMaskNotificationsClick(shouldShowNotificationRationale(context))
            },
            onNotificationRationaleConfirmed = viewModel::onNotificationRationaleConfirmed,
            onNotificationRationaleDismissed = viewModel::onNotificationRationaleDismissed,
        ),
    )
}

@Composable
internal fun SettingsContent(
    state: SettingsViewState,
    snackbarHostState: SnackbarHostState,
    callbacks: SettingsCallbacks,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    // The two settings are start/end based and the rows name a physical direction, which flips in RTL.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val startToEndTitle = if (rtl) R.string.settings_swipe_left else R.string.settings_swipe_right
    val startToEndIcon = if (rtl) Icons.Outlined.SwipeLeft else Icons.Outlined.SwipeRight
    val endToStartTitle = if (rtl) R.string.settings_swipe_right else R.string.settings_swipe_left
    val endToStartIcon = if (rtl) Icons.Outlined.SwipeRight else Icons.Outlined.SwipeLeft
    var showSwipeStartToEndDialog by rememberSaveable { mutableStateOf(false) }
    var showSwipeEndToStartDialog by rememberSaveable { mutableStateOf(false) }
    var showLockUnavailableDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by rememberSaveable { mutableStateOf(false) }
    var showLicensesDialog by rememberSaveable { mutableStateOf(false) }
    var showMoreAppsDialog by rememberSaveable { mutableStateOf(false) }
    var showTileManualDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomTileManualDialog by rememberSaveable { mutableStateOf(false) }
    var showShortcutManualDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomShortcutManualDialog by rememberSaveable { mutableStateOf(false) }
    var showWidgetManualDialog by rememberSaveable { mutableStateOf(false) }
    val moreApps = remember(context.packageName) { MoreApps.otherThan(context.packageName) }

    val colorsLockedMessage = stringResource(R.string.pro_feature_locked)
    val unlockLabel = stringResource(R.string.settings_colors_unlock)
    val noAppForLinkMessage = stringResource(R.string.error_no_app_for_link)
    val feedbackSubject = stringResource(R.string.settings_feedback_subject)
    val supportEmail = stringResource(R.string.support_email)
    val backDesc = stringResource(R.string.navigate_back)
    val isPro = state.isPro

    if (showLanguageDialog) {
        LanguagePickerDialog(
            selected = state.selectedLanguage,
            onSelect = {
                callbacks.onLanguageSelected(it)
                showLanguageDialog = false
            },
            onDismiss = { showLanguageDialog = false },
        )
    }

    if (showSwipeStartToEndDialog) {
        SwipeActionPickerDialog(
            title = stringResource(startToEndTitle),
            icon = startToEndIcon,
            selected = state.swipeStartToEnd,
            onSelect = {
                callbacks.onSwipeStartToEndSelected(it)
                showSwipeStartToEndDialog = false
            },
            onDismiss = { showSwipeStartToEndDialog = false },
        )
    }

    if (showSwipeEndToStartDialog) {
        SwipeActionPickerDialog(
            title = stringResource(endToStartTitle),
            icon = endToStartIcon,
            selected = state.swipeEndToStart,
            onSelect = {
                callbacks.onSwipeEndToStartSelected(it)
                showSwipeEndToStartDialog = false
            },
            onDismiss = { showSwipeEndToStartDialog = false },
        )
    }

    if (state.showExportConfirmation) {
        ConfirmDialog(
            title = stringResource(R.string.settings_export_title),
            message = stringResource(R.string.settings_export_confirm_message),
            confirmText = stringResource(R.string.settings_export_title),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = callbacks.onExportConfirmed,
            onDismiss = callbacks.onExportDismissed,
            destructive = false,
            icon = ProFeature.EXPORT.style.icon,
        )
    }

    if (showLicensesDialog) {
        LicensesDialog(onDismiss = { showLicensesDialog = false })
    }

    if (showMoreAppsDialog) {
        MoreAppsDialog(
            apps = moreApps,
            onOpenApp = { app ->
                if (!MoreApps.open(context, app.packageId)) {
                    showMoreAppsDialog = false
                    scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                }
            },
            onDismiss = { showMoreAppsDialog = false },
        )
    }

    if (showLogoutDialog) {
        ConfirmDialog(
            title = stringResource(R.string.logout_confirm_title),
            message = stringResource(R.string.logout_confirm_message),
            confirmText = stringResource(R.string.settings_logout),
            dismissText = stringResource(R.string.action_cancel),
            onConfirm = {
                showLogoutDialog = false
                callbacks.onSignOut()
            },
            onDismiss = { showLogoutDialog = false },
            icon = Icons.AutoMirrored.Filled.Logout,
        )
    }

    if (showLockUnavailableDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showLockUnavailableDialog = false },
            icon = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_app_lock)) },
            text = { Text(stringResource(R.string.settings_app_lock_unavailable)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showLockUnavailableDialog = false },
                )
            },
        )
    }

    if (showTileManualDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showTileManualDialog = false },
            icon = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_quick_access_tile_title)) },
            text = { Text(stringResource(R.string.settings_quick_access_tile_manual_instructions)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showTileManualDialog = false },
                )
            },
        )
    }

    if (showCustomTileManualDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showCustomTileManualDialog = false },
            icon = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_quick_access_custom_tile_title)) },
            text = { Text(stringResource(R.string.settings_quick_access_custom_tile_manual_instructions)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showCustomTileManualDialog = false },
                )
            },
        )
    }

    if (showShortcutManualDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showShortcutManualDialog = false },
            icon = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_quick_access_shortcut_title)) },
            text = { Text(stringResource(R.string.settings_quick_access_shortcut_manual_instructions)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showShortcutManualDialog = false },
                )
            },
        )
    }

    if (showCustomShortcutManualDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showCustomShortcutManualDialog = false },
            icon = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_quick_access_custom_shortcut_title)) },
            text = { Text(stringResource(R.string.settings_quick_access_custom_shortcut_manual_instructions)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showCustomShortcutManualDialog = false },
                )
            },
        )
    }

    if (showWidgetManualDialog) {
        HingeAwareAlertDialog(
            onDismissRequest = { showWidgetManualDialog = false },
            icon = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
            title = { Text(stringResource(R.string.settings_quick_access_widget_title)) },
            text = { Text(stringResource(R.string.settings_quick_access_widget_manual_instructions)) },
            confirmButton = {
                DialogTextButton(
                    text = stringResource(R.string.action_ok),
                    onClick = { showWidgetManualDialog = false },
                )
            },
        )
    }

    if (state.showNotificationRationale) {
        ConfirmDialog(
            title = stringResource(R.string.quick_mask_notification_rationale_title),
            message = stringResource(R.string.quick_mask_notification_rationale_message),
            confirmText = stringResource(R.string.quick_mask_notification_rationale_confirm),
            dismissText = stringResource(R.string.quick_mask_notification_rationale_dismiss),
            onConfirm = callbacks.onNotificationRationaleConfirmed,
            onDismiss = callbacks.onNotificationRationaleDismissed,
            destructive = false,
            confirmHaptic = true,
            icon = Icons.Outlined.Notifications,
        )
    }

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
                    IconButton(onClick = callbacks.onBack, shapes = IconButtonDefaults.shapes()) {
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
                .verticalScroll(rememberScrollState())
                .readableWidth(ContentWidth.Form)
                .padding(bottom = 32.dp),
        ) {
            SettingsSection(title = stringResource(R.string.settings_demo_section)) {
                if (state.isDemo) {
                    add { index, count ->
                        StaticSegment(index, count) {
                            Icon(
                                imageVector = Icons.Filled.Science,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_demo_description),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = callbacks.onSignInFromDemo,
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(stringResource(R.string.settings_signin_with_fastmail))
                                }
                            }
                        }
                    }
                } else {
                    add { index, count ->
                        SettingsRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_logout),
                            labelColor = MaterialTheme.colorScheme.error,
                            supporting = stringResource(R.string.settings_logout_description),
                            leading = {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Logout,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                            onClick = { showLogoutDialog = true },
                        )
                    }
                }
            }

            if (state.monetizationEnabled) {
                SettingsSection(title = stringResource(R.string.settings_pro_section)) {
                    add { index, count ->
                        SettingsRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_pro_row_title),
                            supporting = if (isPro) {
                                stringResource(R.string.settings_pro_value_active)
                            } else {
                                stringResource(R.string.settings_pro_value_free)
                            },
                            leading = { ShapeBadge(MaterialShapes.Sunny, Icons.Filled.WorkspacePremium, size = 40.dp) },
                            trailing = { ChevronIcon() },
                            onClick = callbacks.onProRowClick,
                        )
                    }
                }
            }

            SettingsSection(title = stringResource(R.string.settings_appearance_section)) {
                if (state.monetizationEnabled) {
                    add { index, count ->
                        StaticSegment(index, count) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.settings_accent),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(state.accent.style.nameRes),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(8.dp))
                                ColorSwatchRow(
                                    selected = state.accent,
                                    isPro = isPro,
                                    onSelect = callbacks.onAccentSelected,
                                    onLockedTap = {
                                        scope.launch {
                                            // Repeated taps replace the snackbar instead of queueing a new one each.
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            val result = snackbarHostState.showSnackbar(
                                                message = colorsLockedMessage,
                                                actionLabel = unlockLabel,
                                                duration = SnackbarDuration.Short,
                                            )
                                            if (result == SnackbarResult.ActionPerformed) {
                                                callbacks.onUnlockColors()
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_language),
                        supporting = state.selectedLanguage?.let { stringResource(it.displayNameRes) }
                            ?: stringResource(R.string.settings_system_default),
                        leading = { Icon(Icons.Outlined.Language, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        onClick = { showLanguageDialog = true },
                    )
                }
            }

            SettingsSection(title = stringResource(R.string.settings_swipe_actions_section)) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(startToEndTitle),
                        supporting = stringResource(state.swipeStartToEnd.labelRes),
                        leading = { Icon(startToEndIcon, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        onClick = { showSwipeStartToEndDialog = true },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(endToStartTitle),
                        supporting = stringResource(state.swipeEndToStart.labelRes),
                        leading = { Icon(endToStartIcon, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        onClick = { showSwipeEndToStartDialog = true },
                    )
                }
            }

            SettingsSection(title = stringResource(R.string.settings_quick_access_section)) {
                if (state.isDemo) {
                    add { index, count ->
                        StaticSegment(index, count) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = stringResource(R.string.settings_quick_access_demo_note),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_tile_title),
                        supporting = if (state.canRequestAddTile) {
                            stringResource(R.string.settings_quick_access_tile_description)
                        } else {
                            stringResource(R.string.settings_quick_access_tile_manual_summary)
                        },
                        leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = {
                            if (state.canRequestAddTile) {
                                callbacks.onAddQuickSettingsTileClick { showTileManualDialog = true }
                            } else {
                                showTileManualDialog = true
                            }
                        },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_custom_tile_title),
                        supporting = if (state.canRequestAddTile) {
                            stringResource(R.string.settings_quick_access_custom_tile_description)
                        } else {
                            stringResource(R.string.settings_quick_access_custom_tile_manual_summary)
                        },
                        leading = { Icon(Icons.Outlined.DashboardCustomize, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = {
                            if (state.canRequestAddTile) {
                                callbacks.onAddCustomMaskTileClick { showCustomTileManualDialog = true }
                            } else {
                                showCustomTileManualDialog = true
                            }
                        },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_shortcut_title),
                        supporting = if (state.canPinShortcut) {
                            stringResource(R.string.settings_quick_access_shortcut_description)
                        } else {
                            stringResource(R.string.settings_quick_access_shortcut_manual_summary)
                        },
                        leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = {
                            if (state.canPinShortcut) {
                                callbacks.onPinShortcutClick { showShortcutManualDialog = true }
                            } else {
                                showShortcutManualDialog = true
                            }
                        },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_custom_shortcut_title),
                        supporting = if (state.canPinShortcut) {
                            stringResource(R.string.settings_quick_access_custom_shortcut_description)
                        } else {
                            stringResource(R.string.settings_quick_access_custom_shortcut_manual_summary)
                        },
                        leading = { Icon(Icons.AutoMirrored.Outlined.AddToHomeScreen, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = {
                            if (state.canPinShortcut) {
                                callbacks.onPinCustomMaskShortcutClick { showCustomShortcutManualDialog = true }
                            } else {
                                showCustomShortcutManualDialog = true
                            }
                        },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_widget_title),
                        supporting = if (state.canPinWidget) {
                            stringResource(R.string.settings_quick_access_widget_description)
                        } else {
                            stringResource(R.string.settings_quick_access_widget_manual_summary)
                        },
                        leading = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = {
                            if (state.canPinWidget) {
                                callbacks.onPinWidgetClick { showWidgetManualDialog = true }
                            } else {
                                showWidgetManualDialog = true
                            }
                        },
                    )
                }
                if (!state.isDemo) {
                    add { index, count ->
                        SettingsToggleRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_widget_addresses_title),
                            supporting = stringResource(
                                if (state.appLockEnabled == true) {
                                    R.string.settings_widget_addresses_app_lock
                                } else {
                                    R.string.settings_widget_addresses_description
                                },
                            ),
                            leading = { Icon(Icons.Outlined.Visibility, contentDescription = null) },
                            checked = state.widgetShowAddresses,
                            onCheckedChange = callbacks.onWidgetShowAddressesToggled,
                        )
                    }
                }
                add { index, count ->
                    SettingsInfoRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_access_share_title),
                        supporting = stringResource(R.string.settings_quick_access_share_description),
                        leading = { Icon(Icons.Outlined.Share, contentDescription = null) },
                    )
                }
                add { index, count ->
                    // Not gated on Pro: every user can recover Quick Mask notifications and Undo.
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_quick_mask_notifications),
                        supporting = if (state.quickMaskNotificationsEnabled) {
                            stringResource(R.string.settings_quick_mask_notifications_on)
                        } else {
                            stringResource(R.string.settings_quick_mask_notifications_off)
                        },
                        leading = {
                            Icon(
                                imageVector = if (state.quickMaskNotificationsEnabled) {
                                    Icons.Outlined.Notifications
                                } else {
                                    Icons.Outlined.NotificationsOff
                                },
                                contentDescription = null,
                            )
                        },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = callbacks.onQuickMaskNotificationsClick,
                    )
                }
            }

            SettingsSection(title = stringResource(R.string.settings_privacy_section)) {
                if (state.monetizationEnabled || state.appLockEnabled == true) {
                    add { index, count ->
                        // An armed lock keeps its switch even without Pro so it can always be turned off.
                        when {
                            isPro || state.appLockEnabled == true -> {
                                SettingsToggleRow(
                                    index = index,
                                    count = count,
                                    label = stringResource(R.string.settings_app_lock),
                                    supporting = stringResource(R.string.settings_app_lock_description),
                                    leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                                    // The preference alone: the switch reports the lock that is actually
                                    // armed, not the entitlement behind it.
                                    checked = state.appLockEnabled,
                                    onCheckedChange = { enabled ->
                                        if (enabled && isPro && !canUseAppLock(context)) {
                                            showLockUnavailableDialog = true
                                        } else {
                                            callbacks.onAppLockToggled(enabled)
                                        }
                                    },
                                )
                            }
                            state.appLockEnabled == false -> {
                                SettingsRow(
                                    index = index,
                                    count = count,
                                    label = stringResource(R.string.settings_app_lock),
                                    supporting = stringResource(R.string.pro_feature_locked),
                                    leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                                    trailing = { Icon(Icons.Filled.Lock, contentDescription = null) },
                                    onClick = { callbacks.onAppLockToggled(true) },
                                )
                            }
                            else -> {
                                // Still loading from DataStore: hold the switch slot empty rather than
                                // flashing a locked row or an inverted toggle for a lapsed Pro lock.
                                SettingsToggleRow(
                                    index = index,
                                    count = count,
                                    label = stringResource(R.string.settings_app_lock),
                                    supporting = stringResource(R.string.settings_app_lock_description),
                                    leading = { Icon(ProFeature.APP_LOCK.style.icon, contentDescription = null) },
                                    checked = null,
                                    onCheckedChange = {},
                                )
                            }
                        }
                    }
                }
                add { index, count ->
                    // Not gated on Pro: a privacy control every user must reach.
                    SettingsToggleRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_crash_reporting),
                        supporting = stringResource(R.string.settings_crash_reporting_description),
                        leading = { Icon(Icons.Outlined.BugReport, contentDescription = null) },
                        checked = state.crashReportingEnabled,
                        onCheckedChange = callbacks.onCrashReportingToggled,
                    )
                }
            }

            if (state.monetizationEnabled) {
                SettingsSection(title = stringResource(R.string.settings_data_section)) {
                    add { index, count ->
                        SettingsRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.settings_export_title),
                            supporting = if (isPro) {
                                stringResource(R.string.settings_export_description)
                            } else {
                                stringResource(R.string.pro_feature_locked)
                            },
                            leading = { Icon(ProFeature.EXPORT.style.icon, contentDescription = null) },
                            trailing = {
                                if (isPro) ChevronIcon() else Icon(Icons.Filled.Lock, contentDescription = null)
                            },
                            showProgress = state.exportInFlight,
                            progressDescription = stringResource(R.string.state_working),
                            onClick = callbacks.onExportClick,
                        )
                    }
                }
            }

            SettingsSection(title = stringResource(R.string.settings_about_section)) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_licenses_title),
                        supporting = stringResource(R.string.settings_licenses_description),
                        leading = { Icon(Icons.Filled.Description, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        onClick = { showLicensesDialog = true },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_rate),
                        leading = { Icon(Icons.Filled.Star, contentDescription = null) },
                        onClick = {
                            if (!MoreApps.open(context, context.packageName)) {
                                scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                            }
                        },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_contact),
                        supporting = stringResource(R.string.settings_contact_description),
                        leading = { Icon(Icons.Filled.Mail, contentDescription = null) },
                        onClick = {
                            val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
                                data = Uri.parse("mailto:")
                                putExtra(Intent.EXTRA_EMAIL, arrayOf(supportEmail))
                                putExtra(Intent.EXTRA_SUBJECT, feedbackSubject)
                            }
                            // No resolveActivity() pre-check: on Android 11+ it is
                            // package-visibility filtered and can report no handler for
                            // mailto: even with a mail app installed.
                            if (!openExternalIntent(context, emailIntent)) {
                                scope.launch { snackbarHostState.showSnackbar(noAppForLinkMessage) }
                            }
                        },
                    )
                }
                if (moreApps.isNotEmpty()) {
                    add { index, count ->
                        SettingsRow(
                            index = index,
                            count = count,
                            label = stringResource(R.string.more_apps_title),
                            supporting = stringResource(R.string.more_apps_summary, moreApps.size),
                            leading = { Icon(Icons.Filled.Apps, contentDescription = null) },
                            trailing = { ChevronIcon() },
                            onClick = { showMoreAppsDialog = true },
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.settings_footer, state.versionName),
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

private fun openAppNotificationSettings(context: Context): Boolean {
    val notificationSettings = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    if (openExternalIntent(context, notificationSettings)) return true
    val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", context.packageName, null)
    }
    return openExternalIntent(context, appDetails)
}

private fun shouldShowNotificationRationale(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.findActivity()?.let { activity ->
            ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        } ?: false
    } else {
        false
    }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun SettingsPreviewHost(state: SettingsViewState, accent: Accent = Accent.DYNAMIC) {
    FastMaskTheme(accent = accent) {
        SettingsContent(
            state = state,
            snackbarHostState = remember { SnackbarHostState() },
            callbacks = SettingsCallbacks(),
        )
    }
}

@Preview(name = "Free", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsFreePreview() = SettingsPreviewHost(SettingsViewState())

@Preview(
    name = "Free dark",
    showBackground = true,
    heightDp = 1500,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SettingsFreeDarkPreview() = SettingsPreviewHost(SettingsViewState())

@Preview(name = "Pro, plum", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsProPreview() = SettingsPreviewHost(
    SettingsViewState(isPro = true, accent = Accent.PLUM, appLockEnabled = true, selectedLanguage = Language.ENGLISH),
    accent = Accent.PLUM,
)

@Preview(
    name = "Pro dark",
    showBackground = true,
    heightDp = 1500,
    uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
private fun SettingsProDarkPreview() = SettingsPreviewHost(
    SettingsViewState(isPro = true, accent = Accent.COBALT, exportInFlight = true),
    accent = Accent.COBALT,
)

@Preview(name = "Demo", showBackground = true, heightDp = 1500)
@Composable
private fun SettingsDemoPreview() = SettingsPreviewHost(SettingsViewState(isDemo = true))
