package com.fastmask.ui.errorlogs

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fastmask.BuildConfig
import com.fastmask.R
import com.fastmask.core.platform.copyToClipboard
import com.fastmask.core.platform.openExternalIntent
import com.fastmask.domain.diagnostics.LocalErrorEntry
import com.fastmask.domain.diagnostics.LocalErrorFormatter
import com.fastmask.domain.diagnostics.LocalErrorSubsystem
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.common.ContentWidth
import com.fastmask.ui.common.readableWidth
import com.fastmask.ui.components.expressive.SegmentedGap
import com.fastmask.ui.components.expressive.segmentedShape
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun ErrorLogsScreen(
    onNavigateBack: () -> Unit,
    viewModel: ErrorLogsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val supportEmail = stringResource(R.string.support_email)
    val supportSubject = stringResource(R.string.error_logs_support_subject)
    val copiedMessage = stringResource(R.string.error_logs_copied)
    val noMailAppCopiedMessage = stringResource(R.string.error_logs_no_mail_app_copied)
    val clearedMessage = stringResource(R.string.error_logs_cleared)

    ErrorLogsContent(
        state = uiState,
        snackbarHostState = snackbarHostState,
        onNavigateBack = onNavigateBack,
        onSelectFilter = viewModel::selectFilter,
        onToggleExpanded = viewModel::toggleExpanded,
        onCopy = {
            val text = viewModel.formatDiagnostics(BuildConfig.VERSION_NAME)
            if (text.isNotEmpty()) {
                copyToClipboard(context, text)
                scope.launch { snackbarHostState.showSnackbar(copiedMessage) }
            }
        },
        onSendToSupport = {
            val text = viewModel.formatDiagnostics(BuildConfig.VERSION_NAME)
            if (text.isNotEmpty()) {
                val emailIntent = buildSupportEmailIntent(
                    supportEmail = supportEmail,
                    subject = supportSubject,
                    body = text,
                )
                if (!openExternalIntent(context, emailIntent)) {
                    copyToClipboard(context, text)
                    scope.launch { snackbarHostState.showSnackbar(noMailAppCopiedMessage) }
                }
            }
        },
        onClear = {
            viewModel.clearLogs()
            scope.launch { snackbarHostState.showSnackbar(clearedMessage) }
        },
    )
}

internal fun buildSupportEmailIntent(
    supportEmail: String,
    subject: String,
    body: String,
): Intent = Intent(Intent.ACTION_SENDTO).apply {
    data = Uri.parse("mailto:")
    putExtra(Intent.EXTRA_EMAIL, arrayOf(supportEmail))
    putExtra(Intent.EXTRA_SUBJECT, subject)
    putExtra(Intent.EXTRA_TEXT, body)
}

