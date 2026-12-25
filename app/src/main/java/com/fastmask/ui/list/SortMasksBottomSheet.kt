package com.fastmask.ui.list

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fastmask.R
import com.fastmask.domain.model.MaskSort
import com.fastmask.domain.model.MaskSortDirectionGroup
import com.fastmask.domain.model.MaskSortField
import com.fastmask.domain.model.SortDirection
import com.fastmask.ui.accessibility.screenHeading
import com.fastmask.ui.components.expressive.AdaptiveToggleGroup
import com.fastmask.ui.components.expressive.ExpressiveModalBottomSheet
import com.fastmask.ui.components.expressive.SegmentedGroup
import com.fastmask.ui.components.expressive.SegmentedRow
import com.fastmask.ui.components.expressive.connectedToggleShapes

@get:StringRes
internal val MaskSortField.labelRes: Int
    get() = when (this) {
        MaskSortField.LAST_ACTIVITY -> R.string.list_sort_last_activity
        MaskSortField.LAST_MESSAGE -> R.string.list_sort_last_message
        MaskSortField.CREATED_AT -> R.string.list_sort_created_date
        MaskSortField.SITE_DOMAIN -> R.string.list_sort_site_domain
        MaskSortField.EMAIL_ADDRESS -> R.string.list_sort_email_address
        MaskSortField.STATUS -> R.string.list_sort_status
    }

@StringRes
internal fun MaskSort.directionLabelRes(direction: SortDirection = this.direction): Int =
    when (field.directionGroup) {
        MaskSortDirectionGroup.DATE -> when (direction) {
            SortDirection.DESCENDING -> R.string.list_sort_direction_newest
            SortDirection.ASCENDING -> R.string.list_sort_direction_oldest
        }
        MaskSortDirectionGroup.TEXT -> when (direction) {
            SortDirection.ASCENDING -> R.string.list_sort_direction_a_to_z
            SortDirection.DESCENDING -> R.string.list_sort_direction_z_to_a
        }
        MaskSortDirectionGroup.STATUS -> when (direction) {
            SortDirection.ASCENDING -> R.string.list_sort_direction_active_first
            SortDirection.DESCENDING -> R.string.list_sort_direction_archived_first
        }
    }

internal fun MaskSortField.directionOptions(): Pair<SortDirection, SortDirection> =
    when (directionGroup) {
        MaskSortDirectionGroup.DATE -> SortDirection.DESCENDING to SortDirection.ASCENDING
        MaskSortDirectionGroup.TEXT,
        MaskSortDirectionGroup.STATUS -> SortDirection.ASCENDING to SortDirection.DESCENDING
    }

@Composable
internal fun SortMasksBottomSheet(
    visible: Boolean,
    sort: MaskSort,
    onSelectField: (MaskSortField) -> Unit,
    onSelectDirection: (SortDirection) -> Unit,
    onDismiss: () -> Unit,
) {
    ExpressiveModalBottomSheet(
        visible = visible,
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        SortMasksSheetContent(
            sort = sort,
            onSelectField = { field -> if (isActive) onSelectField(field) },
            onSelectDirection = { direction -> if (isActive) onSelectDirection(direction) },
            interactive = isActive,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SortMasksSheetContent(
    sort: MaskSort,
    onSelectField: (MaskSortField) -> Unit,
    onSelectDirection: (SortDirection) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val (firstDirection, secondDirection) = sort.field.directionOptions()
    val fields = MaskSortField.entries

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ListGutter)
            .padding(bottom = 24.dp)
            .navigationBarsPadding(),
    ) {
        Text(
            text = stringResource(R.string.list_sort_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .screenHeading(),
        )

        Spacer(Modifier.height(16.dp))

        AdaptiveToggleGroup(
            modifier = Modifier.selectableGroup(),
            first = { itemModifier, stacked ->
                DirectionToggleSegment(
                    label = stringResource(sort.directionLabelRes(firstDirection)),
                    selected = sort.direction == firstDirection,
                    index = 0,
                    stacked = stacked,
                    enabled = interactive,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onSelectDirection(firstDirection)
                    },
                    modifier = itemModifier,
                )
            },
            second = { itemModifier, stacked ->
                DirectionToggleSegment(
                    label = stringResource(sort.directionLabelRes(secondDirection)),
                    selected = sort.direction == secondDirection,
                    index = 1,
                    stacked = stacked,
                    enabled = interactive,
                    onSelect = {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onSelectDirection(secondDirection)
                    },
                    modifier = itemModifier,
                )
            },
        )

        Spacer(Modifier.height(16.dp))

        SegmentedGroup(
            count = fields.size,
            modifier = Modifier.selectableGroup(),
        ) { index ->
            val field = fields[index]
            val selected = sort.field == field
            SegmentedRow(
                index = index,
                count = fields.size,
                selected = selected,
                onClick = if (interactive) {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.ToggleOn)
                        onSelectField(field)
                    }
                } else {
                    null
                },
                containerColor = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
                trailing = {
                    RadioButton(
                        selected = selected,
                        onClick = null,
                        enabled = interactive,
                    )
                },
            ) {
                Text(
                    text = stringResource(field.labelRes),
                    fontWeight = if (selected) FontWeight.Medium else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DirectionToggleSegment(
    label: String,
    selected: Boolean,
    index: Int,
    stacked: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ToggleButton(
        checked = selected,
        onCheckedChange = { checked -> if (checked) onSelect() },
        enabled = enabled,
        shapes = connectedToggleShapes(index = index, count = 2, vertical = stacked),
        colors = ToggleButtonDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { role = Role.RadioButton },
    ) {
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
