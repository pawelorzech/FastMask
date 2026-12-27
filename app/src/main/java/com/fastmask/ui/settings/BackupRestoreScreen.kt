package com.fastmask.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoDelete
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.R
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import kotlinx.coroutines.launch

private enum class BackupRestorePickerDialog {
    FREQUENCY,
    RETENTION,
}

@Composable
fun BackupRestoreScreen(
    onNavigateBack: () -> Unit,
    viewModel: BackupRestoreViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val openFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri == null) {
            viewModel.onAction(BackupRestoreAction.FolderSelectionCancelled)
        } else {
            scope.launch {
                val displayName = takeBackupFolderPermission(context, treeUri)
                if (displayName != null) {
                    viewModel.onAction(BackupRestoreAction.FolderSelected(treeUri.toString(), displayName))
                } else {
                    viewModel.onAction(BackupRestoreAction.FolderSelectionFailed)
                }
            }
        }
    }

    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BACKUP_MIME_TYPE),
    ) { uri ->
        if (uri == null) {
            viewModel.onAction(BackupRestoreAction.Manual(SettingsAction.BackupDestinationCancelled))
        } else {
            viewModel.onAction(
                BackupRestoreAction.Manual(
                    SettingsAction.BackupDestinationSelected(
                        discard = { onlyIfEmpty -> deleteBackupDocument(context, uri, onlyIfEmpty) },
                        writeBytes = { bytes -> writeBackupBytesToUri(context, uri, bytes) },
                    ),
                ),
            )
        }
    }

    val openBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val loaded = readBackupFromUri(context, uri)
                if (loaded != null) {
                    viewModel.onAction(
                        BackupRestoreAction.Manual(SettingsAction.RestoreFileLoaded(loaded.first, loaded.second)),
                    )
                } else {
                    viewModel.onAction(BackupRestoreAction.Manual(SettingsAction.RestoreFileReadFailed))
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                BackupRestoreEvent.LaunchChooseFolder -> {
                    runCatching { openFolderLauncher.launch(null) }
                        .onFailure {
                            viewModel.onAction(BackupRestoreAction.FolderSelectionFailed)
                        }
                }
                is BackupRestoreEvent.LaunchCreateBackupFile -> {
                    runCatching { createBackupLauncher.launch(event.suggestedFileName) }
                        .onFailure {
                            viewModel.onAction(BackupRestoreAction.Manual(SettingsAction.BackupDestinationCancelled))
                            launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.backup_failed_snackbar))
                            }
                        }
                }
                BackupRestoreEvent.LaunchOpenBackupFile -> {
                    runCatching { openBackupLauncher.launch(BACKUP_OPEN_MIME_TYPES) }
                        .onFailure {
                            launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.restore_error_read_failed))
                            }
                        }
                }
                is BackupRestoreEvent.ShowSnackbar -> {
                    launch { snackbarHostState.showSnackbar(resources.getString(event.messageRes)) }
                }
            }
        }
    }

    BackupRestoreContent(
        state = uiState,
        snackbarHostState = snackbarHostState,
        onAction = { action ->
            if (action is BackupRestoreAction.NavigateBack) {
                onNavigateBack()
            } else {
                viewModel.onAction(action)
            }
        },
    )
}

