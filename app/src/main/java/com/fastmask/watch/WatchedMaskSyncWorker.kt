package com.fastmask.watch

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class WatchedMaskSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val syncEngine: WatchedMaskSyncEngine,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = when (syncEngine.run()) {
        WatchSyncOutcome.SUCCESS -> Result.success()
        WatchSyncOutcome.RETRY -> Result.retry()
        WatchSyncOutcome.FAILURE -> Result.failure()
    }
}
