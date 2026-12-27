package com.fastmask.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.fastmask.data.backup.SettingsBackupCrypto
import com.fastmask.domain.model.AutoBackupConfig
import com.fastmask.domain.model.AutoBackupFailureReason
import com.fastmask.domain.model.AutoBackupFrequency
import com.fastmask.domain.model.AutoBackupRetention
import com.fastmask.domain.model.AutoBackupRunOutcome
import com.fastmask.domain.model.BackupDecryptResult
import com.fastmask.domain.model.BackupRestoreResult
import com.fastmask.domain.model.DecryptedBackup
import com.fastmask.domain.model.EncryptedBackupArtifact
import com.fastmask.domain.model.RestoreMode
import com.fastmask.domain.model.Session
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupPassphraseStore
import com.fastmask.domain.repository.AutoBackupRunner
import com.fastmask.domain.repository.AutoBackupSettingsRepository
import com.fastmask.domain.repository.SessionRepository
import com.fastmask.domain.repository.SessionSnapshot
import com.fastmask.domain.repository.SettingsBackupRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class AutoBackupEngineAndWorkerTest {

    private val utc = ZoneOffset.UTC
    private val fixedNow = ZonedDateTime.of(2026, 7, 30, 14, 15, 0, 0, utc).toInstant().toEpochMilli()
    private val crypto = SettingsBackupCrypto(defaultIterations = SettingsBackupCrypto.MIN_KDF_ITERATIONS)

    @Test
    fun engineWritesDecryptableArchiveRecordsSuccessCancelsAlertAndPrunesExpiredFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionRepo = FakeSessionRepository(Session.ACCOUNT)
        val settingsRepo = FakeAutoBackupSettingsRepository(
            AutoBackupConfig(
                enabled = true,
                folderUri = "content://tree/backups",
                folderDisplayName = "FastMask Backups",
                retention = AutoBackupRetention.THIRTY_DAYS,
                hasPassphrase = true,
            ),
        )
        val passphraseStore = FakePassphraseStore("strong-auto-passphrase")
        val backupRepo = FakeSettingsBackupRepository(crypto, fixedNow, pinnedCount = 12, watchedCount = 4)
        val dayMs = TimeUnit.DAYS.toMillis(1)
        val folderClient = FakeBackupFolderClient(
            initialEntries = mutableListOf(
                BackupFolderEntry("manual-old", "fastmask-2025-01-01.fastmask-backup", fixedNow - 400 * dayMs),
                BackupFolderEntry(
                    "auto-expired",
                    AutoBackupFileName.format(fixedNow - 45 * dayMs, utc),
                    fixedNow - 45 * dayMs,
                ),
            ),
        )
        val notifier = RecordingAlertNotifier()

        val engine = AutoBackupEngine(
            sessionRepository = sessionRepo,
            settingsRepository = settingsRepo,
            passphraseStore = passphraseStore,
            backupRepository = backupRepo,
            folderClient = folderClient,
            alertNotifier = notifier,
            ioDispatcher = dispatcher,
            nowEpochMs = { fixedNow },
            zoneId = { utc },
        )

        val outcome = engine.runBackup(requireEnabled = true)
        assertEquals(
            AutoBackupRunOutcome.Success(
                createdAtEpochMs = fixedNow,
                pinnedCount = 12,
                watchedCount = 4,
            ),
            outcome,
        )

        // Archive written with expected name and decryptable via manual restore crypto.
        val written = folderClient.writtenFiles.single()
        assertEquals("fastmask-auto-2026-07-30-1415.fastmask-backup", written.first)
        val decrypted = crypto.decrypt(written.second, "strong-auto-passphrase".toCharArray())
        assertTrue(String(decrypted, Charsets.UTF_8).contains("payload"))

        // Metadata updated & alert cleared & only expired auto-backup pruned.
        val updated = settingsRepo.currentConfig()
        assertEquals(fixedNow, updated.lastBackupEpochMs)
        assertEquals(12, updated.lastBackupPinnedCount)
        assertEquals(4, updated.lastBackupWatchedCount)
        assertEquals(null, updated.lastFailureReason)
        assertEquals(1, notifier.cancelCount)
        assertEquals(listOf("auto-expired"), folderClient.deletedIds)
    }

    @Test
    fun engineSkipsCleanlyWhenDemoOrSignedOut() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val folderClient = FakeBackupFolderClient()
        val engine = AutoBackupEngine(
            sessionRepository = FakeSessionRepository(Session.DEMO),
            settingsRepository = FakeAutoBackupSettingsRepository(AutoBackupConfig(enabled = true)),
            passphraseStore = FakePassphraseStore("strong-auto-passphrase"),
            backupRepository = FakeSettingsBackupRepository(crypto, fixedNow),
            folderClient = folderClient,
            alertNotifier = RecordingAlertNotifier(),
            ioDispatcher = dispatcher,
            nowEpochMs = { fixedNow },
            zoneId = { utc },
        )

        assertEquals(AutoBackupRunOutcome.SkippedNotSignedIn, engine.runBackup(requireEnabled = true))
        assertTrue(folderClient.writtenFiles.isEmpty())
    }

    @Test
    fun engineRecordsPermissionLostWhenFolderRevoked() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val settingsRepo = FakeAutoBackupSettingsRepository(
            AutoBackupConfig(
                enabled = true,
                folderUri = "content://tree/revoked",
                hasPassphrase = true,
            ),
        )
        val folderClient = FakeBackupFolderClient(
            writeFailure = FolderWriteResult.Failed(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false),
        )
        val engine = AutoBackupEngine(
            sessionRepository = FakeSessionRepository(Session.ACCOUNT),
            settingsRepository = settingsRepo,
            passphraseStore = FakePassphraseStore("strong-auto-passphrase"),
            backupRepository = FakeSettingsBackupRepository(crypto, fixedNow),
            folderClient = folderClient,
            alertNotifier = RecordingAlertNotifier(),
            ioDispatcher = dispatcher,
            nowEpochMs = { fixedNow },
            zoneId = { utc },
        )

        val outcome = engine.runBackup(requireEnabled = true)
        assertEquals(
            AutoBackupRunOutcome.Failure(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false),
            outcome,
        )
        assertEquals(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, settingsRepo.currentConfig().lastFailureReason)
    }

    @Test
    fun workerRetriesOnceOnRetryableFailureThenPostsAlert() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notifier = RecordingAlertNotifier()
        val failingRunner = object : AutoBackupRunner {
            override suspend fun runBackup(requireEnabled: Boolean): AutoBackupRunOutcome =
                AutoBackupRunOutcome.Failure(AutoBackupFailureReason.STORAGE_FULL, retryable = true)
        }

        val firstAttempt = buildWorker(context, failingRunner, notifier, runAttemptCount = 0)
        assertEquals(ListenableWorker.Result.retry(), firstAttempt.doWork())
        assertTrue(notifier.postedReasons.isEmpty())

        val secondAttempt = buildWorker(context, failingRunner, notifier, runAttemptCount = 1)
        assertEquals(ListenableWorker.Result.failure(), secondAttempt.doWork())
        assertEquals(listOf(AutoBackupFailureReason.STORAGE_FULL), notifier.postedReasons)
    }

    @Test
    fun workerPostsAlertImmediatelyOnNonRetryableFailure() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notifier = RecordingAlertNotifier()
        val failingRunner = object : AutoBackupRunner {
            override suspend fun runBackup(requireEnabled: Boolean): AutoBackupRunOutcome =
                AutoBackupRunOutcome.Failure(AutoBackupFailureReason.FOLDER_PERMISSION_LOST, retryable = false)
        }

        val worker = buildWorker(context, failingRunner, notifier, runAttemptCount = 0)
        assertEquals(ListenableWorker.Result.failure(), worker.doWork())
        assertEquals(listOf(AutoBackupFailureReason.FOLDER_PERMISSION_LOST), notifier.postedReasons)
    }

    private fun buildWorker(
        context: Context,
        runner: AutoBackupRunner,
        notifier: AutoBackupAlertNotifier,
        runAttemptCount: Int,
    ): AutoBackupWorker = TestListenableWorkerBuilder<AutoBackupWorker>(context)
        .setRunAttemptCount(runAttemptCount)
        .setWorkerFactory(
            object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters,
                ): ListenableWorker = AutoBackupWorker(appContext, workerParameters, runner, notifier)
            },
        )
        .build()

    private class FakeSessionRepository(initial: Session) : SessionRepository {
        private val _session = MutableStateFlow(initial)
        override val session: StateFlow<Session> = _session
        override val accountGeneration: Long = 1L
        override val tutorialCompleted: StateFlow<Boolean> = MutableStateFlow(true)
        override suspend fun current(): Session = _session.value
        override suspend fun currentSnapshot(): SessionSnapshot = SessionSnapshot(_session.value, accountGeneration)
        override suspend fun runIfCurrentAccount(expectedGeneration: Long, action: suspend () -> Unit): Boolean {
            if (_session.value != Session.ACCOUNT || accountGeneration != expectedGeneration) return false
            action()
            return true
        }
        override suspend fun signIn(token: String): Result<Unit> = Result.success(Unit)
        override suspend fun enterDemo() { _session.value = Session.DEMO }
        override suspend fun signOut() { _session.value = Session.SIGNED_OUT }
        override suspend fun completeTutorial() = Unit
    }

    private class FakeAutoBackupSettingsRepository(initial: AutoBackupConfig) : AutoBackupSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val config: Flow<AutoBackupConfig> = state
        override suspend fun currentConfig(): AutoBackupConfig = state.value
        override suspend fun setEnabled(enabled: Boolean) { state.value = state.value.copy(enabled = enabled) }
        override suspend fun setFolder(uri: String, displayName: String) {
            state.value = state.value.copy(folderUri = uri, folderDisplayName = displayName)
        }
        override suspend fun clearFolder() {
            state.value = state.value.copy(folderUri = null, folderDisplayName = null)
        }
        override suspend fun setFrequency(frequency: AutoBackupFrequency) {
            state.value = state.value.copy(frequency = frequency)
        }
        override suspend fun setRetention(retention: AutoBackupRetention) {
            state.value = state.value.copy(retention = retention)
        }
        override suspend fun recordSuccess(epochMs: Long, pinnedCount: Int, watchedCount: Int) {
            state.value = state.value.copy(
                lastBackupEpochMs = epochMs,
                lastBackupPinnedCount = pinnedCount,
                lastBackupWatchedCount = watchedCount,
                lastFailureReason = null,
                lastFailureEpochMs = null,
            )
        }
        override suspend fun recordFailure(reason: AutoBackupFailureReason, epochMs: Long) {
            state.value = state.value.copy(lastFailureReason = reason, lastFailureEpochMs = epochMs)
        }
        override suspend fun clearFailure() {
            state.value = state.value.copy(lastFailureReason = null, lastFailureEpochMs = null)
        }
        override suspend fun clearAll() { state.value = AutoBackupConfig() }
    }

    private class FakePassphraseStore(private var value: String?) : AutoBackupPassphraseStore {
        private val _flow = MutableStateFlow(value != null)
        override val hasPassphraseFlow: Flow<Boolean> = _flow
        override fun savePassphrase(passphrase: CharArray): Boolean {
            value = String(passphrase)
            passphrase.fill('\u0000')
            _flow.value = true
            return true
        }
        override fun readPassphrase(): CharArray? = value?.toCharArray()
        override fun hasPassphrase(): Boolean = value != null
        override fun clearPassphrase() {
            value = null
            _flow.value = false
        }
    }

    private class FakeSettingsBackupRepository(
        private val crypto: SettingsBackupCrypto,
        private val createdAtEpochMs: Long,
        private val pinnedCount: Int = 2,
        private val watchedCount: Int = 1,
    ) : SettingsBackupRepository {
        override suspend fun createEncryptedBackup(passphrase: CharArray): Result<ByteArray> =
            createEncryptedBackupArtifact(passphrase).map { it.bytes }

        override suspend fun createEncryptedBackupArtifact(passphrase: CharArray): Result<EncryptedBackupArtifact> =
            runCatching {
                val bytes = crypto.encrypt("""{"payload":true}""".toByteArray(Charsets.UTF_8), passphrase)
                EncryptedBackupArtifact(
                    bytes = bytes,
                    createdAtEpochMs = createdAtEpochMs,
                    pinnedCount = pinnedCount,
                    watchedCount = watchedCount,
                )
            }

        override fun hasValidEnvelopeHeader(bytes: ByteArray): Boolean = true
        override suspend fun decryptBackup(bytes: ByteArray, passphrase: CharArray): BackupDecryptResult =
            BackupDecryptResult.InvalidFormat
        override suspend fun applyRestore(backup: DecryptedBackup, mode: RestoreMode): BackupRestoreResult =
            BackupRestoreResult.Restored
    }

    private class FakeBackupFolderClient(
        private val initialEntries: MutableList<BackupFolderEntry> = mutableListOf(),
        private val writeFailure: FolderWriteResult.Failed? = null,
    ) : BackupFolderClient {
        val writtenFiles = mutableListOf<Pair<String, ByteArray>>()
        val deletedIds = mutableListOf<String>()

        override fun writeBackup(treeUriString: String, fileName: String, bytes: ByteArray): FolderWriteResult {
            writeFailure?.let { return it }
            writtenFiles += fileName to bytes
            initialEntries += BackupFolderEntry(
                documentId = "doc-${writtenFiles.size}",
                displayName = fileName,
                lastModifiedEpochMs = System.currentTimeMillis(),
            )
            return FolderWriteResult.Written(fileName)
        }

        override fun listFiles(treeUriString: String): List<BackupFolderEntry> = initialEntries.toList()

        override fun deleteFile(treeUriString: String, documentId: String): Boolean {
            deletedIds += documentId
            initialEntries.removeAll { it.documentId == documentId }
            return true
        }
    }

    private class RecordingAlertNotifier : AutoBackupAlertNotifier {
        val postedReasons = mutableListOf<AutoBackupFailureReason>()
        var cancelCount = 0

        override fun showBackupFailed(reason: AutoBackupFailureReason): Boolean {
            postedReasons += reason
            return true
        }

        override fun cancelFailureAlert() {
            cancelCount++
        }
    }
}
