package com.fastmask.domain.repository

import com.fastmask.domain.model.RowMetadataField
import kotlinx.coroutines.flow.Flow

interface RowMetadataSetting {
    val visibleRowMetadata: Flow<Set<RowMetadataField>>
    suspend fun setVisibleRowMetadata(fields: Set<RowMetadataField>)
}
