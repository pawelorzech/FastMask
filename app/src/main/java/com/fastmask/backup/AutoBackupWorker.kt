package com.fastmask.backup

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.fastmask.domain.model.AutoBackupRunOutcome
import com.fastmask.domain.repository.AutoBackupAlertNotifier
import com.fastmask.domain.repository.AutoBackupRunner
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class AutoBackupWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val backupRunner: AutoBackupRunner,
    private val alertNotifier: AutoBackupAlertNotifier,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = when (val outcome = backupRunner.runBackup(requireEnabled = true)) {
        is AutoBackupRunOutcome.Success,
        AutoBackupRunOutcome.SkippedNotSignedIn,
        AutoBackupRunOutcome.SkippedDisabled -> Result.success()

        is AutoBackupRunOutcome.Failure -> {
            if (outcome.retryable && runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                alertNotifier.showBackupFailed(outcome.reason)
                Result.failure()
            }
        }
    }

    internal companion object {
        const val MAX_RETRY_ATTEMPTS: Int = 1
    }
}
