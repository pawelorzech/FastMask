package com.fastmask.backup

import com.fastmask.core.IoDispatcher
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupRunOutcome
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupRunner
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SettingsBackupRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AutoBackupEngine internal constructor(
    private val sessionRepository: SessionRepository,
    private val settingsRepository: AutoBackupSettingsRepository,
    private val passphraseStore: AutoBackupPassphraseStore,
    private val backupRepository: SettingsBackupRepository,
    private val folderClient: BackupFolderClient,
    private val alertNotifier: AutoBackupAlertNotifier,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val nowEpochMs: () -> Long,
    private val zoneId: () -> ZoneId,
) : AutoBackupRunner {

    @Inject
    internal constructor(
        sessionRepository: SessionRepository,
        settingsRepository: AutoBackupSettingsRepository,
        passphraseStore: AutoBackupPassphraseStore,
        backupRepository: SettingsBackupRepository,
        folderClient: SafBackupFolderClient,
        alertNotifier: AutoBackupAlertNotifier,
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(
        sessionRepository = sessionRepository,
        settingsRepository = settingsRepository,
        passphraseStore = passphraseStore,
        backupRepository = backupRepository,
        folderClient = folderClient,
        alertNotifier = alertNotifier,
        ioDispatcher = ioDispatcher,
        nowEpochMs = System::currentTimeMillis,
        zoneId = ZoneId::systemDefault,
    )

    override suspend fun runBackup(requireEnabled: Boolean): AutoBackupRunOutcome {
        val snapshot = sessionRepository.currentSnapshot()
        if (snapshot.session != Session.ACCOUNT) {
            return AutoBackupRunOutcome.SkippedNotSignedIn
        }

        val config = settingsRepository.currentConfig()
        if (requireEnabled && !config.enabled) {
            return AutoBackupRunOutcome.SkippedDisabled
        }

        val folderUri = config.folderUri
        if (folderUri.isNullOrBlank()) {
            return recordFailure(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
        }

        val passphrase = withContext(ioDispatcher) { passphraseStore.readPassphrase() }
            ?: return recordFailure(AutoBackupFailureReason.PASSPHRASE_MISSING, retryable = false)

        val artifactResult = try {
            backupRepository.createEncryptedBackupArtifact(passphrase)
        } finally {
            passphrase.fill('\u0000')
        }

        // Re-check session after encryption so a concurrent sign-out never writes a stale archive.
        val postEncryptSnapshot = sessionRepository.currentSnapshot()
        if (postEncryptSnapshot.session != Session.ACCOUNT ||
            postEncryptSnapshot.accountGeneration != snapshot.accountGeneration
        ) {
            return AutoBackupRunOutcome.SkippedNotSignedIn
        }

        val artifact = artifactResult.getOrElse {
            return recordFailure(AutoBackupFailureReason.ENCRYPTION_FAILED, retryable = true)
        }

        val fileName = AutoBackupFileName.format(artifact.createdAtEpochMs, zoneId())
        val writeResult = withContext(ioDispatcher) {
            folderClient.writeBackup(folderUri, fileName, artifact.bytes)
        }

        return when (writeResult) {
            is FolderWriteResult.Written -> {
                // Best-effort retention pruning: a prune hiccup must not fail an already saved archive.
                withContext(ioDispatcher) {
                    runCatching {
                        val existing = folderClient.listFiles(folderUri)
                        val expired = AutoBackupRetentionPolicy.selectFilesToDelete(
                            entries = existing,
                            retentionDays = config.retention.days,
                            nowEpochMs = nowEpochMs(),
                            newestWrittenName = writeResult.displayName,
                            zoneId = zoneId(),
                        )
                        expired.forEach { entry ->
                            folderClient.deleteFile(folderUri, entry.documentId)
                        }
                    }
                }
                settingsRepository.recordSuccess(
                    epochMs = artifact.createdAtEpochMs,
                    pinnedCount = artifact.pinnedCount,
                    watchedCount = artifact.watchedCount,
                )
                alertNotifier.cancelFailureAlert()
                AutoBackupRunOutcome.Success(
                    createdAtEpochMs = artifact.createdAtEpochMs,
                    pinnedCount = artifact.pinnedCount,
                    watchedCount = artifact.watchedCount,
                )
            }
            is FolderWriteResult.Failed -> recordFailure(writeResult.reason, writeResult.retryable)
        }
    }

    private suspend fun recordFailure(
        reason: AutoBackupFailureReason,
        retryable: Boolean,
    ): AutoBackupRunOutcome.Failure {
        settingsRepository.recordFailure(reason, nowEpochMs())
        return AutoBackupRunOutcome.Failure(reason = reason, retryable = retryable)
    }
}