@Composable
internal fun BackupRestoreContent(
    state: BackupRestoreScreenUiState,
    snackbarHostState: SnackbarHostState,
    onAction: (BackupRestoreAction) -> Unit,
) {
    var activePicker by rememberSaveable { mutableStateOf<BackupRestorePickerDialog?>(null) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    when (activePicker) {
        BackupRestorePickerDialog.FREQUENCY -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.backup_restore_frequency_title),
                icon = Icons.Outlined.Schedule,
                options = AutoBackupFrequency.entries,
                selected = state.autoBackup.frequency,
                labelOf = { stringResource(it.labelRes) },
                onSelect = {
                    onAction(BackupRestoreAction.SelectFrequency(it))
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }
        BackupRestorePickerDialog.RETENTION -> {
            SettingsRadioPickerDialog(
                title = stringResource(R.string.backup_restore_retention_title),
                icon = Icons.Outlined.AutoDelete,
                options = AutoBackupRetention.entries,
                selected = state.autoBackup.retention,
                labelOf = { stringResource(R.string.backup_restore_retention_days, it.days) },
                onSelect = {
                    onAction(BackupRestoreAction.SelectRetention(it))
                    activePicker = null
                },
                onDismiss = { activePicker = null },
            )
        }
        null -> Unit
    }

    if (state.showAutoPassphraseDialog) {
        BackupPassphraseDialog(
            onConfirm = { onAction(BackupRestoreAction.SubmitAutoPassphrase(it)) },
            onDismiss = { onAction(BackupRestoreAction.DismissAutoPassphraseDialog) },
            titleRes = if (state.isChangingAutoPassphrase) {
                R.string.backup_restore_auto_passphrase_change_title
            } else {
                R.string.backup_restore_auto_passphrase_set_title
            },
            messageRes = R.string.backup_restore_auto_passphrase_message,
            confirmTextRes = R.string.backup_restore_auto_passphrase_save,
        )
    }

    SettingsBackupDialogHost(
        backupState = state.manualBackup,
        onAction = { onAction(BackupRestoreAction.Manual(it)) },
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LargeFlexibleTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_backup_restore_title),
                        modifier = Modifier.screenHeading(),
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = { onAction(BackupRestoreAction.NavigateBack) },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.navigate_back),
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
            BackupStatusSummaryCard(
                config = state.autoBackup,
                autoBackupInFlight = state.autoBackupInFlight,
                onBackUpNow = { onAction(BackupRestoreAction.BackUpNow) },
                onChooseFolder = { onAction(BackupRestoreAction.ChooseFolder) },
                onSetPassphrase = { onAction(BackupRestoreAction.RequestAutoPassphrase) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            SettingsSection(title = stringResource(R.string.backup_restore_section_auto)) {
                add { index, count ->
                    SettingsToggleRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.backup_restore_auto_toggle_title),
                        supporting = stringResource(R.string.backup_restore_auto_toggle_description),
                        leading = { Icon(Icons.Outlined.Autorenew, contentDescription = null) },
                        checked = state.autoBackup.enabled,
                        onCheckedChange = { onAction(BackupRestoreAction.ToggleAutoBackup(it)) },
                        enabled = !state.isDemo,
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.backup_restore_folder_title),
                        supporting = state.autoBackup.folderDisplayName
                            ?: stringResource(R.string.backup_restore_folder_not_chosen),
                        leading = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = { onAction(BackupRestoreAction.ChooseFolder) },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.backup_restore_frequency_title),
                        supporting = stringResource(state.autoBackup.frequency.labelRes),
                        leading = { Icon(Icons.Outlined.Schedule, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = { activePicker = BackupRestorePickerDialog.FREQUENCY },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.backup_restore_retention_title),
                        supporting = stringResource(
                            R.string.backup_restore_retention_summary,
                            state.autoBackup.retention.days,
                        ),
                        leading = { Icon(Icons.Outlined.AutoDelete, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = { activePicker = BackupRestorePickerDialog.RETENTION },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.backup_restore_passphrase_title),
                        supporting = stringResource(
                            if (state.autoBackup.hasPassphrase) {
                                R.string.backup_restore_passphrase_stored
                            } else {
                                R.string.backup_restore_passphrase_not_set
                            },
                        ),
                        leading = { Icon(Icons.Outlined.Key, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        enabled = !state.isDemo,
                        onClick = { onAction(BackupRestoreAction.RequestAutoPassphrase) },
                    )
                }
            }

            SettingsSection(title = stringResource(R.string.backup_restore_section_manual)) {
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_backup_title),
                        supporting = stringResource(R.string.backup_restore_manual_backup_description),
                        leading = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        showProgress = state.manualBackup.backupInFlight,
                        progressDescription = stringResource(R.string.state_working),
                        enabled = !state.isDemo,
                        onClick = { onAction(BackupRestoreAction.Manual(SettingsAction.RequestBackup)) },
                    )
                }
                add { index, count ->
                    SettingsRow(
                        index = index,
                        count = count,
                        label = stringResource(R.string.settings_restore_title),
                        supporting = stringResource(R.string.settings_restore_description),
                        leading = { Icon(Icons.Outlined.Restore, contentDescription = null) },
                        trailing = { ChevronIcon() },
                        showProgress = state.manualBackup.restoreInFlight,
                        progressDescription = stringResource(R.string.state_working),
                        enabled = !state.isDemo,
                        onClick = { onAction(BackupRestoreAction.Manual(SettingsAction.RequestRestore)) },
                    )
                }
            }
        }
    }
}
