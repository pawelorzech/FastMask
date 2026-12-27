package com.fastmask.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.components.ButtonLoadingLabel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun BackupStatusSummaryCard(
    config: AutoBackupConfig,
    autoBackupInFlight: Boolean,
    onBackUpNow: () -> Unit,
    onChooseFolder: () -> Unit,
    onSetPassphrase: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val failureReason = config.lastFailureReason
    val isFailureState = config.enabled && failureReason != null
    val isActiveState = config.enabled && failureReason == null

    val containerColor = when {
        isFailureState -> MaterialTheme.colorScheme.errorContainer
        isActiveState -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .politeLiveRegion(),
        shape = RoundedCornerShape(24.dp),
        color = containerColor,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when {
                isFailureState -> FailureSummaryBody(
                    reason = failureReason,
                    autoBackupInFlight = autoBackupInFlight,
                    onBackUpNow = onBackUpNow,
                    onChooseFolder = onChooseFolder,
                    onSetPassphrase = onSetPassphrase,
                )
                isActiveState -> ActiveSummaryBody(
                    config = config,
                    autoBackupInFlight = autoBackupInFlight,
                    onBackUpNow = onBackUpNow,
                )
                else -> InactiveSummaryBody()
            }
        }
    }
}

@Composable
private fun ActiveSummaryBody(
    config: AutoBackupConfig,
    autoBackupInFlight: Boolean,
    onBackUpNow: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val lastBackupAt = config.lastBackupEpochMs
    val formattedTime = remember(lastBackupAt, locale) {
        lastBackupAt?.let { formatAutoBackupTimestamp(it, locale) }
    }
    val subtitle = when {
        formattedTime != null &&
            config.lastBackupPinnedCount != null &&
            config.lastBackupWatchedCount != null -> stringResource(
            R.string.backup_restore_last_backup_with_counts,
            formattedTime,
            config.lastBackupPinnedCount,
            config.lastBackupWatchedCount,
        )
        formattedTime != null -> stringResource(
            R.string.backup_restore_last_backup_only,
            formattedTime,
        )
        else -> stringResource(
            R.string.backup_restore_next_scheduled,
            stringResource(config.frequency.labelRes),
        )
    }

    StatusHeaderRow(
        icon = Icons.Outlined.VerifiedUser,
        badgeColor = MaterialTheme.colorScheme.primaryContainer,
        iconTint = MaterialTheme.colorScheme.onPrimaryContainer,
        title = stringResource(R.string.backup_restore_status_active),
        titleColor = MaterialTheme.colorScheme.onSurface,
        subtitle = subtitle,
        subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    SummaryActionButton(
        icon = Icons.Outlined.Backup,
        label = stringResource(
            if (autoBackupInFlight) R.string.backup_restore_backing_up else R.string.backup_restore_back_up_now,
        ),
        loading = autoBackupInFlight,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        onClick = onBackUpNow,
    )
}

@Composable
private fun FailureSummaryBody(
    reason: AutoBackupFailureReason,
    autoBackupInFlight: Boolean,
    onBackUpNow: () -> Unit,
    onChooseFolder: () -> Unit,
    onSetPassphrase: () -> Unit,
) {
    val messageRes = when (reason) {
        AutoBackupFailureReason.FOLDER_PERMISSION_LOST -> R.string.backup_restore_error_folder
        AutoBackupFailureReason.STORAGE_FULL -> R.string.backup_restore_error_storage
        AutoBackupFailureReason.PASSPHRASE_MISSING -> R.string.backup_restore_error_passphrase
        AutoBackupFailureReason.ENCRYPTION_FAILED,
        AutoBackupFailureReason.WRITE_FAILED,
        -> R.string.backup_restore_error_generic
    }

    StatusHeaderRow(
        icon = Icons.Outlined.WarningAmber,
        badgeColor = MaterialTheme.colorScheme.error,
        iconTint = MaterialTheme.colorScheme.onError,
        title = stringResource(R.string.backup_restore_status_failed),
        titleColor = MaterialTheme.colorScheme.onErrorContainer,
        subtitle = stringResource(messageRes),
        subtitleColor = MaterialTheme.colorScheme.onErrorContainer,
    )

    when (reason) {
        AutoBackupFailureReason.FOLDER_PERMISSION_LOST -> SummaryActionButton(
            icon = Icons.Outlined.Folder,
            label = stringResource(R.string.backup_restore_choose_folder),
            loading = false,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            onClick = onChooseFolder,
        )
        AutoBackupFailureReason.PASSPHRASE_MISSING -> SummaryActionButton(
            icon = Icons.Outlined.Key,
            label = stringResource(R.string.backup_restore_set_passphrase),
            loading = false,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            onClick = onSetPassphrase,
        )
        AutoBackupFailureReason.STORAGE_FULL,
        AutoBackupFailureReason.ENCRYPTION_FAILED,
        AutoBackupFailureReason.WRITE_FAILED,
        -> SummaryActionButton(
            icon = Icons.Outlined.Backup,
            label = stringResource(
                if (autoBackupInFlight) R.string.backup_restore_backing_up else R.string.backup_restore_back_up_now,
            ),
            loading = autoBackupInFlight,
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            onClick = onBackUpNow,
        )
    }
}

@Composable
private fun InactiveSummaryBody() {
    StatusHeaderRow(
        icon = Icons.Outlined.CloudOff,
        badgeColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
        title = stringResource(R.string.backup_restore_status_inactive),
        titleColor = MaterialTheme.colorScheme.onSurface,
        subtitle = stringResource(R.string.backup_restore_status_inactive_body),
        subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StatusHeaderRow(
    icon: ImageVector,
    badgeColor: Color,
    iconTint: Color,
    title: String,
    titleColor: Color,
    subtitle: String,
    subtitleColor: Color,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(badgeColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = subtitleColor,
            )
        }
    }
}

@Composable
private fun SummaryActionButton(
    icon: ImageVector,
    label: String,
    loading: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = !loading,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp),
    ) {
        if (loading) {
            ButtonLoadingLabel(
                loading = true,
                loadingDescription = stringResource(R.string.backup_restore_backing_up),
                label = label,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(text = label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@get:StringRes
internal val AutoBackupFrequency.labelRes: Int
    get() = when (this) {
        AutoBackupFrequency.DAILY -> R.string.backup_restore_frequency_daily
        AutoBackupFrequency.EVERY_TWO_DAYS -> R.string.backup_restore_frequency_every_two_days
        AutoBackupFrequency.WEEKLY -> R.string.backup_restore_frequency_weekly
    }

private fun formatAutoBackupTimestamp(epochMs: Long, locale: Locale): String = runCatching {
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(locale)
        .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}.getOrDefault("")
