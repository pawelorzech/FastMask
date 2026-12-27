package com.fastmask.domain.repository

import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.EncryptedBackupArtifact
import com.fastmask.domain.model.RestoreMode

interface SettingsBackupRepository {
    /**
     * Captures portable local preferences, pinned masks, and watched masks and encrypts them
     * with [passphrase]. Implementations must clear [passphrase] after key derivation.
     */
    suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray>

    /**
     * Same as [createEncryptedBackup], also returning archive timestamp and pin/watch counts.
     */
    suspend fun createEncryptedBackupArtifact(passphrase: CharArray): Result<EncryptedBackupArtifact> =
        createEncryptedBackup(passphrase).map { bytes ->
            EncryptedBackupArtifact(
                bytes = bytes,
                createdAtEpochMs = System.currentTimeMillis(),
                pinnedCount = 0,
                watchedCount = 0,
            )
        }

    /** Fast header check before prompting the user for a passphrase. */
    fun hasValidEnvelopeHeader(bytes: ByteArray): Boolean

    /**
     * Decrypts and validates [bytes] with [passphrase]. Implementations must clear [passphrase]
     * after key derivation and never modify local DataStore state on failure.
     */
    suspend fun decryptBackup(bytes: ByteArray, passphrase: CharArray): BackupDecryptResult

    /** Applies a previously decrypted backup to local stores using [mode]. */
    suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult
}
