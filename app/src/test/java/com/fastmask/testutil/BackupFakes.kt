package com.fastmask.testutil

import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.repository.SettingsBackupRepository

class FakeSettingsBackupRepository : SettingsBackupRepository {
    var createResult: Result<ByteArray> = Result.success("FMBK-fake".toByteArray())
    var validHeader: Boolean = true
    var decryptResult: BackupDecryptResult = BackupDecryptResult.InvalidFormat
    var restoreResult: BackupRestoreResult = BackupRestoreResult.Restored

    var lastRestoreMode: RestoreMode? = null
    var lastRestoredBackup: DecryptedBackup? = null
    var createCalls: Int = 0
    var decryptCalls: Int = 0
    var applyCalls: Int = 0

    override suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray> {
        createCalls++
        passphrase.fill('\u0000')
        return createResult
    }

    override fun hasValidEnvelopeHeader(bytes: ByteArray): Boolean = validHeader

    override suspend fun decryptBackup(bytes: ByteArray, passphrase: CharArray): BackupDecryptResult {
        decryptCalls++
        passphrase.fill('\u0000')
        return decryptResult
    }

    override suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult {
        applyCalls++
        lastRestoredBackup = backup
        lastRestoreMode = mode
        return restoreResult
    }
}
