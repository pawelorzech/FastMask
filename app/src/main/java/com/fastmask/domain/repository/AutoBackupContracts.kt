package com.fastmask.domain.repository

import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.domain.model.AutoBackupRunOutcome
import kotlinx.coroutines.flow.Flow

interface AutoBackupSettingsRepository {
    val config: Flow<AutoBackupConfig>

    suspend fun currentConfig(): AutoBackupConfig

    suspend fun setEnabled(enabled: Boolean)

    suspend fun setFolder(uri: String, displayName: String)

    suspend fun clearFolder()

    suspend fun setFrequency(frequency: AutoBackupFrequency)

    suspend fun setRetention(retention: AutoBackupRetention)

    suspend fun recordSuccess(
        epochMs: Long,
        pinnedCount: Int,
        watchedCount: Int,
    )

    suspend fun recordFailure(
        reason: AutoBackupFailureReason,
        epochMs: Long,
    )

    suspend fun clearFailure()

    /** Resets all automatic backup settings and metadata (used on sign-out / account switch). */
    suspend fun clearAll()
}

/**
 * Keystore-backed encrypted local store for the automatic backup passphrase.
 *
 * Callers must zero the returned [CharArray] after use. Implementations must also
 * zero caller-provided [CharArray] arguments after encrypting them.
 */
interface AutoBackupPassphraseStore {
    val hasPassphraseFlow: Flow<Boolean>

    fun savePassphrase(passphrase: CharArray): Boolean

    fun readPassphrase(): CharArray?

    fun hasPassphrase(): Boolean

    fun clearPassphrase()
}

interface AutoBackupScheduler {
    fun schedule(frequency: AutoBackupFrequency)

    fun cancel()
}

interface AutoBackupAlertNotifier {
    fun showBackupFailed(reason: AutoBackupFailureReason): Boolean

    fun cancelFailureAlert()
}

interface AutoBackupRunner {
    suspend fun runBackup(requireEnabled: Boolean = false): AutoBackupRunOutcome
}
