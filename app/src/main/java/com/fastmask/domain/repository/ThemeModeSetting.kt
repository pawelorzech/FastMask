package com.fastmask.domain.repository

import com.fastmask.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow

interface ThemeModeSetting {
    val themeMode: Flow<ThemeMode>
    suspend fun setThemeMode(mode: ThemeMode)
}
