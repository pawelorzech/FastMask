package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.hygiene.MaskHygieneBucket
import com.fastmask.domain.hygiene.MaskHygieneReport
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.MaskedEmail
import com.fastmask.ui.accessibility.politeBusyIndicator
import com.fastmask.ui.accessibility.politeLiveRegion
import com.fastmask.ui.adaptive.ActionTooltip
import com.fastmask.ui.components.ConfirmDialog
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.components.expressive.labelRes

@get:StringRes
internal val MaskHygieneBucket.labelRes: Int
    get() = when (this) {
        MaskHygieneBucket.PENDING -> R.string.list_hygiene_bucket_pending
        MaskHygieneBucket.UNLABELED -> R.string.list_hygiene_bucket_unlabeled
        MaskHygieneBucket.DUPLICATE_DOMAINS -> R.string.list_hygiene_bucket_duplicates
        MaskHygieneBucket.DORMANT -> R.string.list_hygiene_bucket_dormant
    }

@get:StringRes
internal val MaskHygieneBucket.descriptionRes: Int
    get() = when (this) {
        MaskHygieneBucket.PENDING -> R.string.list_hygiene_bucket_pending_desc
        MaskHygieneBucket.UNLABELED -> R.string.list_hygiene_bucket_unlabeled_desc
        MaskHygieneBucket.DUPLICATE_DOMAINS -> R.string.list_hygiene_bucket_duplicates_desc
        MaskHygieneBucket.DORMANT -> R.string.list_hygiene_bucket_dormant_desc
    }

