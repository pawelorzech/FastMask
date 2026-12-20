package com.fastmask.domain.repository

import com.fastmask.domain.model.MaskSort
import kotlinx.coroutines.flow.Flow

interface MaskSortSetting {
    val sort: Flow<MaskSort>
    suspend fun setSort(sort: MaskSort)
}