@Composable
internal fun ErrorLogsContent(
    state: ErrorLogsUiState,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onSelectFilter: (ErrorLogFilter) -> Unit,
    onToggleExpanded: (String) -> Unit,
    onCopy: () -> Unit,
    onSendToSupport: () -> Unit,
    onClear: () -> Unit,
    nowEpochMs: Long = remember { System.currentTimeMillis() },
) {
    val backDesc = stringResource(R.string.navigate_back)
    val filteredEntries = state.filteredEntries
    val hasFiltered = filteredEntries.isNotEmpty()
    val hasAnyEntries = state.entries.isNotEmpty()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(
                        onClick = onNavigateBack,
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backDesc,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            ErrorLogsActionBar(
                hasFiltered = hasFiltered,
                hasAnyEntries = hasAnyEntries,
                onCopy = onCopy,
                onSendToSupport = onSendToSupport,
                onClear = onClear,
            )
        },
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .readableWidth(ContentWidth.Form),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 4.dp, bottom = 16.dp),
                ) {
                    Text(
                        text = stringResource(R.string.error_logs_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.screenHeading(),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.error_logs_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "filters") {
                ErrorLogFilterRow(
                    selected = state.selectedFilter,
                    onSelect = onSelectFilter,
                    modifier = Modifier.padding(bottom = 20.dp),
                )
            }

            if (filteredEntries.isEmpty()) {
                item(key = "empty") {
                    ErrorLogsEmptyState(
                        loggingEnabled = state.loggingEnabled,
                        hasAnyEntries = hasAnyEntries,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = filteredEntries,
                    key = { _, entry -> entry.id },
                ) { index, entry ->
                    ErrorLogRow(
                        entry = entry,
                        index = index,
                        count = filteredEntries.size,
                        expanded = entry.id in state.expandedIds,
                        nowEpochMs = nowEpochMs,
                        onToggle = { onToggleExpanded(entry.id) },
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .padding(bottom = if (index < filteredEntries.lastIndex) SegmentedGap else 0.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ErrorLogFilterRow(
    selected: ErrorLogFilter,
    onSelect: (ErrorLogFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(ErrorLogFilter.entries, key = { it.name }) { filter ->
            val isSelected = filter == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(filter) },
                label = { Text(stringResource(filter.labelRes())) },
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    containerColor = MaterialTheme.colorScheme.surface,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
                border = if (isSelected) {
                    null
                } else {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                },
            )
        }
    }
}

@Composable
private fun ErrorLogRow(
    entry: LocalErrorEntry,
    index: Int,
    count: Int,
    expanded: Boolean,
    nowEpochMs: Long,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = segmentedShape(index, count)
    val subsystemLabel = stringResource(entry.subsystem.labelRes())
    val titleText = buildString {
        append(subsystemLabel)
        append(" · ")
        append(entry.category)
        if (entry.httpStatus != null) {
            append(" (HTTP ")
            append(entry.httpStatus)
            append(')')
        }
    }
    val formattedTime = formatLogTimestamp(entry.timestampEpochMs, nowEpochMs)
    val expandedStateText = if (expanded) {
        stringResource(R.string.error_logs_row_expanded)
    } else {
        stringResource(R.string.error_logs_row_collapsed)
    }
    val codeText = if (entry.httpStatus != null) {
        "${entry.exceptionClass} (${entry.httpStatus})"
    } else {
        entry.exceptionClass
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = expandedStateText }
                .padding(16.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val badgeContainer = if (entry.isWarning) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
            }
            val badgeTint = if (entry.isWarning) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.error
            }
            val badgeIcon = if (entry.isWarning) {
                Icons.Outlined.WarningAmber
            } else {
                Icons.Outlined.ErrorOutline
            }
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(badgeContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = badgeIcon,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(20.dp),
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "$formattedTime · ${entry.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DetailLine(
                    label = stringResource(R.string.error_logs_detail_source),
                    value = entry.source,
                )
                DetailLine(
                    label = stringResource(R.string.error_logs_detail_code),
                    value = codeText,
                )
                DetailLine(
                    label = stringResource(R.string.error_logs_detail_message),
                    value = entry.message,
                )
            }
        }
    }
}

@Composable
private fun DetailLine(
    label: String,
    value: String,
) {
    val labelColor = MaterialTheme.colorScheme.onSurface
    val valueColor = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = labelColor)) {
                append(label)
                append(' ')
            }
            withStyle(SpanStyle(color = valueColor)) {
                append(value)
            }
        },
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun ErrorLogsEmptyState(
    loggingEnabled: Boolean,
    hasAnyEntries: Boolean,
    modifier: Modifier = Modifier,
) {
    val titleRes = when {
        !loggingEnabled && !hasAnyEntries -> R.string.error_logs_empty_disabled_title
        !hasAnyEntries -> R.string.error_logs_empty_title
        else -> R.string.error_logs_empty_filtered_title
    }
    val bodyRes = when {
        !loggingEnabled && !hasAnyEntries -> R.string.error_logs_empty_disabled_body
        !hasAnyEntries -> R.string.error_logs_empty_body
        else -> R.string.error_logs_empty_filtered_body
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ReceiptLong,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = stringResource(bodyRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ErrorLogsActionBar(
    hasFiltered: Boolean,
    hasAnyEntries: Boolean,
    onCopy: () -> Unit,
    onSendToSupport: () -> Unit,
    onClear: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(
                onClick = onCopy,
                enabled = hasFiltered,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.error_logs_copy),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Button(
                onClick = onSendToSupport,
                enabled = hasFiltered,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
            ) {
                Text(
                    text = stringResource(R.string.error_logs_send_support),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            TextButton(
                onClick = onClear,
                enabled = hasAnyEntries,
                shape = CircleShape,
                contentPadding = PaddingValues(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.error_logs_clear),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun formatLogTimestamp(
    epochMs: Long,
    nowEpochMs: Long,
): String {
    val resources = LocalResources.current
    val locale = remember(resources) {
        val locales = resources.configuration.locales
        if (locales.isEmpty) Locale.US else locales[0]
    }
    val todayLabel = stringResource(R.string.error_logs_today)
    val yesterdayLabel = stringResource(R.string.error_logs_yesterday)
    val zone = remember { ZoneId.systemDefault() }
    val dateTime = Instant.ofEpochMilli(epochMs).atZone(zone)
    val today = Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
    val timeText = DateTimeFormatter.ofPattern("HH:mm", locale).format(dateTime)
    return when (dateTime.toLocalDate()) {
        today -> "$todayLabel, $timeText"
        today.minusDays(1) -> "$yesterdayLabel, $timeText"
        else -> DateTimeFormatter.ofPattern("MMM d, HH:mm", locale).format(dateTime)
    }
}

private fun ErrorLogFilter.labelRes(): Int = when (this) {
    ErrorLogFilter.ALL -> R.string.error_logs_filter_all
    ErrorLogFilter.SYNC -> R.string.error_logs_filter_sync
    ErrorLogFilter.WATCH -> R.string.error_logs_filter_watch
    ErrorLogFilter.QUICK_MASK -> R.string.error_logs_filter_quick_mask
}

private fun LocalErrorSubsystem.labelRes(): Int = when (this) {
    LocalErrorSubsystem.SYNC -> R.string.error_logs_filter_sync
    LocalErrorSubsystem.WATCH -> R.string.error_logs_filter_watch
    LocalErrorSubsystem.QUICK_MASK -> R.string.error_logs_filter_quick_mask
    LocalErrorSubsystem.BACKUP -> R.string.error_logs_subsystem_backup
}
