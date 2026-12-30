package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

interface DefaultPrefixSetting {
    val defaultPrefix: Flow<String>
    suspend fun currentDefaultPrefix(): String
    suspend fun setDefaultPrefix(prefix: String)
}
