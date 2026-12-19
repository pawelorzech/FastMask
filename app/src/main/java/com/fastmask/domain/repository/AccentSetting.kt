package com.fastmask.domain.repository

import com.fastmask.domain.model.Accent
import kotlinx.coroutines.flow.Flow

interface AccentSetting {
    val accent: Flow<Accent>

    suspend fun setAccent(accent: Accent)
}
