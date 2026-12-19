package com.fastmask.domain.crash

import kotlinx.coroutines.flow.Flow

/**
 * User opt-out preference for crash reporting.
 */
interface CrashReportingSetting {
    val enabled: Flow<Boolean>

    suspend fun setEnabled(enabled: Boolean)
}
