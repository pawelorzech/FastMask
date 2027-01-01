package com.fastmask.ui.common

import androidx.annotation.StringRes
import com.fastmask.R
import com.fastmask.domain.model.RowMetadataField

@get:StringRes
val RowMetadataField.labelRes: Int
    get() = when (this) {
        RowMetadataField.DOMAIN -> R.string.settings_row_metadata_domain
        RowMetadataField.STATE -> R.string.settings_row_metadata_status
        RowMetadataField.TIME -> R.string.settings_row_metadata_time
        RowMetadataField.NOTE -> R.string.settings_row_metadata_note
    }
