package com.fastmask.domain.repository

import com.fastmask.domain.model.AppLockTimeout
import kotlinx.coroutines.flow.Flow

/**
 * The `app_lock_enabled` preference and its auto-lock timeout. On its own it arms the lock:
 * Pro gates only turning it on, so a lapsed purchase never disarms a lock the user chose.
 */
interface AppLockSetting {
    val appLockEnabled: Flow<Boolean>
    val appLockTimeout: Flow<AppLockTimeout>
    suspend fun isAppLockEnabled(): Boolean
    suspend fun setAppLockEnabled(enabled: Boolean)
    suspend fun setAppLockTimeout(timeout: AppLockTimeout)

    /**
     * Startup and gate check: returns `true` (locked) whenever the setting is armed or
     * cannot be read. Implementations must fail closed on any storage error so protected
     * addresses are never exposed.
     */
    suspend fun lockAtLaunch(): Boolean

    /**
     * Startup timeout check: returns [AppLockTimeout.IMMEDIATE] whenever the timeout
     * cannot be read so backgrounded sessions fail closed.
     */
    suspend fun timeoutAtLaunch(): AppLockTimeout = AppLockTimeout.IMMEDIATE
}
