package com.fastmask.domain.repository

import com.fastmask.domain.model.Language
import kotlinx.coroutines.flow.Flow

interface LanguageSetting {
    val language: Flow<Language?>

    suspend fun set(language: Language?)
}
