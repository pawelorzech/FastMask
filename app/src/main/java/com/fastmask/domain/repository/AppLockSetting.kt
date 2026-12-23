package com.fastmask.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * The `app_lock_enabled` preference. On its own it arms the lock: Pro gates only
 * turning it on, so a lapsed purchase never disarms a lock the user chose.
 */
interface AppLockSetting {
    val appLockEnabled: Flow<Boolean>
    suspend fun isAppLockEnabled(): Boolean
    suspend fun setAppLockEnabled(enabled: Boolean)

    /**
     * Startup and gate check: returns `true` (locked) whenever the setting is armed or
     * cannot be read. Implementations must fail closed on any storage error so protected
     * addresses are never exposed.
     */
    suspend fun lockAtLaunch(): Boolean
}