@Composable
internal fun MaskHygieneBottomSheet(
    visible: Boolean,
    report: MaskHygieneReport,
    isBulkUpdating: Boolean,
    isOffline: Boolean,
    selectedBucket: MaskHygieneBucket? = null,
    onSelectBucket: ((MaskHygieneBucket) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    pendingMutationIds: Set<String> = emptySet(),
    onOpenMask: (MaskedEmail) -> Unit,
    onBulkDisable: (Set<String>) -> Unit,
    onBulkArchive: (Set<String>) -> Unit,
    onBulkDelete: (Set<String>) -> Unit = {},
    onDismiss: () -> Unit,
) {
    ExpressiveModalBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        MaskHygieneSheetContent(
            report = report,
            isBulkUpdating = isBulkUpdating,
            isOffline = isOffline,
            selectedBucket = selectedBucket,
            onSelectBucket = onSelectBucket?.let { callback -> { bucket -> if (isActive) callback(bucket) } },
            snackbarHostState = snackbarHostState,
            pendingMutationIds = pendingMutationIds,
            onOpenMask = { mask -> if (isActive) onOpenMask(mask) },
            onBulkDisable = { ids -> if (isActive) onBulkDisable(ids) },
            onBulkArchive = { ids -> if (isActive) onBulkArchive(ids) },
            onBulkDelete = { ids -> if (isActive) onBulkDelete(ids) },
            onClose = requestDismiss,
            interactive = isActive,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MaskHygieneSheetContent(
    report: MaskHygieneReport,
    isBulkUpdating: Boolean,
    isOffline: Boolean,
    onOpenMask: (MaskedEmail) -> Unit,
    onBulkDisable: (Set<String>) -> Unit,
    onBulkArchive: (Set<String>) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onBulkDelete: (Set<String>) -> Unit = {},
    selectedBucket: MaskHygieneBucket? = null,
    onSelectBucket: ((MaskHygieneBucket) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    pendingMutationIds: Set<String> = emptySet(),
    interactive: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    var localSelectedBucketName by rememberSaveable {
        mutableStateOf((selectedBucket ?: report.firstNonEmptyBucket() ?: MaskHygieneBucket.PENDING).name)
    }
    val activeBucket = remember(selectedBucket, onSelectBucket, localSelectedBucketName, report) {
        if (onSelectBucket != null) {
            selectedBucket ?: report.firstNonEmptyBucket() ?: MaskHygieneBucket.PENDING
        } else {
            runCatching { MaskHygieneBucket.valueOf(localSelectedBucketName) }
                .getOrDefault(MaskHygieneBucket.PENDING)
        }
    }
    val activeBucketMasks = remember(report, activeBucket) {
        report.masksIn(activeBucket)
    }
    val activeBucketIds = remember(activeBucketMasks) {
        activeBucketMasks.mapTo(LinkedHashSet(activeBucketMasks.size)) { it.id }
    }

    var selectedIds by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var showArchiveConfirm by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var lastActiveBucketName by rememberSaveable { mutableStateOf(activeBucket.name) }

    LaunchedEffect(activeBucket) {
        if (lastActiveBucketName != activeBucket.name) {
            lastActiveBucketName = activeBucket.name
            selectedIds = emptySet()
            showArchiveConfirm = false
            showDeleteConfirm = false
        }
    }

    LaunchedEffect(activeBucketIds) {
        if (selectedIds.isNotEmpty()) {
            val pruned = selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
            if (pruned != selectedIds) {
                selectedIds = pruned
            }
        }
    }

    val activeSelectedIds = remember(selectedIds, activeBucketIds) {
        if (selectedIds.isEmpty()) emptySet() else selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
    }
    val selectedMasks = remember(activeBucketMasks, activeSelectedIds) {
        if (activeSelectedIds.isEmpty()) emptyList() else activeBucketMasks.filter { it.id in activeSelectedIds }
    }
    val canDisable = remember(selectedMasks, pendingMutationIds) {
        selectedMasks.any { it.state.isActive } &&
            selectedMasks.none { it.state.isActive && it.id in pendingMutationIds }
    }
    val canArchive = remember(selectedMasks, pendingMutationIds) {
        selectedMasks.any { it.state != EmailState.DELETED } &&
            selectedMasks.none { it.state != EmailState.DELETED && it.id in pendingMutationIds }
    }
    val hasActiveArchivable = remember(selectedMasks) {
        selectedMasks.any { it.state.isActive }
    }
    val allSelectedDeletable = remember(selectedMasks) {
        selectedMasks.isNotEmpty() && selectedMasks.all { it.lastMessageAt == null }
    }
    val canDeletePermanently = remember(selectedMasks, allSelectedDeletable, pendingMutationIds) {
        allSelectedDeletable && selectedMasks.none { it.id in pendingMutationIds }
    }
    LaunchedEffect(interactive, canArchive, hasActiveArchivable, isOffline) {
        if (!interactive || !canArchive || !hasActiveArchivable || isOffline) showArchiveConfirm = false
    }
    LaunchedEffect(interactive, canDeletePermanently, isOffline) {
        if (!interactive || !canDeletePermanently || isOffline) showDeleteConfirm = false
    }

    val closeLabel = stringResource(R.string.action_close)
    val selectedStateLabel = stringResource(R.string.list_hygiene_selected_state)
    val notSelectedStateLabel = stringResource(R.string.list_hygiene_not_selected_state)
    val motion = MaterialTheme.motionScheme
    val bucketEnterEffects = motion.defaultEffectsSpec<Float>()
    val bucketExitEffects = motion.fastEffectsSpec<Float>()
    val bucketEnterSpatial = motion.defaultSpatialSpec<IntOffset>()
    val bucketExitSpatial = motion.fastSpatialSpec<IntOffset>()
    val bucketSizeSpec = motion.defaultSpatialSpec<IntSize>()
    val footerExpandSpatial = motion.defaultSpatialSpec<IntSize>()
    val footerShrinkSpatial = motion.fastSpatialSpec<IntSize>()
    val footerEnterEffects = motion.defaultEffectsSpec<Float>()
    val footerExitEffects = motion.fastEffectsSpec<Float>()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("hygiene_audit_sheet"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = ListGutter, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.list_hygiene_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            ActionTooltip(label = closeLabel) {
                IconButton(
                    onClick = onClose,
                    enabled = interactive,
                    modifier = Modifier.testTag("hygiene_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = closeLabel,
                    )
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .selectableGroup()
                .padding(horizontal = ListGutter),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MaskHygieneBucket.entries.forEach { bucket ->
                val count = report.countOf(bucket)
                val label = stringResource(bucket.labelRes)
                val chipLabel = stringResource(R.string.list_hygiene_bucket_chip_label, label, count)
                val isSelected = bucket == activeBucket
                FilterChip(
                    selected = isSelected,
                    enabled = interactive,
                    onClick = {
                        if (activeBucket != bucket) {
                            haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                            if (onSelectBucket != null) {
                                onSelectBucket(bucket)
                            } else {
                                localSelectedBucketName = bucket.name
                            }
                            selectedIds = emptySet()
                            showArchiveConfirm = false
                            showDeleteConfirm = false
                        }
                    },
                    label = { Text(chipLabel, maxLines = 1, softWrap = false) },
                    modifier = Modifier
                        .testTag("hygiene_bucket_${bucket.name.lowercase()}")
                        .semantics {
                            contentDescription = chipLabel
                            stateDescription = if (isSelected) selectedStateLabel else notSelectedStateLabel
                        },
                )
            }
        }

        AnimatedContent(
            targetState = activeBucket,
            transitionSpec = {
                val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                val enter = fadeIn(bucketEnterEffects) + slideInHorizontally(bucketEnterSpatial) { width ->
                    direction * (width / 10)
                }
                val exit = fadeOut(bucketExitEffects) + slideOutHorizontally(bucketExitSpatial) { width ->
                    -direction * (width / 10)
                }
                (enter togetherWith exit).using(
                    SizeTransform(clip = false) { _, _ -> bucketSizeSpec },
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            label = "hygieneBucketContent",
        ) { bucket ->
            val isCurrentBucket = bucket == activeBucket
            val bucketMasks = remember(report, bucket) { report.masksIn(bucket) }
            val bucketIds = remember(bucketMasks) {
                bucketMasks.mapTo(LinkedHashSet(bucketMasks.size)) { it.id }
            }
            val bucketSelectedIds = if (isCurrentBucket) activeSelectedIds else emptySet()
            val bucketAllSelected = isCurrentBucket && bucketIds.isNotEmpty() && bucketIds.all { it in activeSelectedIds }

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(bucket.descriptionRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = ListGutter, vertical = 8.dp),
                )

                if (bucketMasks.isNotEmpty()) {
                    val selectAllLabel = stringResource(
                        if (bucketAllSelected) R.string.list_selection_deselect_all else R.string.list_selection_select_all,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ListGutter),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = if (bucketSelectedIds.isNotEmpty()) {
                                pluralStringResource(
                                    R.plurals.list_selection_count,
                                    bucketSelectedIds.size,
                                    bucketSelectedIds.size,
                                )
                            } else {
                                ""
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.politeLiveRegion(),
                        )
                        TextButton(
                            onClick = {
                                if (bucket == activeBucket) {
                                    haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                                    selectedIds = if (bucketAllSelected) emptySet() else bucketIds
                                }
                            },
                            enabled = interactive && !isBulkUpdating && isCurrentBucket,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("hygiene_select_all")
                                .semantics { contentDescription = selectAllLabel },
                        ) {
                            Text(selectAllLabel)
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (bucketMasks.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = ListGutter, vertical = 32.dp)
                            .testTag("hygiene_empty_bucket"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = stringResource(R.string.list_hygiene_empty_bucket),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 400.dp)
                            .testTag("hygiene_mask_list"),
                    ) {
                        if (bucket == MaskHygieneBucket.DUPLICATE_DOMAINS) {
                            report.duplicateDomains.forEach { group ->
                                item(key = "host_${group.host}") {
                                    val headerLabel = stringResource(
                                        R.string.list_hygiene_bucket_chip_label,
                                        group.host,
                                        group.masks.size,
                                    )
                                    Text(
                                        text = headerLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = ListGutter, end = ListGutter, top = 12.dp, bottom = 4.dp)
                                            .testTag("hygiene_duplicate_host_${group.host}")
                                            .semantics { heading() },
                                    )
                                }
                                items(
                                    items = group.masks,
                                    key = { mask -> "dup_${group.host}_${mask.id}" },
                                ) { mask ->
                                    HygieneMaskRow(
                                        email = mask,
                                        isChecked = mask.id in bucketSelectedIds,
                                        enabled = interactive && isCurrentBucket,
                                        onToggleChecked = {
                                            if (interactive && bucket == activeBucket) {
                                                selectedIds = if (mask.id in activeSelectedIds) {
                                                    activeSelectedIds - mask.id
                                                } else {
                                                    (activeSelectedIds + mask.id)
                                                        .filterTo(LinkedHashSet()) { it in activeBucketIds }
                                                }
                                            }
                                        },
                                        onOpen = {
                                            if (interactive && bucket == activeBucket) {
                                                onOpenMask(mask)
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                            items(
                                items = bucketMasks,
                                key = { mask -> "${bucket.name}_${mask.id}" },
                            ) { mask ->
                                HygieneMaskRow(
                                    email = mask,
                                    isChecked = mask.id in bucketSelectedIds,
                                    enabled = interactive && isCurrentBucket,
                                    onToggleChecked = {
                                        if (interactive && bucket == activeBucket) {
                                            selectedIds = if (mask.id in activeSelectedIds) {
                                                activeSelectedIds - mask.id
                                            } else {
                                                (activeSelectedIds + mask.id)
                                                    .filterTo(LinkedHashSet()) { it in activeBucketIds }
                                            }
                                        }
                                    },
                                    onOpen = {
                                        if (interactive && bucket == activeBucket) {
                                            onOpenMask(mask)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        if (snackbarHostState != null) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hygiene_snackbar_host"),
            )
        }

        AnimatedVisibility(
            visible = activeSelectedIds.isNotEmpty(),
            enter = expandVertically(footerExpandSpatial) + fadeIn(footerEnterEffects),
            exit = shrinkVertically(footerShrinkSpatial) + fadeOut(footerExitEffects),
            label = "hygieneBulkFooter",
        ) {
            HygieneBulkFooter(
                canDisable = interactive && canDisable,
                canArchive = interactive && canArchive,
                showDelete = allSelectedDeletable,
                canDelete = interactive && canDeletePermanently,
                isUpdating = isBulkUpdating,
                isOffline = isOffline,
                onDisable = {
                    val targetIds = selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
                    if (targetIds.isNotEmpty()) {
                        onBulkDisable(targetIds)
                    }
                },
                onRequestArchive = {
                    val targetIds = selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
                    if (targetIds.isNotEmpty()) {
                        if (hasActiveArchivable) {
                            showArchiveConfirm = true
                        } else {
                            onBulkArchive(targetIds)
                        }
                    }
                },
                onRequestDelete = {
                    if (interactive && canDeletePermanently && !isOffline) {
                        showDeleteConfirm = true
                    }
                },
            )
        }
    }

    if (interactive && showArchiveConfirm && activeSelectedIds.isNotEmpty() && hasActiveArchivable) {
        val archiveCount = selectedMasks.count { it.state != EmailState.DELETED }
        if (archiveCount > 0) {
            ConfirmDialog(
                icon = Icons.Filled.Archive,
                title = pluralStringResource(R.plurals.list_bulk_archive_dialog_title, archiveCount, archiveCount),
                message = stringResource(R.string.list_bulk_archive_dialog_message),
                confirmText = stringResource(R.string.email_detail_delete_confirm),
                dismissText = stringResource(R.string.action_cancel),
                onConfirm = {
                    showArchiveConfirm = false
                    val targetIds = selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
                    if (targetIds.isNotEmpty()) {
                        onBulkArchive(targetIds)
                    }
                },
                onDismiss = { showArchiveConfirm = false },
            )
        }
    }

    if (interactive && showDeleteConfirm && activeSelectedIds.isNotEmpty() && canDeletePermanently && !isOffline) {
        val deleteCount = selectedMasks.size
        if (deleteCount > 0) {
            ConfirmDialog(
                icon = Icons.Filled.Delete,
                title = pluralStringResource(R.plurals.list_bulk_destroy_dialog_title, deleteCount, deleteCount),
                message = stringResource(R.string.list_bulk_destroy_dialog_message),
                confirmText = stringResource(R.string.email_detail_destroy_confirm),
                dismissText = stringResource(R.string.action_cancel),
                destructive = true,
                onConfirm = {
                    showDeleteConfirm = false
                    val targetIds = selectedIds.filterTo(LinkedHashSet()) { it in activeBucketIds }
                    if (targetIds.isNotEmpty()) {
                        onBulkDelete(targetIds)
                    }
                },
                onDismiss = { showDeleteConfirm = false },
            )
        }
    }
}

@Composable
private fun HygieneMaskRow(
    email: MaskedEmail,
    isChecked: Boolean,
    enabled: Boolean,
    onToggleChecked: () -> Unit,
    onOpen: () -> Unit,
) {
    val primaryLabel = email.siteHost
        ?: email.description?.takeIf { it.isNotBlank() }
        ?: email.email
    val showSecondaryAddress = primaryLabel != email.email
    val stateLabel = stringResource(email.state.labelRes)
    val selectDescription = stringResource(R.string.list_hygiene_select_mask_cd, email.email)
    val openTargetLabel = if (showSecondaryAddress) "$primaryLabel, ${email.email}" else primaryLabel
    val openDescription = stringResource(R.string.list_hygiene_open_mask_cd, openTargetLabel)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .toggleable(
                    value = isChecked,
                    enabled = enabled,
                    role = Role.Checkbox,
                    onValueChange = { onToggleChecked() },
                )
                .testTag("hygiene_checkbox_${email.id}")
                .semantics {
                    contentDescription = selectDescription
                },
            contentAlignment = Alignment.Center,
        ) {
            Checkbox(
                checked = isChecked,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
                .padding(vertical = 8.dp, horizontal = 8.dp)
                .testTag("hygiene_row_${email.id}")
                .semantics(mergeDescendants = true) {
                    contentDescription = openDescription
                    stateDescription = stateLabel
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = primaryLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val secondaryText = buildString {
                if (showSecondaryAddress) {
                    append(email.email)
                    append(" · ")
                }
                append(stateLabel)
            }
            Text(
                text = secondaryText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HygieneBulkFooter(
    canDisable: Boolean,
    canArchive: Boolean,
    showDelete: Boolean,
    canDelete: Boolean,
    isUpdating: Boolean,
    isOffline: Boolean,
    onDisable: () -> Unit,
    onRequestArchive: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val disableText = stringResource(R.string.list_bulk_disable)
    val archiveText = stringResource(R.string.email_detail_delete_confirm)
    val deleteText = stringResource(R.string.list_bulk_delete)
    val workingDescription = stringResource(R.string.state_working)
    val disableEnabled = canDisable && !isUpdating && !isOffline
    val archiveEnabled = canArchive && !isUpdating && !isOffline
    val deleteEnabled = canDelete && !isUpdating && !isOffline

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hygiene_bulk_bar"),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (isUpdating) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hygiene_bulk_progress")
                        .politeBusyIndicator(workingDescription),
                )
            }
            if (isOffline) {
                Text(
                    text = stringResource(R.string.list_bulk_offline_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                        .testTag("hygiene_offline_hint")
                        .politeLiveRegion(),
                )
            }
            val useStackedLayout = LocalDensity.current.fontScale >= LargeFooterFontScale
            val archiveContentColor = if (showDelete) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.error
            }
            val deleteContainerColor = if (deleteEnabled) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            }
            if (useStackedLayout) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HygieneFooterAction(
                            icon = Icons.Filled.Block,
                            label = disableText,
                            enabled = disableEnabled,
                            isUpdating = isUpdating,
                            workingDescription = workingDescription,
                            containerColor = Color.Transparent,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = onDisable,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("hygiene_bulk_disable"),
                        )
                        HygieneFooterAction(
                            icon = Icons.Filled.Archive,
                            label = archiveText,
                            enabled = archiveEnabled,
                            isUpdating = isUpdating,
                            workingDescription = workingDescription,
                            containerColor = Color.Transparent,
                            contentColor = archiveContentColor,
                            onClick = onRequestArchive,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("hygiene_bulk_archive"),
                        )
                    }
                    if (showDelete) {
                        HygieneFooterAction(
                            icon = Icons.Filled.Delete,
                            label = deleteText,
                            enabled = deleteEnabled,
                            isUpdating = isUpdating,
                            workingDescription = workingDescription,
                            containerColor = deleteContainerColor,
                            contentColor = MaterialTheme.colorScheme.error,
                            onClick = onRequestDelete,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("hygiene_bulk_delete"),
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HygieneFooterAction(
                        icon = Icons.Filled.Block,
                        label = disableText,
                        enabled = disableEnabled,
                        isUpdating = isUpdating,
                        workingDescription = workingDescription,
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        onClick = onDisable,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("hygiene_bulk_disable"),
                    )

                    HygieneFooterAction(
                        icon = Icons.Filled.Archive,
                        label = archiveText,
                        enabled = archiveEnabled,
                        isUpdating = isUpdating,
                        workingDescription = workingDescription,
                        containerColor = Color.Transparent,
                        contentColor = archiveContentColor,
                        onClick = onRequestArchive,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("hygiene_bulk_archive"),
                    )

                    if (showDelete) {
                        HygieneFooterAction(
                            icon = Icons.Filled.Delete,
                            label = deleteText,
                            enabled = deleteEnabled,
                            isUpdating = isUpdating,
                            workingDescription = workingDescription,
                            containerColor = deleteContainerColor,
                            contentColor = MaterialTheme.colorScheme.error,
                            onClick = onRequestDelete,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("hygiene_bulk_delete"),
                        )
                    }
                }
            }
        }
    }
}

private const val LargeFooterFontScale = 1.3f

@Composable
private fun HygieneFooterAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    isUpdating: Boolean,
    workingDescription: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val effectiveContentColor = if (enabled) {
        contentColor
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = effectiveContentColor,
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                if (isUpdating) stateDescription = workingDescription
            },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
