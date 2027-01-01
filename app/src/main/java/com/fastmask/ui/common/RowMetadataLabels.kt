package com.fastmask.ui.common

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.EmailState
import com.fastmask.domain.model.RowMetadataField

@get:StringRes
val RowMetadataField.labelRes: Int
    get() = when (this) {
        RowMetadataField.DOMAIN -> R.string.settings_row_metadata_domain
        RowMetadataField.STATE -> R.string.settings_row_metadata_status
        RowMetadataField.TIME -> R.string.settings_row_metadata_time
        RowMetadataField.NOTE -> R.string.settings_row_metadata_note
    }

internal fun formatRowMetadataSupporting(
    visibleRowMetadata: Set<RowMetadataField>,
    domain: String?,
    state: EmailState,
    stateLabel: String,
    timeText: String?,
    note: String?,
): String = listOfNotNull(
    domain?.takeIf { it.isNotBlank() && RowMetadataField.DOMAIN in visibleRowMetadata },
    stateLabel.takeIf { RowMetadataField.STATE in visibleRowMetadata && state != EmailState.ENABLED },
    timeText?.takeIf { it.isNotBlank() && RowMetadataField.TIME in visibleRowMetadata },
    note?.takeIf { it.isNotBlank() && RowMetadataField.NOTE in visibleRowMetadata },
).joinToString(" · ")
